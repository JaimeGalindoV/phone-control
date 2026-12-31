package com.btkeytrackpad.xboxtest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.btkeytrackpad.BuildConfig
import com.btkeytrackpad.ControllerView
import com.btkeytrackpad.R
import com.btkeytrackpad.core.ControllerSession
import com.btkeytrackpad.core.NotifyGate
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.PadUi
import com.btkeytrackpad.dp
import com.btkeytrackpad.keyBackground
import java.util.Locale

/** One screen with two views, the list of checks and the controller, so that turning the phone restarts nothing. */
@SuppressLint("MissingPermission")
class XboxActivity : Activity(), PadUi {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("xbox", Context.MODE_PRIVATE) }
    private lateinit var log: XboxLog
    private lateinit var server: XboxServer
    private lateinit var session: ControllerSession
    private lateinit var controller: ControllerView
    private lateinit var list: View
    private lateinit var root: FrameLayout
    private lateinit var problem: Button
    private lateinit var problemText: TextView
    private lateinit var steps: TextView
    private lateinit var showButton: Button
    private lateinit var showHint: TextView
    private lateinit var notReceiving: TextView
    private val rows = LinkedHashMap<Check, TextView>()
    private lateinit var statsView: TextView

    private var adapter: BluetoothAdapter? = null
    private var stats: List<String> = emptyList()
    private var ready = false
    private var playing = false
    private var asked = false
    private var lastBack = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        adapter = getSystemService(BluetoothManager::class.java)?.adapter
        log = XboxLog { handler.post(refresh) }
        val battery = getSystemService(BatteryManager::class.java)
        server = XboxServer(
            radioFactory(this), StoredSubscriptions(), log, { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) },
            onReady = { handler.post { onReady(it) } },
        )
        server.keepLink(prefs.getBoolean(KEEP_LINK, false))
        session = ControllerSession(server, this)
        buildScreen()
        show(controller = false)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
        startServer(tapped = !asked)
        handler.post(everySecond)
    }

    override fun onPause() {
        super.onPause()
        session.releaseAll()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(everySecond)
        unregisterReceiver(receiver)
        server.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        server.close()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) session.releaseAll()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = SystemClock.elapsedRealtime()
        if (!playing) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        } else if (now - lastBack > BACK_MS) {
            lastBack = now
            Toast.makeText(this, R.string.xbox_back, Toast.LENGTH_SHORT).show()
        } else {
            show(controller = false)
        }
    }

    // --- permission and Bluetooth ---

    /** Opens the server, or shows what is missing. [tapped]: may ask with a dialog. */
    private fun startServer(tapped: Boolean) {
        val allowed = hasPermission()
        val on = adapter?.isEnabled == true
        problem.visibility = if (allowed && on) View.GONE else View.VISIBLE
        problemText.visibility = problem.visibility
        if (allowed && on) {
            forgetUnpaired()
            return server.start()
        }
        problemText.setText(if (allowed) R.string.bt_off else R.string.permission)
        problem.setText(if (allowed) R.string.bt_turn_on else R.string.permission_allow)
        if (!allowed && tapped) {
            asked = true
            if (Build.VERSION.SDK_INT >= 31) requestPermissions(PERMISSIONS, 1)
        }
    }

    private fun onProblemTapped() {
        if (hasPermission()) return launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        // Android shows no dialog after two refusals; its settings page always works.
        if (shouldShowRequestPermissionRationale(PERMISSIONS[0])) startServer(tapped = true)
        else launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun launch(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        log.event("no screen for ${intent.action}")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) = startServer(tapped = false)

    private fun hasPermission() = PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_ON -> startServer(tapped = false)
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                        server.onBluetoothOff()
                        startServer(tapped = false)
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    @Suppress("DEPRECATION")
                    val device: BluetoothDevice = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
                    server.onBondChanged(device, intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0))
                }
            }
        }
    }

    /** Laptops that were unpaired while the app was closed. */
    private fun forgetUnpaired() = try {
        val paired = adapter?.bondedDevices.orEmpty().map { it.address }.toSet()
        prefs.edit().putStringSet(SUBSCRIBED, prefs.getStringSet(SUBSCRIBED, null).orEmpty() intersect paired).apply()
    } catch (e: SecurityException) {
        log.event(e.javaClass.simpleName)
    } catch (e: IllegalStateException) {
        log.event(e.javaClass.simpleName)
    }

    private inner class StoredSubscriptions : XboxServer.Subscriptions {
        private val stored get() = prefs.getStringSet(SUBSCRIBED, null).orEmpty()
        override fun contains(address: String) = address in stored
        override fun add(address: String) = prefs.edit().putStringSet(SUBSCRIBED, stored + address).apply()
        override fun remove(address: String) = prefs.edit().putStringSet(SUBSCRIBED, stored - address).apply()
    }

    // --- controller ---

    private fun onReady(value: Boolean) {
        ready = value
        session.onConnected(ready && playing)
        showReady()
    }

    private fun showReady() {
        showButton.isEnabled = ready
        showButton.alpha = if (ready) 1f else 0.4f
        showHint.visibility = if (ready) View.GONE else View.VISIBLE
        notReceiving.visibility = if (playing && !ready) View.VISIBLE else View.GONE
    }

    override fun padChanged(state: PadState) {
        if (::controller.isInitialized) controller.show(state)
    }

    override fun pressed() {
        controller.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun show(controller: Boolean) {
        playing = controller
        session.onConnected(ready && playing)
        this.controller.visibility = if (controller) View.VISIBLE else View.GONE
        list.visibility = if (controller) View.GONE else View.VISIBLE
        showReady()
        requestedOrientation = if (controller) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        showSystemBars(!controller)
        root.requestLayout()
    }

    private fun showSystemBars(visible: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = window.insetsController ?: return
            bars.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) bars.show(WindowInsets.Type.systemBars()) else bars.hide(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (visible) 0 else
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    // --- list ---

    private fun buildScreen() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        fun text(size: Float, color: Int = R.color.text) = TextView(this).apply {
            textSize = size
            setTextColor(getColor(color))
            column.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        fun button(label: Int, color: Int, textColor: Int, onTap: () -> Unit) = Button(this).apply {
            setText(label)
            isAllCaps = false
            textSize = 17f
            minHeight = dp(52)
            setTextColor(getColor(textColor))
            background = keyBackground(this, color)
            stateListAnimator = null
            setOnClickListener { onTap() }
            column.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        text(24f).setText(R.string.xbox_name)
        problemText = text(17f)
        problem = button(R.string.permission_allow, R.color.accent, R.color.on_accent, ::onProblemTapped)
        for (c in Check.values()) rows[c] = text(16f)
        statsView = text(14f, R.color.text_dim)
        showButton = button(R.string.xbox_show, R.color.accent, R.color.on_accent) { show(controller = true) }
        showHint = text(14f, R.color.text_dim).apply { setText(R.string.xbox_show_wait) }
        button(R.string.xbox_copy, R.color.key, R.color.text, ::copyReport)
        column.addView(Switch(this).apply {
            setText(R.string.xbox_keep_link)
            textSize = 16f
            minHeight = dp(48)
            setTextColor(getColor(R.color.text))
            isChecked = prefs.getBoolean(KEEP_LINK, false)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(KEEP_LINK, on).apply()
                server.keepLink(on)
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = column.dp(12) })
        text(14f, R.color.text_dim).setText(R.string.xbox_keep_link_hint)
        steps = text(15f, R.color.text_dim).apply { setText(R.string.steps) }

        list = ScrollView(this).apply { addView(column) }
        controller = ControllerView(this, session, onKeyboard = { show(controller = false) }, onMenu = null)
        notReceiving = TextView(this).apply {
            setText(R.string.xbox_not_receiving)
            textSize = 14f
            setTextColor(getColor(R.color.pad_b))
        }
        root = object : FrameLayout(this) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (Build.VERSION.SDK_INT < 29) return
                val edge = dp(40)
                systemGestureExclusionRects = if (!playing) emptyList() else
                    listOf(Rect(0, 0, edge + paddingLeft, height), Rect(width - edge - paddingRight, 0, width, height))
            }
        }.apply {
            setBackgroundColor(getColor(R.color.background))
            addView(list)
            addView(controller)
            addView(notReceiving, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            }
        }
        refresh.run()
    }

    private val refresh = Runnable {
        val lines = log.lines()
        for ((c, view) in rows) {
            val line = lines.getValue(c)
            view.text = describe(c, line)
            view.setTextColor(getColor(when (line.mark) { Mark.OK -> R.color.pad_a; Mark.FAILED -> R.color.pad_b; Mark.PENDING -> R.color.text_dim }))
        }
        steps.visibility = if (lines.getValue(Check.LAPTOP).mark == Mark.OK) View.GONE else View.VISIBLE
        statsView.text = stats.joinToString("\n")
    }

    private fun describe(c: Check, line: Line): String {
        val mark = when (line.mark) { Mark.OK -> "✓"; Mark.FAILED -> "✗"; Mark.PENDING -> "○" }
        val more = listOfNotNull(
            line.code?.let { getString(R.string.detail_code, it.toString()) },
            when (line.detail) {
                Detail.NO_NAME -> getString(R.string.detail_no_name)
                Detail.REFUSED -> getString(R.string.detail_refused)
                Detail.GONE -> getString(R.string.detail_gone)
                null -> null
            },
            line.map?.let { getString(R.string.detail_map, it.bytes, it.offset, it.mtu?.let { m -> "MTU $m" } ?: getString(R.string.detail_mtu_unknown)) },
            getString(R.string.xbox_seconds, XboxLog.seconds(line.atMs)).takeIf { line.mark != Mark.PENDING || line.detail != null },
        )
        return "$mark  ${getString(c.label)}" + if (more.isEmpty()) "" else more.joinToString(", ", " (", ")")
    }

    private val everySecond = object : Runnable {
        override fun run() {
            readStats {}
            handler.postDelayed(this, 1_000)
        }
    }

    private fun readStats(then: () -> Unit) = server.stats { s ->
        val text = describe(s)
        handler.post {
            stats = text
            refresh.run()
            then()
        }
    }

    private fun describe(s: NotifyGate.Stats) = listOf(
        getString(R.string.stat_reports, s.sent, s.failed),
        getString(R.string.stat_rate, s.bestSecond),
        getString(R.string.stat_time, String.format(Locale.ROOT, "%.1f", s.averageMs), s.worstMs),
        getString(R.string.stat_late, s.late),
    )

    private fun copyReport() = readStats {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.xbox_name), report()))
        Toast.makeText(this, R.string.xbox_copied, Toast.LENGTH_SHORT).show()
    }

    /** No addresses, names or typed text. */
    private fun report(): String {
        val lines = log.lines()
        val head = "${getString(R.string.xbox_name)} ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})"
        return (listOf(head, "") + Check.values().map { describe(it, lines.getValue(it)) } + "" + stats + "" + "keep link ${if (prefs.getBoolean(KEEP_LINK, false)) "on" else "off"}" + log.events()).joinToString("\n")
    }

    companion object {
        private const val SUBSCRIBED = "subscribed"
        private const val KEEP_LINK = "keepLink"
        private const val BACK_MS = 2_000L
        private val PERMISSIONS = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyArray()
        }

        /** Tests replace it. */
        internal var radioFactory: (Context) -> GattRadio = ::AndroidRadio
    }
}
