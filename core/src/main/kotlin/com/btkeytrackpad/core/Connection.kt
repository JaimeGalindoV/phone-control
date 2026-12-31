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
    /** The laptop being connected or connected. */
    val target: Host? = null,
    val bondedComputers: List<Host> = emptyList(),
    /** Number of the current connection attempt, from 1; 0 while waiting for the laptop to connect by itself. */
    val attempt: Int = 0,
    /** Registrations that have failed in a row. */
    val registerTries: Int = 0,
    /** The last attempt (registration or connection) has failed and its retry timer is running. */
    val retryPending: Boolean = false,
    val discoverable: Discoverable = Discoverable.OFF,
    /** The laptop that has to remove this phone before pairing again. */
    val removeFirstName: String? = null,
    val notice: Notice? = null,
    val noticeName: String? = null,
) {
    /** If the screen slept while pairing, the app would unregister and Windows would pair without the keyboard. */
    val keepScreenOn: Boolean
        get() = when (phase) {
            Phase.WAITING_LAPTOP, Phase.CONNECTING, Phase.CONNECTED -> true
            Phase.STARTING -> pairingWanted
            else -> false
        }
}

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

    /** The laptop has taken no reports for 2 s. */
    object SendStalled : ConnEvent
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

    private val REGISTER_TIMERS = listOf(TimerId.PROXY_TIMEOUT, TimerId.REGISTER_TIMEOUT, TimerId.REGISTER_RETRY)
    private val CONNECT_TIMERS = listOf(TimerId.BOND_GRACE, TimerId.CONNECT_TIMEOUT, TimerId.CONNECT_RETRY)

    fun reduce(state: ConnState, event: ConnEvent): Transition {
        if (!state.started && event !is ConnEvent.Started) return state.stay()
        return when (event) {
            is ConnEvent.Started -> started(state, event)
            ConnEvent.Stopped -> stopped(state)
            is ConnEvent.PermissionResult -> permission(state, event)
            is ConnEvent.BtChanged -> if (event.on) bluetoothOn(state) else bluetoothOff(state)
            ConnEvent.ProfileUnavailable -> if (state.registering) noProfile(state) else state.stay()
            ConnEvent.ProxyReady -> proxyReady(state)
            is ConnEvent.Registered -> if (event.ok) registered(state) else notRegistered(state)
            is ConnEvent.DiscoverableResult -> discoverable(state, event)
            is ConnEvent.Bonded -> bonded(state, event.host)
            is ConnEvent.Unbonded -> unbonded(state, event.address)
            is ConnEvent.HostConnected -> hostConnected(state, event.host)
            is ConnEvent.HostDisconnected -> hostDisconnected(state, event.address)
            ConnEvent.SendStalled -> sendStalled(state)
            is ConnEvent.BondedList -> state.copy(bondedComputers = event.computers).stay()
            is ConnEvent.TimerFired -> timer(state, event.id)
            ConnEvent.ConnectTapped -> if (state.phase != Phase.SETUP) state.stay() else
                proceed(state, state.copy(pairingWanted = true).withoutNotices(), tapped = true)
            is ConnEvent.TryHostTapped -> if (state.phase != Phase.SETUP) state.stay() else
                proceed(state, state.copy(target = event.host).withoutNotices(), tapped = true)
            ConnEvent.RetryTapped -> retry(state)
            ConnEvent.PairAgainTapped -> pairAgain(state)
            ConnEvent.CancelTapped -> if (state.pairingWanted) endPairing(state) else state.stay()
            ConnEvent.ChangeLaptopTapped -> changeLaptop(state)
        }
    }

    private val ConnState.goalHost get() = target ?: remembered
    private val ConnState.registering get() = phase == Phase.STARTING && permission && btOn && !registered

    /** These two phases wait for a tap or a real change; other events only update the state. */
    private val ConnState.stuck get() = phase == Phase.BUSY || phase == Phase.UNSUPPORTED

    private fun ConnState.withoutNotices() = copy(removeFirstName = null, notice = null, noticeName = null)

    /**
     * The one rule that picks the phase: the first condition that is not met yet, or the connection itself.
     * [from] is the state before the event and tells whether a registration is already in progress.
     */
    private fun proceed(from: ConnState, s: ConnState, tapped: Boolean = false): Transition {
        val host = s.goalHost
        return when {
            !s.pairingWanted && host == null -> s.copy(phase = Phase.SETUP).stay()
            !s.permission -> s.copy(phase = Phase.NEED_PERMISSION)
                .with(listOfNotNull(ConnEffect.RequestPermission.takeIf { tapped && !s.permissionBlocked }))
            !s.btOn && s.pairingWanted -> askDiscoverable(s) // this dialog also turns Bluetooth on
            !s.btOn -> s.copy(phase = Phase.BT_OFF).with(listOfNotNull(ConnEffect.RequestEnableBt.takeIf { tapped }))
            !s.registered -> if (from.registering) s.copy(phase = Phase.STARTING).stay() else
                s.copy(phase = Phase.STARTING, registerTries = 0, retryPending = false)
                    .with(ConnEffect.Register, ConnEffect.StartTimer(TimerId.PROXY_TIMEOUT, PROXY_TIMEOUT_MS))
            s.pairingWanted -> if (s.discoverable == Discoverable.ON) s.copy(phase = Phase.WAITING_LAPTOP).stay() else askDiscoverable(s)
            else -> connect(s, host!!)
        }
    }

    private fun askDiscoverable(s: ConnState): Transition {
        val next = s.copy(phase = Phase.STARTING)
        if (s.discoverable != Discoverable.OFF) return next.stay()
        return next.copy(discoverable = Discoverable.REQUESTED).with(ConnEffect.RequestDiscoverable)
    }

    // --- lifecycle ---

    private fun started(s: ConnState, e: ConnEvent.Started): Transition {
        val next = ConnState(
            started = true,
            permission = e.permission,
            permissionBlocked = s.permissionBlocked && !e.permission,
            btOn = e.btOn,
            // Coming back from the system settings with the permission granted goes on with the pairing.
            pairingWanted = s.pairingWanted && s.phase == Phase.NEED_PERMISSION && e.remembered == null,
            remembered = e.remembered,
            bondedComputers = e.bondedComputers,
            removeFirstName = s.removeFirstName,
            notice = s.notice,
            noticeName = s.noticeName,
        )
        return if (e.hasAdapter) proceed(ConnState(), next) else next.copy(phase = Phase.UNSUPPORTED).stay()
    }

    private fun stopped(s: ConnState): Transition =
        s.offline().copy(
            started = false, discoverable = Discoverable.OFF, pairingWanted = s.pairingWanted && s.phase == Phase.NEED_PERMISSION,
        ).with(cancelAll() + disconnectIfLinked(s) + ConnEffect.Unregister)

    private fun ConnState.offline() = copy(registered = false, target = null, attempt = 0, registerTries = 0, retryPending = false)

    private fun disconnectIfLinked(s: ConnState): List<ConnEffect> =
        listOfNotNull(s.target?.takeIf { s.phase == Phase.CONNECTED || s.phase == Phase.CONNECTING }?.let { ConnEffect.Disconnect(it) })

    private fun permission(s: ConnState, e: ConnEvent.PermissionResult): Transition {
        if (e.granted) {
            val next = s.copy(permission = true, permissionBlocked = false)
            return if (s.permission || s.stuck) next.stay() else proceed(s, next)
        }
        val lost = s.offline().copy(permission = false, permissionBlocked = e.blocked, discoverable = Discoverable.OFF)
        return proceed(s, lost).after(cancelAll())
    }

    private fun bluetoothOn(s: ConnState): Transition =
        if (s.btOn) s.stay() else proceed(s, s.copy(btOn = true))

    private fun bluetoothOff(s: ConnState): Transition {
        if (!s.btOn) return s.stay()
        val next = s.offline().copy(btOn = false)
        return when {
            !s.permission -> proceed(s, next.copy(discoverable = Discoverable.OFF)).after(cancelAll())
            s.remembered != null -> next.copy(phase = Phase.BT_OFF).with(cancelAll())
            s.pairingWanted && s.discoverable == Discoverable.REQUESTED -> next.copy(phase = Phase.STARTING).with(cancelAll())
            else -> endPairing(next)
        }
    }

    // --- registration ---

    private fun proxyReady(s: ConnState): Transition =
        if (!s.registering || s.retryPending) s.stay()
        else s.with(ConnEffect.CancelTimer(TimerId.PROXY_TIMEOUT), ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS))

    private fun noProfile(s: ConnState): Transition =
        s.copy(phase = Phase.UNSUPPORTED, retryPending = false).with(cancel(REGISTER_TIMERS))

    private fun registered(s: ConnState): Transition {
        if (s.registered || !s.permission || !s.btOn) return s.stay()
        val next = s.copy(registered = true, registerTries = 0, retryPending = false)
        val waited = s.phase == Phase.STARTING || s.stuck
        return if (waited) proceed(s, next).after(cancel(REGISTER_TIMERS)) else next.stay()
    }

    private fun notRegistered(s: ConnState): Transition {
        if (!s.registered) return if (s.registering) registerFailed(s) else s.stay()
        // Unregistered behind our back.
        val lost = s.copy(registered = false, attempt = 0, registerTries = 0, retryPending = false)
        if (!s.pairingWanted && s.goalHost == null) return lost.with(cancel(CONNECT_TIMERS))
        return lost.copy(phase = Phase.STARTING)
            .with(cancel(CONNECT_TIMERS) + ConnEffect.Register + ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS))
    }

    private fun registerFailed(s: ConnState): Transition {
        if (s.retryPending) return s.stay() // the same failure reported twice
        val delay = REGISTER_RETRY_MS.getOrNull(s.registerTries)
            ?: return s.copy(phase = Phase.BUSY).with(cancel(REGISTER_TIMERS))
        return s.copy(registerTries = s.registerTries + 1, retryPending = true)
            .with(cancel(REGISTER_TIMERS) + ConnEffect.StartTimer(TimerId.REGISTER_RETRY, delay))
    }

    // --- pairing ---

    private fun discoverable(s: ConnState, e: ConnEvent.DiscoverableResult): Transition {
        if (s.goalHost != null) return s.stay()
        if (!e.granted) return if (s.pairingWanted) endPairing(s) else s.stay()
        // On some phones the dialog stops the app, and the result arrives after pairingWanted was cleared.
        val next = s.copy(discoverable = Discoverable.ON, pairingWanted = true)
        val timer = ConnEffect.StartTimer(TimerId.DISCOVERABLE, e.seconds * 1_000L)
        return (if (s.stuck) next.stay() else proceed(s, next)).after(listOf(timer))
    }

    /** Back to SETUP with nothing pending, so the next tap on Connect asks for visibility again. */
    private fun endPairing(s: ConnState): Transition =
        s.copy(phase = Phase.SETUP, pairingWanted = false, discoverable = Discoverable.OFF, registerTries = 0, retryPending = false)
            .with(cancelAll())

    private fun bonded(s: ConnState, host: Host): Transition {
        if (s.phase != Phase.WAITING_LAPTOP) return s.stay()
        return s.copy(
            phase = Phase.CONNECTING, target = host, attempt = 0, retryPending = false,
            pairingWanted = false, discoverable = Discoverable.OFF,
        ).with(ConnEffect.CancelTimer(TimerId.DISCOVERABLE), ConnEffect.StartTimer(TimerId.BOND_GRACE, BOND_GRACE_MS))
    }

    private fun unbonded(s: ConnState, address: String): Transition {
        val rest = s.copy(bondedComputers = s.bondedComputers.filter { it.address != address })
        val known = s.remembered?.takeIf { it.address == address }
        if (known == null && s.target?.address != address) return rest.stay()
        val next = rest.copy(
            phase = Phase.SETUP, remembered = null, target = null, attempt = 0, retryPending = false,
            notice = if (known != null) Notice.REMOVED else s.notice, noticeName = if (known != null) known.name else s.noticeName,
        )
        return next.with(cancelAll() + listOfNotNull(known?.let { ConnEffect.Forget }))
    }

    private fun pairAgain(s: ConnState): Transition {
        val host = s.goalHost ?: return s.stay()
        return s.copy(
            phase = Phase.SETUP, remembered = null, target = null, attempt = 0, retryPending = false, removeFirstName = host.name,
        ).with(disconnectIfLinked(s) + cancelAll() + ConnEffect.Forget)
    }

    private fun changeLaptop(s: ConnState): Transition {
        if (s.goalHost == null) return s.stay()
        return s.copy(phase = Phase.SETUP, remembered = null, target = null, attempt = 0, registerTries = 0, retryPending = false)
            .withoutNotices().with(cancelAll() + disconnectIfLinked(s) + ConnEffect.Forget)
    }

    // --- connection ---

    private fun connect(s: ConnState, host: Host, attempt: Int = 1): Transition =
        s.copy(phase = Phase.CONNECTING, target = host, attempt = attempt, retryPending = false).with(
            cancel(CONNECT_TIMERS) + ConnEffect.Connect(host) + ConnEffect.StartTimer(TimerId.CONNECT_TIMEOUT, CONNECT_TIMEOUT_MS),
        )

    private fun hostConnected(s: ConnState, host: Host): Transition {
        val isTarget = s.target?.address == host.address
        if (s.phase == Phase.CONNECTED && isTarget) return s.stay()
        val wanted = s.pairingWanted || isTarget || s.remembered?.address == host.address
        if (!s.registered || !wanted) return s.with(ConnEffect.Disconnect(host))
        return s.copy(
            phase = Phase.CONNECTED, target = host, remembered = host, attempt = 0, retryPending = false,
            pairingWanted = false, discoverable = Discoverable.OFF,
        ).withoutNotices().with(cancelAll() + ConnEffect.Remember(host))
    }

    private fun hostDisconnected(s: ConnState, address: String): Transition {
        val host = s.target?.takeIf { it.address == address } ?: return s.stay()
        return when {
            s.phase == Phase.CONNECTED -> connect(s, host)
            s.phase == Phase.CONNECTING && s.attempt > 0 -> attemptFailed(s)
            else -> s.stay()
        }
    }

    private fun attemptFailed(s: ConnState): Transition {
        if (s.retryPending) return s.stay() // the same failure reported twice
        val stop = ConnEffect.CancelTimer(TimerId.CONNECT_TIMEOUT)
        val delay = CONNECT_RETRY_MS.getOrNull(s.attempt - 1)
            ?: return s.copy(phase = Phase.UNREACHABLE).with(stop, ConnEffect.StartTimer(TimerId.CONNECT_RETRY, BACKGROUND_RETRY_MS))
        return s.copy(retryPending = true).with(stop, ConnEffect.StartTimer(TimerId.CONNECT_RETRY, delay))
    }

    private fun sendStalled(s: ConnState): Transition {
        val host = s.target
        if (s.phase != Phase.CONNECTED || host == null) return s.stay()
        return s.copy(phase = Phase.CONNECTING, attempt = 1, retryPending = true)
            .with(ConnEffect.Disconnect(host), ConnEffect.StartTimer(TimerId.CONNECT_RETRY, CONNECT_RETRY_MS[0]))
    }

    private fun retry(s: ConnState): Transition = when (s.phase) {
        Phase.NEED_PERMISSION -> s.with(if (s.permissionBlocked) ConnEffect.OpenAppSettings else ConnEffect.RequestPermission)
        Phase.BT_OFF -> s.with(ConnEffect.RequestEnableBt)
        Phase.BUSY, Phase.UNSUPPORTED, Phase.UNREACHABLE -> proceed(s, s.copy(registerTries = 0), tapped = true)
        else -> s.stay()
    }

    private fun timer(s: ConnState, id: TimerId): Transition {
        val host = s.goalHost
        val connecting = s.phase == Phase.CONNECTING && host != null
        return when (id) {
            TimerId.PROXY_TIMEOUT -> if (s.registering && !s.retryPending) noProfile(s) else s.stay()
            TimerId.REGISTER_TIMEOUT -> if (s.registering) registerFailed(s) else s.stay()
            TimerId.REGISTER_RETRY -> if (!s.registering || !s.retryPending) s.stay() else
                s.copy(retryPending = false).with(ConnEffect.Register, ConnEffect.StartTimer(TimerId.REGISTER_TIMEOUT, REGISTER_TIMEOUT_MS))
            TimerId.DISCOVERABLE -> if (s.pairingWanted) endPairing(s) else s.stay()
            TimerId.BOND_GRACE -> if (connecting && s.attempt == 0) connect(s, host!!) else s.stay()
            TimerId.CONNECT_TIMEOUT -> if (connecting && s.attempt > 0) attemptFailed(s) else s.stay()
            TimerId.CONNECT_RETRY -> when {
                connecting && s.retryPending -> connect(s, host!!, s.attempt + 1)
                s.phase == Phase.UNREACHABLE && host != null ->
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
