package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** QA: J-CON 10 to 14. Random walks over a small world that behaves like Android and Windows. */
class QaConnWalkTest {
    private val pc = Host("A", "PC"); private val other = Host("B", "Other")

    /** Carries out the effects the way :app does and keeps the running timers. */
    private class World(var s: ConnState = ConnState()) {
        val timers = LinkedHashMap<TimerId, Long>(); val log = ArrayList<String>(); var prefs: Host? = null
        var dialog = false; var discoverableAsked = 0
        fun send(e: ConnEvent): List<ConnEffect> {
            val t = ConnReducer.reduce(s, e); log += "$e -> ${t.state.phase} ${t.effects.filter { it !is ConnEffect.CancelTimer }}"; s = t.state
            t.effects.forEach { when (it) {
                is ConnEffect.StartTimer -> timers[it.id] = it.ms; is ConnEffect.CancelTimer -> timers.remove(it.id)
                is ConnEffect.Remember -> prefs = it.host; ConnEffect.Forget -> prefs = null
                ConnEffect.RequestDiscoverable -> { dialog = true; discoverableAsked++ } else -> Unit } }
            return t.effects
        }
        fun fire(id: TimerId) { timers.remove(id); send(ConnEvent.TimerFired(id)) }
    }

    private fun check(w: World, seed: Int) {
        val s = w.s; val m = "seed $seed\n" + w.log.takeLast(12).joinToString("\n")
        if (!s.started) { assertTrue(m, w.timers.isEmpty()); return }
        if (s.pairingWanted) { assertNull(m, s.remembered); assertNull(m, s.target) }
        when (s.phase) {
            Phase.CONNECTED -> { assertNotNull(m, s.target); assertEquals(m, s.target, s.remembered); assertTrue(m, s.registered && s.btOn && s.permission); assertTrue(m, w.timers.isEmpty()) }
            Phase.WAITING_LAPTOP -> { assertTrue(m, s.registered && s.discoverable == Discoverable.ON); assertTrue(m, TimerId.DISCOVERABLE in w.timers) }
            Phase.CONNECTING -> assertTrue(m, s.target != null && w.timers.keys.any { it in setOf(TimerId.BOND_GRACE, TimerId.CONNECT_TIMEOUT, TimerId.CONNECT_RETRY) })
            Phase.UNREACHABLE -> assertTrue(m, TimerId.CONNECT_RETRY in w.timers)
            // Never stuck: a registration is running, or a dialog of the system is open.
            Phase.STARTING -> assertTrue(m, w.dialog || w.timers.keys.any { it in setOf(TimerId.PROXY_TIMEOUT, TimerId.REGISTER_TIMEOUT, TimerId.REGISTER_RETRY) } || TimerId.DISCOVERABLE in w.timers)
            Phase.SETUP -> { assertFalse(m, s.pairingWanted); assertNull(m, s.target); assertNull(m, s.remembered); assertEquals(m, Discoverable.OFF, s.discoverable) }
            else -> Unit
        }
        assertEquals("remembered on disk\n$m", s.remembered, w.prefs)
    }

    @Test fun `random walks keep every invariant`() {
        repeat(20_000) { seed ->
            val r = Random(seed); val w = World(); var perm = r.nextBoolean(); var bt = r.nextBoolean()
            if (r.nextBoolean()) w.prefs = pc
            fun start() = w.send(ConnEvent.Started(true, perm, bt, w.prefs, if (perm) listOf(pc) else emptyList()))
            start(); check(w, seed)
            repeat(40) {
                val h = if (r.nextInt(4) == 0) other else pc
                when (r.nextInt(20)) {
                    0 -> { w.send(ConnEvent.Stopped); check(w, seed); if (r.nextBoolean()) perm = r.nextBoolean(); if (r.nextBoolean()) bt = r.nextBoolean(); start() }
                    1 -> { perm = r.nextBoolean(); w.send(ConnEvent.PermissionResult(perm, !perm && r.nextBoolean())) }
                    2 -> { bt = !bt; w.send(ConnEvent.BtChanged(bt)) }
                    3 -> w.send(ConnEvent.ProxyReady)
                    4, 5 -> if (bt && perm) w.send(ConnEvent.Registered(true))
                    6 -> w.send(ConnEvent.Registered(false))
                    7, 8 -> if (w.dialog && w.s.permission) { w.dialog = false; val ok = r.nextInt(3) > 0; if (ok && !bt) { bt = true; w.send(ConnEvent.BtChanged(true)) }; w.send(ConnEvent.DiscoverableResult(ok)) }
                    9 -> w.send(ConnEvent.Bonded(h))
                    10 -> w.send(ConnEvent.Unbonded(h.address))
                    11 -> { val before = w.s; val fx = w.send(ConnEvent.HostConnected(h))
                        val allowed = before.registered && (before.pairingWanted || h == before.target || h == before.remembered)
                        if (allowed) assertEquals(Phase.CONNECTED, w.s.phase) else { assertEquals(before, w.s); assertEquals(listOf(ConnEffect.Disconnect(h)), fx) } }
                    12 -> { val before = w.s; w.send(ConnEvent.HostDisconnected(h.address)); if (before.phase == Phase.CONNECTED && h == before.target) assertEquals(Phase.CONNECTING, w.s.phase) }
                    13 -> w.send(ConnEvent.SendStalled)
                    14, 15 -> w.timers.keys.randomOrNull(r)?.let { w.fire(it) }
                    16 -> if (!w.dialog) { val asked = w.discoverableAsked; val inSetup = w.s.phase == Phase.SETUP; w.send(ConnEvent.ConnectTapped); assertTrue(w.discoverableAsked - asked <= 1); assertTrue(!inSetup || w.s.discoverable != Discoverable.ON) }
                    17 -> if (!w.dialog) w.send(listOf(ConnEvent.TryHostTapped(pc), ConnEvent.RetryTapped, ConnEvent.PairAgainTapped).random(r))
                    18 -> if (!w.dialog) w.send(listOf(ConnEvent.CancelTapped, ConnEvent.ChangeLaptopTapped).random(r))
                    else -> TimerId.values().filter { it !in w.timers }.random(r).let { id -> val before = w.s; if (id == TimerId.BOND_GRACE || id == TimerId.REGISTER_RETRY) { w.send(ConnEvent.TimerFired(id)); assertEquals("late $id", before, w.s) } }
                }
                check(w, seed)
            }
        }
    }

    /** From wherever a walk ends, a person with working hardware must be able to connect. */
    @Test fun `every state has a way out`() {
        repeat(5_000) { seed ->
            val r = Random(seed); val w = World()
            w.send(ConnEvent.Started(true, true, true, if (r.nextBoolean()) pc.also { w.prefs = it } else null, listOf(pc)))
            repeat(r.nextInt(25)) {
                when (r.nextInt(9)) {
                    0 -> w.send(ConnEvent.Registered(r.nextBoolean())); 1 -> if (!w.dialog) w.send(ConnEvent.ConnectTapped); 2 -> w.send(ConnEvent.Bonded(pc)); 3 -> w.send(ConnEvent.HostConnected(pc))
                    4 -> w.timers.keys.randomOrNull(r)?.let { w.fire(it) }; 5 -> w.send(ConnEvent.HostDisconnected("A")); 6 -> w.send(ConnEvent.ChangeLaptopTapped)
                    7 -> if (w.dialog) { w.dialog = false; w.send(ConnEvent.DiscoverableResult(r.nextBoolean())) }; else -> w.send(ConnEvent.BtChanged(r.nextBoolean()))
                }
            }
            var steps = 0
            while (w.s.phase != Phase.CONNECTED && steps++ < 30) when {
                !w.s.btOn && !w.dialog -> w.send(ConnEvent.BtChanged(true))
                w.dialog -> { w.dialog = false; w.send(ConnEvent.BtChanged(true)); w.send(ConnEvent.DiscoverableResult(true)) }
                w.s.phase == Phase.SETUP -> w.send(ConnEvent.ConnectTapped)
                w.s.phase == Phase.BUSY || w.s.phase == Phase.UNSUPPORTED -> w.send(ConnEvent.RetryTapped)
                w.s.phase == Phase.STARTING -> w.send(ConnEvent.Registered(true))
                else -> w.send(ConnEvent.HostConnected(pc))
            }
            assertEquals("seed $seed\n" + w.log.takeLast(15).joinToString("\n"), Phase.CONNECTED, w.s.phase)
        }
    }
}
