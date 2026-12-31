package com.btkeytrackpad.core

data class Host(val address: String, val name: String)

enum class Phase { UNSUPPORTED, SETUP, NEED_PERMISSION, BT_OFF, STARTING, BUSY, WAITING_LAPTOP, CONNECTING, UNREACHABLE, CONNECTED }

enum class Notice { REMOVED }

/** State of the system's "make this phone visible" request. */
enum class Discoverable { OFF, REQUESTED, ON }

data class ConnState(
    val phase: Phase = Phase.SETUP,
    val started: Boolean = false,
    val permission: Boolean = false,
    val permissionBlocked: Boolean = false,
    val btOn: Boolean = false,
    val registered: Boolean = false,
    val pairingWanted: Boolean = false,
    val remembered: Host? = null,
    /** The laptop being connected or connected; while WAITING_LAPTOP, the one that has just paired. */
    val target: Host? = null,
    val bondedComputers: List<Host> = emptyList(),
    /** Number of the current connection attempt, from 1. */
    val attempt: Int = 0,
    /** Registrations that have failed in a row. */
    val registerTries: Int = 0,
    val removeFirst: Boolean = false,
    val notice: Notice? = null,
    val noticeName: String? = null,
    val discoverable: Discoverable = Discoverable.OFF,
    /** The last attempt (registration or connection) has failed and its retry timer is running. */
    val retryPending: Boolean = false,
    /** Address left behind with "Change laptop": it may not reconnect by itself until the person pairs or picks one again. */
    val rejected: String? = null,
)

enum class TimerId { REGISTER_RETRY, REGISTER_TIMEOUT, PROXY_TIMEOUT, BOND_GRACE, CONNECT_TIMEOUT, CONNECT_RETRY, DISCOVERABLE }

sealed interface ConnEvent {
    data class Started(
        val hasAdapter: Boolean,
        val permission: Boolean,
        val btOn: Boolean,
        val remembered: Host?,
        val bondedComputers: List<Host>,
    ) : ConnEvent
    object Stopped : ConnEvent
    data class PermissionResult(val granted: Boolean, val blocked: Boolean) : ConnEvent
    data class BtChanged(val on: Boolean) : ConnEvent

    /** getProfileProxy returned false. */
    object ProfileUnavailable : ConnEvent
    object ProxyReady : ConnEvent

    /** False = registerApp failed or the app was unregistered. */
    data class Registered(val ok: Boolean) : ConnEvent

    /** [seconds] is how long the phone stays visible. The end is timed here: the scan mode broadcast needs BLUETOOTH_SCAN. */
    data class DiscoverableResult(val granted: Boolean, val seconds: Int = 300) : ConnEvent
    data class Bonded(val host: Host) : ConnEvent

    /** BOND_NONE or virtual cable unplug. */
    data class Unbonded(val address: String) : ConnEvent
    data class HostConnected(val host: Host) : ConnEvent

    /** Also when connect() returned false. */
    data class HostDisconnected(val address: String) : ConnEvent
    data class BondedList(val computers: List<Host>) : ConnEvent
    data class TimerFired(val id: TimerId) : ConnEvent
    object ConnectTapped : ConnEvent
    data class TryHostTapped(val host: Host) : ConnEvent

    /** The primary button of every phase that shows a problem. */
    object RetryTapped : ConnEvent
    object PairAgainTapped : ConnEvent
    object CancelTapped : ConnEvent
    object ChangeLaptopTapped : ConnEvent
}

sealed interface ConnEffect {
    object RequestPermission : ConnEffect
    object OpenAppSettings : ConnEffect
    object RequestEnableBt : ConnEffect
    object RequestDiscoverable : ConnEffect

    /** Get the proxy if needed, then registerApp. */
    object Register : ConnEffect
    object Unregister : ConnEffect
    data class Connect(val host: Host) : ConnEffect
    data class Disconnect(val host: Host) : ConnEffect
    data class Remember(val host: Host) : ConnEffect
    object Forget : ConnEffect
    data class StartTimer(val id: TimerId, val ms: Long) : ConnEffect
    data class CancelTimer(val id: TimerId) : ConnEffect
}

data class Transition(val state: ConnState, val effects: List<ConnEffect>)

/** Decides every phase change of the connection (DESIGN.md 3). Pure: the app only carries out the effects. */
object ConnReducer {
    private const val PROXY_TIMEOUT_MS = 5_000L
    private const val REGISTER_TIMEOUT_MS = 2_000L
    private val REGISTER_RETRY_MS = longArrayOf(300, 800, 2_000)
    private const val BOND_GRACE_MS = 3_000L
    private const val CONNECT_TIMEOUT_MS = 8_000L
    private val CONNECT_RETRY_MS = longArrayOf(1_000, 3_000)
    private const val BACKGROUND_RETRY_MS = 10_000L

    fun reduce(state: ConnState, event: ConnEvent): Transition {
        if (!state.started && event !is ConnEvent.Started) return state.stay()
        return when (event) {
            is ConnEvent.Started -> started(state, event)
            ConnEvent.Stopped -> stopped(state)
            is ConnEvent.PermissionResult -> permission(state, event)
            is ConnEvent.BtChanged -> bluetooth(state, event.on)
            ConnEvent.ProfileUnavailable, ConnEvent.ProxyReady, is ConnEvent.Registered -> registration(state, event)
            is ConnEvent.DiscoverableResult -> discoverable(state, event)
            is ConnEvent.Bonded -> bonded(state, event.host)
            is ConnEvent.Unbonded -> unbonded(state, event.address)
            is ConnEvent.HostConnected -> hostConnected(state, event.host)
            is ConnEvent.HostDisconnected -> hostDisconnected(state, event.address)
            is ConnEvent.BondedList -> state.copy(bondedComputers = event.computers).stay()
            is ConnEvent.TimerFired -> timer(state, event.id)
            ConnEvent.ConnectTapped -> connectTapped(state)
            is ConnEvent.TryHostTapped -> tryHost(state, event.host)
            ConnEvent.RetryTapped -> retry(state)
            ConnEvent.PairAgainTapped ->
                state.copy(
                    phase = Phase.SETUP, remembered = null, target = null, pairingWanted = false, removeFirst = true,
                    attempt = 0, retryPending = false, notice = null, noticeName = null, discoverable = Discoverable.OFF,
                ).with(cancelAll() + ConnEffect.Forget)
            ConnEvent.CancelTapped -> if (state.pairingWanted && state.phase in PAIRING_PHASES) endPairing(state) else state.stay()
            ConnEvent.ChangeLaptopTapped -> changeLaptop(state)
        }
    }

    private val PAIRING_OVER = setOf(Phase.WAITING_LAPTOP, Phase.CONNECTING, Phase.UNREACHABLE, Phase.CONNECTED)
    private val PAIRING_PHASES = setOf(Phase.STARTING, Phase.WAITING_LAPTOP, Phase.NEED_PERMISSION)

    // --- lifecycle ---

    private fun started(s: ConnState, e: ConnEvent.Started): Transition {
        val next = ConnState(
            started = true,
            permission = e.permission,
            permissionBlocked = s.permissionBlocked && !e.permission,
            btOn = e.btOn,
            // Coming back from the system settings with the permission granted goes on with the pairing.
            pairingWanted = s.pairingWanted && s.phase == Phase.NEED_PERMISSION,
            remembered = e.remembered,
            bondedComputers = e.bondedComputers,
            rejected = s.rejected,
        )
        return if (e.hasAdapter) proceed(next) else next.copy(phase = Phase.UNSUPPORTED).stay()
    }

    private fun stopped(s: ConnState): Transition {
        val connected = s.target?.takeIf { s.phase == Phase.CONNECTED || s.phase == Phase.CONNECTING }
        return s.copy(
            started = false, registered = false, target = null, retryPending = false, attempt = 0,
            discoverable = Discoverable.OFF, pairingWanted = s.pairingWanted && s.phase == Phase.NEED_PERMISSION,
        ).with(cancelAll() + listOfNotNull(connected?.let { ConnEffect.Disconnect(it) }, ConnEffect.Unregister))
    }

    private fun permission(s: ConnState, e: ConnEvent.PermissionResult): Transition {
        if (e.granted) {
            val next = s.copy(permission = true, permissionBlocked = false)
            return if (s.permission) next.stay() else proceed(next)
        }
        val lost = s.copy(permission = false, permissionBlocked = e.blocked, registered = false, target = null, retryPending = false, discoverable = Discoverable.OFF)
        return proceed(lost).after(cancelAll())
    }

    private fun bluetooth(s: ConnState, on: Boolean): Transition {
        if (on == s.btOn) return s.stay()
        if (on) {
            val next = s.copy(btOn = true)
            return if (s.phase == Phase.UNSUPPORTED) next.stay() else proceed(next)
        }
        val next = s.copy(
            btOn = false, registered = false, target = null, retryPending = false, attempt = 0, registerTries = 0,
            discoverable = Discoverable.OFF,
        )
        return next.copy(
            phase = when {
                !s.permission -> s.phase
                s.pairingWanted -> Phase.STARTING
                s.remembered != null -> Phase.BT_OFF
                else -> Phase.SETUP
            },
        ).with(cancelAll())
    }

    /** Goes to the first phase whose condition is not met yet, or to the connection itself. */
    private fun proceed(s: ConnState): Transition {
        val host = s.target ?: s.remembered
        val wanted = s.pairingWanted || host != null
        return when {
            !s.permission -> s.copy(phase = if (wanted) Phase.NEED_PERMISSION else Phase.SETUP).stay()
            !s.btOn -> when {
                s.pairingWanted -> askDiscoverable(s) // this dialog also turns Bluetooth on
                s.target != null -> s.copy(phase = Phase.BT_OFF).with(ConnEffect.RequestEnableBt)
                host != null -> s.copy(phase = Phase.BT_OFF).stay()
                else -> s.copy(phase = Phase.SETUP).stay()
            }
            !s.registered -> register(s, needsProxy = true)
            s.pairingWanted -> if (s.discoverable == Discoverable.ON) s.copy(phase = Phase.WAITING_LAPTOP).stay() else askDiscoverable(s)
            host != null -> connect(s, host)
            else -> s.copy(phase = Phase.SETUP).stay()
        }
    }

    // --- registration ---

    private fun register(s: ConnState, needsProxy: Boolean): Transition =
        s.copy(phase = Phase.STARTING, registered = false, registerTries = 0, retryPending = false).with(
            ConnEffect.Register,
            if (needsProxy) ConnEffect.StartTimer(TimerId.PROXY_TIMEOUT, PROXY_TIMEOUT_MS)
            else ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS),
        )

    private val REGISTER_TIMERS = listOf(TimerId.PROXY_TIMEOUT, TimerId.REGISTER_TIMEOUT, TimerId.REGISTER_RETRY)

    private fun registration(s: ConnState, e: ConnEvent): Transition {
        val starting = s.phase == Phase.STARTING && s.btOn && !s.registered
        return when {
            e is ConnEvent.Registered && e.ok -> {
                val next = s.copy(registered = true, registerTries = 0, retryPending = false)
                when {
                    s.registered || !s.permission || !s.btOn -> s.stay() // too late to be true
                    s.phase == Phase.STARTING || s.phase == Phase.BUSY || s.phase == Phase.UNSUPPORTED ->
                        proceed(next).after(cancel(REGISTER_TIMERS))
                    else -> next.stay()
                }
            }
            e is ConnEvent.Registered && s.registered -> { // unregistered behind our back
                val lost = s.copy(registered = false, target = null, attempt = 0)
                val timers = CONNECT_TIMERS + REGISTER_TIMERS // the phone may still be visible
                register(lost, needsProxy = false).after(cancel(timers))
            }
            !starting -> s.stay()
            e is ConnEvent.Registered -> registerFailed(s)
            e is ConnEvent.ProfileUnavailable -> s.copy(phase = Phase.UNSUPPORTED).with(cancel(REGISTER_TIMERS))
            else -> s.with(
                ConnEffect.CancelTimer(TimerId.PROXY_TIMEOUT),
                ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS),
            )
        }
    }

    private fun registerFailed(s: ConnState): Transition {
        if (s.retryPending) return s.stay() // the same failure reported twice
        val delay = REGISTER_RETRY_MS.getOrNull(s.registerTries)
            ?: return s.copy(phase = Phase.BUSY).with(cancel(REGISTER_TIMERS))
        return s.copy(registerTries = s.registerTries + 1, retryPending = true).with(
            ConnEffect.CancelTimer(TimerId.PROXY_TIMEOUT),
            ConnEffect.CancelTimer(TimerId.REGISTER_TIMEOUT),
            ConnEffect.StartTimer(TimerId.REGISTER_RETRY, delay),
        )
    }

    // --- pairing ---

    private fun connectTapped(s: ConnState): Transition {
        val next = s.copy(
            pairingWanted = true, removeFirst = false, target = null, notice = null, noticeName = null,
            rejected = null,
        )
        return proceed(next).askingPermission()
    }

    private fun Transition.askingPermission(): Transition =
        if (state.phase == Phase.NEED_PERMISSION && !state.permissionBlocked) copy(effects = effects + ConnEffect.RequestPermission) else this

    private fun askDiscoverable(s: ConnState): Transition {
        val next = s.copy(phase = Phase.STARTING, discoverable = Discoverable.REQUESTED)
        return if (s.discoverable == Discoverable.OFF) next.with(ConnEffect.RequestDiscoverable) else next.stay()
    }

    private fun discoverable(s: ConnState, e: ConnEvent.DiscoverableResult): Transition {
        if (s.phase in PAIRING_OVER) return s.stay()
        if (!e.granted) return if (s.pairingWanted) endPairing(s) else s.stay()
        // A phone that stopped the Activity for its dialog comes back here with pairingWanted already cleared.
        val next = s.copy(discoverable = Discoverable.ON, pairingWanted = true, removeFirst = false, target = null)
        val registering = s.phase == Phase.STARTING && !s.registered
        val visible = ConnEffect.StartTimer(TimerId.DISCOVERABLE, e.seconds * 1_000L)
        return (if (registering || !s.btOn) next.copy(phase = Phase.STARTING).stay() else proceed(next)).after(listOf(visible))
    }

    private fun discoverableEnded(s: ConnState): Transition {
        val next = s.copy(discoverable = Discoverable.OFF)
        val waiting = s.phase == Phase.WAITING_LAPTOP && s.target == null
        return if (waiting) endPairing(next) else next.stay()
    }

    private fun endPairing(s: ConnState): Transition =
        s.copy(
            phase = Phase.SETUP, pairingWanted = false, target = null, retryPending = false, discoverable = Discoverable.OFF,
        ).with(cancelAll())

    private fun bonded(s: ConnState, host: Host): Transition {
        if (s.phase != Phase.WAITING_LAPTOP) return s.stay()
        // Remembered only once it connects: a pairing that never works must not be retried at every launch.
        return s.copy(target = host).with(ConnEffect.StartTimer(TimerId.BOND_GRACE, BOND_GRACE_MS))
    }

    private fun unbonded(s: ConnState, address: String): Transition {
        val rest = s.copy(bondedComputers = s.bondedComputers.filter { it.address != address })
        val lost = s.remembered?.takeIf { it.address == address }
        val isTarget = s.target?.address == address
        if (lost == null && !isTarget) return rest.stay()

        val forget = listOfNotNull(lost?.let { ConnEffect.Forget })
        val next = rest.copy(remembered = if (lost != null) null else s.remembered, target = if (isTarget) null else s.target)
        if (s.pairingWanted && s.phase in PAIRING_PHASES) { // removing the old bond is part of pairing again
            if (s.phase == Phase.WAITING_LAPTOP && s.discoverable != Discoverable.ON) return endPairing(next)
            return next.with(forget + if (isTarget) cancel(listOf(TimerId.BOND_GRACE)) else emptyList())
        }
        return next.copy(
            phase = Phase.SETUP, target = null, pairingWanted = false, removeFirst = false, attempt = 0, retryPending = false,
            notice = lost?.let { Notice.REMOVED }, noticeName = lost?.name, discoverable = Discoverable.OFF,
        ).with(cancelAll() + forget)
    }

    // --- connection ---

    private val CONNECT_TIMERS = listOf(TimerId.BOND_GRACE, TimerId.CONNECT_TIMEOUT, TimerId.CONNECT_RETRY)

    private fun connect(s: ConnState, host: Host, attempt: Int = 1): Transition =
        s.copy(phase = Phase.CONNECTING, target = host, attempt = attempt, pairingWanted = false, retryPending = false)
            .with(ConnEffect.Connect(host), ConnEffect.StartTimer(TimerId.CONNECT_TIMEOUT, CONNECT_TIMEOUT_MS))

    private fun hostConnected(s: ConnState, host: Host): Transition {
        if (!s.registered || s.phase == Phase.CONNECTED) return s.stay()
        if (host.address == s.rejected) return s.with(ConnEffect.Disconnect(host))
        return s.copy(
            phase = Phase.CONNECTED, remembered = host, target = host, attempt = 0, retryPending = false,
            pairingWanted = false, removeFirst = false, notice = null, noticeName = null, discoverable = Discoverable.OFF,
        ).with(cancel(CONNECT_TIMERS + TimerId.DISCOVERABLE) + ConnEffect.Remember(host))
    }

    private fun hostDisconnected(s: ConnState, address: String): Transition {
        val host = s.target?.takeIf { it.address == address } ?: return s.stay()
        return when (s.phase) {
            Phase.CONNECTED -> connect(s, host)
            Phase.CONNECTING -> attemptFailed(s)
            else -> s.stay()
        }
    }

    private fun attemptFailed(s: ConnState): Transition {
        if (s.retryPending) return s.stay()
        val stop = ConnEffect.CancelTimer(TimerId.CONNECT_TIMEOUT)
        val delay = CONNECT_RETRY_MS.getOrNull(s.attempt - 1)
            ?: return s.copy(phase = Phase.UNREACHABLE, attempt = 0)
                .with(stop, ConnEffect.StartTimer(TimerId.CONNECT_RETRY, BACKGROUND_RETRY_MS))
        return s.copy(retryPending = true).with(stop, ConnEffect.StartTimer(TimerId.CONNECT_RETRY, delay))
    }

    private fun tryHost(s: ConnState, host: Host): Transition =
        proceed(
            s.copy(target = host, pairingWanted = false, removeFirst = false, notice = null, noticeName = null, rejected = null),
        ).askingPermission()

    private fun changeLaptop(s: ConnState): Transition {
        val host = s.target?.takeIf { s.phase == Phase.CONNECTED || s.phase == Phase.CONNECTING }
        return s.copy(
            phase = Phase.SETUP, remembered = null, target = null, pairingWanted = false, removeFirst = false,
            attempt = 0, retryPending = false, notice = null, noticeName = null, discoverable = Discoverable.OFF,
            rejected = (s.target ?: s.remembered)?.address ?: s.rejected,
        ).with(cancelAll() + listOfNotNull(host?.let { ConnEffect.Disconnect(it) }, ConnEffect.Forget))
    }

    private fun retry(s: ConnState): Transition = when (s.phase) {
        Phase.NEED_PERMISSION -> s.with(if (s.permissionBlocked) ConnEffect.OpenAppSettings else ConnEffect.RequestPermission)
        Phase.BT_OFF -> s.with(ConnEffect.RequestEnableBt)
        Phase.BUSY -> register(s, needsProxy = false)
        Phase.UNSUPPORTED -> register(s, needsProxy = true)
        Phase.UNREACHABLE -> (s.target ?: s.remembered)?.let { connect(s, it).after(cancel(CONNECT_TIMERS)) } ?: s.stay()
        else -> s.stay()
    }

    private fun timer(s: ConnState, id: TimerId): Transition {
        val starting = s.phase == Phase.STARTING && s.btOn && !s.registered
        val host = s.target ?: s.remembered
        return when (id) {
            TimerId.PROXY_TIMEOUT -> if (starting) s.copy(phase = Phase.UNSUPPORTED).with(cancel(REGISTER_TIMERS)) else s.stay()
            TimerId.REGISTER_TIMEOUT -> if (starting) registerFailed(s) else s.stay()
            TimerId.REGISTER_RETRY -> if (starting) {
                s.copy(retryPending = false)
                    .with(ConnEffect.Register, ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS))
            } else s.stay()
            TimerId.BOND_GRACE -> if (s.phase == Phase.WAITING_LAPTOP && s.target != null) connect(s, s.target) else s.stay()
            TimerId.DISCOVERABLE -> discoverableEnded(s)
            TimerId.CONNECT_TIMEOUT -> if (s.phase == Phase.CONNECTING) attemptFailed(s) else s.stay()
            TimerId.CONNECT_RETRY -> when {
                host == null -> s.stay()
                s.phase == Phase.CONNECTING -> connect(s, host, s.attempt + 1)
                s.phase == Phase.UNREACHABLE ->
                    s.with(ConnEffect.Connect(host), ConnEffect.StartTimer(TimerId.CONNECT_RETRY, BACKGROUND_RETRY_MS))
                else -> s.stay()
            }
        }
    }

    // --- helpers ---

    private fun cancel(ids: List<TimerId>): List<ConnEffect> = ids.map { ConnEffect.CancelTimer(it) }
    private fun cancelAll() = cancel(TimerId.values().toList())
    private fun ConnState.stay() = Transition(this, emptyList())
    private fun ConnState.with(vararg effects: ConnEffect) = Transition(this, effects.toList())
    private fun ConnState.with(effects: List<ConnEffect>) = Transition(this, effects)

    /** Puts [first] before this transition's effects, so a cancelled timer can be started again. */
    private fun Transition.after(first: List<ConnEffect>) = copy(effects = first + effects)
}
