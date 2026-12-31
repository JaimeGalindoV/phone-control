package com.btkeytrackpad.core

import com.btkeytrackpad.core.ConnEffect.*
import com.btkeytrackpad.core.ConnEvent.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** AC-15 and the transitions of AC-24. */
class ConnReducerTest {
    private val a = Host("AA", "Thunderobot"); private val b = Host("BB", "Otra")

    /** Runs events, keeps the running timers and what the last event asked for. */
    private class Run(var s: ConnState = ConnState()) {
        val timers = HashMap<TimerId, Long>(); var last = emptyList<ConnEffect>(); val all = ArrayList<ConnEffect>()
        fun on(vararg events: ConnEvent): Run { for (e in events) {
            if (e is TimerFired) assertNotNull("${e.id} is not running", timers.remove(e.id))
            val t = ConnReducer.reduce(s, e); s = t.state; last = t.effects; all += last
            for (x in last) when (x) { is StartTimer -> timers[x.id] = x.ms; is CancelTimer -> timers.remove(x.id); else -> {} } }
            return this }
        fun phase(p: Phase): Run { assertEquals(p, s.phase); return this }
        fun did(vararg e: ConnEffect): Run { assertEquals(e.toList(), last.filter { it !is StartTimer && it !is CancelTimer }); return this }
        fun timer(id: TimerId, ms: Long): Run { assertEquals("$timers", ms, timers[id]); return this }
    }
    private fun start(perm: Boolean = true, bt: Boolean = true, known: Host? = null, bonded: List<Host> = emptyList()) = Run().on(Started(true, perm, bt, known, bonded))
    private fun ready(known: Host? = null) = start(known = known).on(ProxyReady, Registered(true))
    private val back = Started(true, true, true, null, emptyList())
    private fun waiting() = start().on(ConnectTapped, ProxyReady, Registered(true)).did(RequestDiscoverable).on(DiscoverableResult(true, 300)).phase(Phase.WAITING_LAPTOP)
    private fun connected() = ready(a).on(HostConnected(a)).phase(Phase.CONNECTED)

    @Test fun `first pairing with bluetooth on asks once for each thing`() {
        val r = start(perm = false).phase(Phase.SETUP).did()
        r.on(ConnectTapped).phase(Phase.NEED_PERMISSION).did(RequestPermission).on(PermissionResult(true, false)).phase(Phase.STARTING).did(Register).timer(TimerId.PROXY_TIMEOUT, 5000)
        r.on(ProxyReady).timer(TimerId.REGISTER_TIMEOUT, 2000).on(Registered(true)).phase(Phase.STARTING).did(RequestDiscoverable)
        r.on(DiscoverableResult(true, 300)).phase(Phase.WAITING_LAPTOP).timer(TimerId.DISCOVERABLE, 300_000)
        r.on(Bonded(a)).phase(Phase.CONNECTING).did().timer(TimerId.BOND_GRACE, 3000).on(HostDisconnected("AA")).phase(Phase.CONNECTING).did().on(TimerFired(TimerId.BOND_GRACE)).phase(Phase.CONNECTING).did(Connect(a))
        r.on(HostConnected(a)).phase(Phase.CONNECTED).did(Remember(a)); assertTrue(r.timers.isEmpty())
        assertEquals(1, r.all.count { it == RequestPermission }); assertEquals(1, r.all.count { it == RequestDiscoverable })
    }

    @Test fun `first pairing with bluetooth off, both orders`() {
        for (early in listOf(true, false)) {
            val r = start(bt = false).phase(Phase.SETUP).on(ConnectTapped).phase(Phase.STARTING).did(RequestDiscoverable)
            if (early) r.on(DiscoverableResult(true), BtChanged(true)).did(Register) else r.on(BtChanged(true)).did(Register)
            r.on(ProxyReady, Registered(true)).did(); if (!early) r.phase(Phase.STARTING).on(DiscoverableResult(true))
            r.phase(Phase.WAITING_LAPTOP); assertEquals(1, r.all.count { it == RequestDiscoverable })
        }
    }

    @Test fun `laptop connects by itself during the grace time`() {
        val r = waiting().on(Bonded(a), HostConnected(a)).phase(Phase.CONNECTED); assertNull(r.timers[TimerId.BOND_GRACE])
    }

    @Test fun `waiting ends by time, refusal and cancel`() {
        for (e in listOf(TimerFired(TimerId.DISCOVERABLE), CancelTapped)) { val r = waiting().on(e).phase(Phase.SETUP); assertFalse(r.s.pairingWanted); assertTrue(r.timers.isEmpty()); r.on(ConnectTapped).did(RequestDiscoverable) }
        start().on(ConnectTapped, DiscoverableResult(false)).phase(Phase.SETUP)
        start(bt = false).on(ConnectTapped, DiscoverableResult(false)).phase(Phase.SETUP)
        assertEquals("only the grace time is left", setOf(TimerId.BOND_GRACE), waiting().on(Bonded(a)).timers.keys)
    }

    @Test fun `launch with nothing remembered`() {
        start().phase(Phase.SETUP).did(); start(bt = false).phase(Phase.SETUP); start(perm = false).phase(Phase.SETUP).did()
        Run().on(Started(false, true, false, null, emptyList())).phase(Phase.UNSUPPORTED)
    }

    @Test fun `launch with a remembered laptop`() {
        ready(a).phase(Phase.CONNECTING).did(Connect(a)).timer(TimerId.CONNECT_TIMEOUT, 8000)
        start(bt = false, known = a).phase(Phase.BT_OFF).on(RetryTapped).did(RequestEnableBt).on(BtChanged(true)).phase(Phase.STARTING).did(Register)
        start(perm = false, known = a).phase(Phase.NEED_PERMISSION).did().on(RetryTapped).did(RequestPermission).on(PermissionResult(false, false)).phase(Phase.NEED_PERMISSION)
            .on(RetryTapped).did(RequestPermission).on(PermissionResult(false, true), RetryTapped).did(OpenAppSettings).on(PermissionResult(true, false)).phase(Phase.STARTING)
    }

    @Test fun `coming back from settings goes on pairing, leaving while waiting does not`() {
        val r = start(perm = false).on(ConnectTapped, PermissionResult(false, true), RetryTapped).did(OpenAppSettings)
        r.on(Stopped, Started(true, true, true, null, emptyList())).phase(Phase.STARTING).on(ProxyReady, Registered(true)).did(RequestDiscoverable)
        waiting().on(Stopped).did(Unregister).on(back).phase(Phase.SETUP).did()
    }

    @Test fun `a dialog that stops the app still leads to waiting`() {
        start().on(ConnectTapped, ProxyReady, Registered(true), Stopped, back, DiscoverableResult(true)).did(Register).on(ProxyReady, Registered(true)).phase(Phase.WAITING_LAPTOP)
    }

    @Test fun `registration retries then busy`() {
        val r = start(known = a).on(ProxyReady)
        for ((i, ms) in listOf(300L, 800L, 2000L).withIndex()) {
            r.on(if (i % 2 == 0) Registered(false) else TimerFired(TimerId.REGISTER_TIMEOUT)).phase(Phase.STARTING).timer(TimerId.REGISTER_RETRY, ms)
            r.on(Registered(false)).timer(TimerId.REGISTER_RETRY, ms) // reported twice, counted once
            r.on(TimerFired(TimerId.REGISTER_RETRY)).did(Register).timer(TimerId.REGISTER_TIMEOUT, 2000)
        }
        r.on(Registered(false)).phase(Phase.BUSY); assertTrue(r.timers.isEmpty()); r.on(RetryTapped).phase(Phase.STARTING).did(Register).timer(TimerId.PROXY_TIMEOUT, 5000)
        r.on(Registered(false)).timer(TimerId.REGISTER_RETRY, 300).on(Registered(true)).phase(Phase.CONNECTING); assertEquals(0, r.s.registerTries)
    }

    @Test fun `no hid profile`() {
        start(known = a).on(TimerFired(TimerId.PROXY_TIMEOUT)).phase(Phase.UNSUPPORTED).on(RetryTapped).phase(Phase.STARTING).did(Register).timer(TimerId.PROXY_TIMEOUT, 5000)
        start(known = a).on(ProfileUnavailable).phase(Phase.UNSUPPORTED)
    }

    @Test fun `unregistered behind our back`() {
        connected().on(Registered(false)).phase(Phase.STARTING).did(Register).on(Registered(true)).phase(Phase.CONNECTING).did(Connect(a))
        connected().on(Unbonded("AA"), Registered(false)).phase(Phase.SETUP).did()
        waiting().on(Registered(false)).phase(Phase.STARTING).timer(TimerId.REGISTER_TIMEOUT, 2000).on(Registered(true)).phase(Phase.WAITING_LAPTOP).timer(TimerId.DISCOVERABLE, 300_000)
    }

    @Test fun `connection attempts`() {
        val fails = listOf(HostDisconnected("AA"), TimerFired(TimerId.CONNECT_TIMEOUT))
        for (f in fails) {
            val r = ready(a).on(f).phase(Phase.CONNECTING).did().timer(TimerId.CONNECT_RETRY, 1000).on(HostDisconnected("AA")).timer(TimerId.CONNECT_RETRY, 1000)
            r.on(TimerFired(TimerId.CONNECT_RETRY)).did(Connect(a)).on(f).timer(TimerId.CONNECT_RETRY, 3000).on(TimerFired(TimerId.CONNECT_RETRY)).did(Connect(a))
            r.on(f).phase(Phase.UNREACHABLE).timer(TimerId.CONNECT_RETRY, 10_000)
            repeat(3) { r.on(TimerFired(TimerId.CONNECT_RETRY)).phase(Phase.UNREACHABLE).did(Connect(a)).timer(TimerId.CONNECT_RETRY, 10_000).on(HostDisconnected("AA")).phase(Phase.UNREACHABLE) }
            r.on(RetryTapped).phase(Phase.CONNECTING).did(Connect(a)); assertEquals(1, r.s.attempt); r.on(HostConnected(a)).phase(Phase.CONNECTED); assertTrue(r.timers.isEmpty())
        }
    }

    @Test fun `link lost and other hosts`() {
        connected().on(HostConnected(b)).phase(Phase.CONNECTED).did(Disconnect(b)).on(HostConnected(a)).did().on(HostDisconnected("BB")).phase(Phase.CONNECTED).on(HostDisconnected("AA")).phase(Phase.CONNECTING).did(Connect(a))
        val r = waiting().on(HostConnected(b)).phase(Phase.CONNECTED).did(Remember(b)); assertEquals(b, r.s.remembered)
        start(known = b).on(HostConnected(b)).phase(Phase.STARTING).did(Disconnect(b))
    }

    @Test fun `bluetooth off in every phase`() {
        connected().on(BtChanged(false)).phase(Phase.BT_OFF).on(BtChanged(true), ProxyReady, Registered(true)).phase(Phase.CONNECTING)
        start().on(BtChanged(false)).phase(Phase.SETUP)
        waiting().on(BtChanged(false)).phase(Phase.SETUP).on(BtChanged(true)).phase(Phase.SETUP).on(ConnectTapped, ProxyReady, Registered(true)).did(RequestDiscoverable)
        val w = start().on(ConnectTapped, ProxyReady, Registered(true), BtChanged(false)).phase(Phase.STARTING); assertTrue(w.s.pairingWanted); assertTrue(w.timers.isEmpty())
        w.on(DiscoverableResult(true)).phase(Phase.STARTING).did().on(BtChanged(true)).did(Register).on(ProxyReady, Registered(true)).phase(Phase.WAITING_LAPTOP)
        start(perm = false, known = a).on(BtChanged(false)).phase(Phase.NEED_PERMISSION)
        val n = start(perm = false).on(ConnectTapped, DiscoverableResult(true), BtChanged(false)).phase(Phase.NEED_PERMISSION)
        assertEquals(Discoverable.OFF, n.s.discoverable); n.on(PermissionResult(true, false)).did(RequestDiscoverable)
    }

    @Test fun `bond removed`() {
        val r = connected().on(Unbonded("BB")).phase(Phase.CONNECTED).on(Unbonded("AA")).phase(Phase.SETUP).did(Forget)
        assertEquals(Notice.REMOVED, r.s.notice); assertEquals("Thunderobot", r.s.noticeName); assertNull(r.s.remembered); r.on(ConnectTapped); assertNull(r.s.notice)
        val u = waiting().on(Bonded(a), Unbonded("AA")).phase(Phase.SETUP).did(); assertNull(u.s.notice)
    }

    @Test fun `try a paired laptop`() {
        val r = start().on(TryHostTapped(b)).phase(Phase.STARTING).on(ProxyReady, Registered(true)).phase(Phase.CONNECTING).did(Connect(b)); assertNull("only remembered once it connects", r.s.remembered)
        r.on(HostConnected(b)); assertEquals(b, r.s.remembered)
        start(bt = false).on(TryHostTapped(b)).phase(Phase.BT_OFF).did(RequestEnableBt).on(BtChanged(true), ProxyReady, Registered(true)).did(Connect(b))
    }

    @Test fun `change laptop does not undo itself`() {
        val r = connected().on(ChangeLaptopTapped).phase(Phase.SETUP).did(Disconnect(a), Forget)
        r.on(HostDisconnected("AA")).phase(Phase.SETUP).on(HostConnected(a)).phase(Phase.SETUP).did(Disconnect(a))
        r.on(Stopped, back).phase(Phase.SETUP).did()
        connected().on(ChangeLaptopTapped, TryHostTapped(a), HostConnected(a)).phase(Phase.CONNECTED)
        connected().on(ChangeLaptopTapped, ConnectTapped, DiscoverableResult(true), HostConnected(a)).phase(Phase.CONNECTED)
    }

    @Test fun `pair again`() {
        // While linked, the laptop is let go first.
        for (w in listOf(ready(a).on(HostConnected(a)).phase(Phase.CONNECTED), ready(a).phase(Phase.CONNECTING))) {
            w.on(PairAgainTapped).phase(Phase.SETUP).did(Disconnect(a), Forget); assertEquals("Thunderobot", w.s.removeFirstName); assertTrue(w.timers.isEmpty())
            w.on(HostDisconnected(a.address)).phase(Phase.SETUP).on(ConnectTapped).did(RequestDiscoverable)
        }
        val r = ready(a).on(PairAgainTapped).phase(Phase.SETUP).did(Disconnect(a), Forget); assertEquals("Thunderobot", r.s.removeFirstName); assertFalse(r.s.pairingWanted); assertTrue(r.timers.isEmpty())
        r.on(ConnectTapped).did(RequestDiscoverable); assertNull(r.s.removeFirstName)
    }

    @Test fun `second pairing asks for visibility again after every end of the first`() {
        val ends = listOf(listOf(CancelTapped), listOf(TimerFired(TimerId.DISCOVERABLE)), listOf(BtChanged(false), BtChanged(true)), listOf(Stopped, back), listOf(Bonded(a), Unbonded("AA")), listOf(HostConnected(a), ChangeLaptopTapped))
        for (e in ends) { val r = waiting().on(*e.toTypedArray()).phase(Phase.SETUP); val before = r.all.count { it == RequestDiscoverable }
            r.on(ConnectTapped); if (!r.s.registered) r.on(ProxyReady, Registered(true)); assertEquals("$e", before + 1, r.all.count { it == RequestDiscoverable }) }
    }

    @Test fun `busy and unsupported wait for a tap or a real change`() {
        for (stuck in listOf(Phase.BUSY, Phase.UNSUPPORTED)) {
            fun at() = Run(ConnState(phase = stuck, started = true, permission = true, btOn = true, remembered = a, registerTries = 3))
            for (e in listOf(ProxyReady, Registered(false), ProfileUnavailable, ConnectTapped, TryHostTapped(b), Bonded(b), HostDisconnected("AA"), Unbonded("BB"), BondedList(listOf(a)), PermissionResult(true, false), BtChanged(true), SendStalled)) at().on(e).phase(stuck)
            at().on(RetryTapped).phase(Phase.STARTING).did(Register); at().on(BtChanged(false)).phase(Phase.BT_OFF).on(BtChanged(true)).phase(Phase.STARTING); at().on(Registered(true)).phase(Phase.CONNECTING)
            at().on(PermissionResult(false, false)).phase(Phase.NEED_PERMISSION); at().on(ChangeLaptopTapped).phase(Phase.SETUP); at().on(Unbonded("AA")).phase(Phase.SETUP)
            Run(ConnState(phase = stuck, started = true, permission = true, remembered = a)).on(RetryTapped).phase(Phase.BT_OFF)
        }
    }

    @Test fun `laptop stops taking reports`() {
        val r = connected().on(SendStalled).phase(Phase.CONNECTING).did(Disconnect(a)).timer(TimerId.CONNECT_RETRY, 1000).on(HostDisconnected("AA")).timer(TimerId.CONNECT_RETRY, 1000)
        r.on(TimerFired(TimerId.CONNECT_RETRY)).did(Connect(a)); assertEquals(2, r.s.attempt); waiting().on(SendStalled).phase(Phase.WAITING_LAPTOP).did()
    }

    @Test fun `screen stays on`() {
        val on = setOf(Phase.WAITING_LAPTOP, Phase.CONNECTING, Phase.CONNECTED)
        for (p in Phase.values()) for (pairing in listOf(false, true)) assertEquals("$p", p in on || (p == Phase.STARTING && pairing), ConnState(phase = p, pairingWanted = pairing).keepScreenOn)
    }

    @Test fun `permission revoked`() {
        val r = connected().on(PermissionResult(false, false)).phase(Phase.NEED_PERMISSION); assertTrue(r.timers.isEmpty()); r.on(PermissionResult(true, false)).phase(Phase.STARTING).did(Register)
    }

    @Test fun `stop cancels everything and nothing happens until the next start`() {
        val r = connected().on(Stopped).did(Disconnect(a), Unregister); assertTrue(r.timers.isEmpty()); val s = r.s
        r.on(HostConnected(a), BtChanged(false), ConnectTapped); assertEquals(s, r.s); assertTrue(r.last.isEmpty())
    }

    @Test fun `random events`() {
        val taps = listOf(Stopped, ProfileUnavailable, ProxyReady, SendStalled, ConnectTapped, ConnectTapped, RetryTapped, PairAgainTapped, CancelTapped, ChangeLaptopTapped, Registered(true), Registered(true), Registered(false),
            BtChanged(true), BtChanged(true), BtChanged(false), PermissionResult(true, false), PermissionResult(false, true), DiscoverableResult(true), DiscoverableResult(false),
            Started(true, true, true, a, listOf(a)), Started(true, false, false, null, emptyList())) + listOf(a, b).flatMap { listOf(Bonded(it), Unbonded(it.address), HostConnected(it), HostConnected(it), HostDisconnected(it.address), TryHostTapped(it)) }
        repeat(3000) { seed ->
            val rnd = Random(seed); val r = start()
            repeat(60) {
                val e = r.timers.keys.toList().randomOrNull(rnd)?.takeIf { rnd.nextInt(3) == 0 }?.let { TimerFired(it) } ?: taps.random(rnd); val before = r.s.phase; r.on(e); val s = r.s
                val why = "seed $seed: $before + $e -> $s ${r.timers}"
                assertFalse(why, s.pairingWanted && (s.remembered != null || s.target != null))
                if (s.started) {
                    if (s.phase == Phase.CONNECTED) assertTrue(why, s.target != null && s.remembered == s.target && s.registered)
                    if (s.phase == Phase.CONNECTING) assertTrue(why, s.registered && s.target != null && r.timers.keys.any { it in listOf(TimerId.CONNECT_TIMEOUT, TimerId.CONNECT_RETRY, TimerId.BOND_GRACE) })
                    if (s.phase == Phase.UNREACHABLE) assertTrue(why, TimerId.CONNECT_RETRY in r.timers)
                    if (s.phase == Phase.WAITING_LAPTOP) assertTrue(why, s.registered && s.discoverable == Discoverable.ON && TimerId.DISCOVERABLE in r.timers)
                    if (s.phase == Phase.STARTING) assertTrue(why, r.timers.keys.any { it in listOf(TimerId.PROXY_TIMEOUT, TimerId.REGISTER_TIMEOUT, TimerId.REGISTER_RETRY) } || s.pairingWanted)
                } else assertTrue(why, r.timers.isEmpty())
            }
        }
    }
}
