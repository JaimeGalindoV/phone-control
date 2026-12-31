package com.btkeytrackpad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.btkeytrackpad.core.ConnEffect
import com.btkeytrackpad.core.ConnEvent
import com.btkeytrackpad.core.ConnReducer
import com.btkeytrackpad.core.ConnState
import com.btkeytrackpad.core.ControllerSession
import com.btkeytrackpad.core.HidDescriptor
import com.btkeytrackpad.core.HostLeds
import com.btkeytrackpad.core.InputSession
import com.btkeytrackpad.core.InputUi
import com.btkeytrackpad.core.LayoutId
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.PadUi
import com.btkeytrackpad.core.Phase
import com.btkeytrackpad.core.TimerId

/** The one screen: runs the connection's effects, draws its state and hands input to [InputSession] or [ControllerSession]. */
@SuppressLint("MissingPermission") // Bluetooth calls go through bluetooth()
class MainActivity : Activity(), HidController.Listener, InputUi, PadUi {
    private lateinit var prefs: Prefs
    private lateinit var hid: HidController
    private lateinit var session: InputSession
    private lateinit var padSession: ControllerSession
    private var adapter: BluetoothAdapter? = null
    private lateinit var imm: InputMethodManager

    private var state = ConnState()
    private val handler = Handler(Looper.getMainLooper())
    private val timers = HashMap<TimerId, Runnable>()
    private var visibleUntil = 0L

    private lateinit var screen: ScreenLayout
    private lateinit var dot: GradientDrawable
    private lateinit var dotView: View
    private lateinit var spareButton: ImageButton
    private lateinit var title: TextView
    private lateinit var chip: TextView
    private lateinit var capture: KeyCaptureView
    private lateinit var trackpad: TrackpadView
    private lateinit var hint: TextView
    private lateinit var notice: TextView
    private lateinit var keyRow: KeyRowView
    private lateinit var panel: SetupPanelView
    private lateinit var controller: ControllerView
    private lateinit var modeButtons: Map<Mode, ImageButton>

    private var mode = Mode.KEYBOARD
    private var connected = false

    /** Keyboard mode and connected. */
    private var typing = false

    /** Controller mode and connected to a laptop that knows it. */
    private var playing = false

    /** The panel that asks to pair once more for the controller. */
    private var stepShown = false
    private var keyboardWanted = false
    private var keyboardVisible = false
    private var tallest = 0
    private var tallestWidth = 0
    private var lastBack = 0L
    private val cantType = LinkedHashSet<Int>()

    // --- lifecycle ---

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        imm = getSystemService(InputMethodManager::class.java)
        adapter = getSystemService(BluetoothManager::class.java)?.adapter
        hid = HidController(this, adapter, this)
        mode = prefs.mode
        capture = KeyCaptureView(this)
        padSession = ControllerSession(hid, this)
        session = InputSession(prefs.layout, hid, this)
        session.sensitivity = prefs.sensitivity
        session.naturalScroll = prefs.naturalScroll
        capture.session = session
        capture.exactTyping = prefs.exactTyping
        buildScreen()
        render()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
        val on = adapter?.isEnabled == true
        dispatch(ConnEvent.Started(adapter != null, hasPermission(), on, prefs.remembered, bondedComputers()))
        // The laptop may have been forgotten in the phone's settings meanwhile.
        val known = prefs.remembered
        if (known != null && on && hasPermission() && bluetooth(true) { adapter?.bondedDevices.orEmpty().any { it.address == known.address } } == false) {
            forgetPad(known.address)
            dispatch(ConnEvent.Unbonded(known.address))
        }
    }

    override fun onPause() {
        super.onPause()
        releaseInput()
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(receiver)
        dispatch(ConnEvent.Stopped)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        hid.close()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) releaseInput() else if (typing && keyboardWanted) showKeyboard()
    }

    private fun releaseInput() {
        session.releaseAll()
        padSession.releaseAll()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = SystemClock.elapsedRealtime()
        if (connected && now - lastBack > EXIT_MS) {
            lastBack = now
            Toast.makeText(this, R.string.exit, Toast.LENGTH_SHORT).show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // --- connection ---

    override fun onConnEvent(event: ConnEvent) = dispatch(event)

    override fun onLeds(leds: HostLeds) = session.onLeds(leds)

    override fun onInputLost() = session.releaseAll()

    private fun dispatch(event: ConnEvent) {
        if (event is ConnEvent.DiscoverableResult) visibleUntil = SystemClock.elapsedRealtime() + event.seconds * 1000L
        if (event is ConnEvent.BtChanged && !event.on) hid.onBluetoothOff()
        val t = ConnReducer.reduce(state, event)
        val changed = t.state != state
        state = t.state
        t.effects.forEach(::perform)
        if (changed) render()
    }

    private fun perform(e: ConnEffect) {
        when (e) {
            ConnEffect.RequestPermission ->
                if (Build.VERSION.SDK_INT >= 31) requestPermissions(PERMISSIONS, REQUEST_PERMISSION)
            ConnEffect.OpenAppSettings ->
                launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)), 0)
            ConnEffect.RequestEnableBt -> launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 0)
            ConnEffect.RequestDiscoverable -> {
                val ask = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, VISIBLE_S)
                if (!launch(ask, REQUEST_DISCOVERABLE)) handler.post { dispatch(ConnEvent.DiscoverableResult(false)) }
            }
            ConnEffect.Register -> hid.register()
            ConnEffect.Unregister -> hid.unregister()
            is ConnEffect.Connect -> hid.connect(e.host)
            is ConnEffect.Disconnect -> hid.disconnect(e.host)
            is ConnEffect.Remember -> prefs.remembered = e.host
            ConnEffect.Forget -> prefs.remembered = null
            is ConnEffect.StartTimer -> {
                cancelTimer(e.id)
                val fire = Runnable {
                    timers.remove(e.id)
                    dispatch(ConnEvent.TimerFired(e.id))
                }
                timers[e.id] = fire
                handler.postDelayed(fire, e.ms)
            }
            is ConnEffect.CancelTimer -> cancelTimer(e.id)
        }
    }

    private fun cancelTimer(id: TimerId) {
        timers.remove(id)?.let(handler::removeCallbacks)
    }

    @Suppress("DEPRECATION")
    private fun launch(intent: Intent, request: Int): Boolean = try {
        startActivityForResult(intent, request)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        handler.post { dispatch(ConnEvent.PermissionResult(granted = false, blocked = false)) }
        false
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // The result of the visibility dialog is the number of seconds, or RESULT_CANCELED (0).
        if (requestCode == REQUEST_DISCOVERABLE) dispatch(ConnEvent.DiscoverableResult(resultCode > 0, resultCode.coerceAtLeast(0)))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        if (requestCode != REQUEST_PERMISSION) return
        val granted = hasPermission()
        // Android says "no rationale" both when it will not ask again and when the dialog was only dismissed.
        // It is blocked only if there was a real refusal before.
        val mayAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
        val blocked = !granted && grantResults.isNotEmpty() && !mayAskAgain && prefs.permissionDenied
        prefs.permissionDenied = !granted && (mayAskAgain || prefs.permissionDenied)
        dispatch(ConnEvent.PermissionResult(granted, blocked))
        if (granted) dispatch(ConnEvent.BondedList(bondedComputers()))
    }

    private fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 || PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_ON -> {
                        dispatch(ConnEvent.BtChanged(true))
                        dispatch(ConnEvent.BondedList(bondedComputers()))
                    }
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> dispatch(ConnEvent.BtChanged(false))
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> onBondChanged(intent)
            }
        }
    }

    private fun onBondChanged(intent: Intent) {
        @Suppress("DEPRECATION")
        val device: BluetoothDevice = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        val now = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0)
        val before = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, 0)
        if (now == BluetoothDevice.BOND_BONDED && state.registered) rememberPad(device.address)
        if (now == BluetoothDevice.BOND_NONE) forgetPad(device.address)
        bluetooth(Unit) {
            if (now == BluetoothDevice.BOND_BONDED) {
                if (device.mayBeComputer()) dispatch(ConnEvent.Bonded(device.toHost()))
            } else if (now == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDED) {
                dispatch(ConnEvent.Unbonded(device.address))
            }
        }
        dispatch(ConnEvent.BondedList(bondedComputers()))
    }

    /** This laptop has read the descriptor that includes the controller. */
    private fun rememberPad(address: String) {
        prefs.padLaptops += address to HidDescriptor.VERSION
        render()
    }

    private fun forgetPad(address: String) {
        if (address !in prefs.padLaptops) return
        prefs.padLaptops -= address
        render()
    }

    private fun bondedComputers() = if (!hasPermission()) emptyList() else bluetooth(emptyList()) {
        adapter?.bondedDevices.orEmpty().filter { it.isComputer() }.map { it.toHost() }
    }

    private fun phoneName(): String {
        val name = if (hasPermission()) bluetooth(null) { adapter?.name } else null
        return name ?: Build.MODEL
    }

    private fun <T> bluetooth(fallback: T, call: () -> T): T = try {
        call()
    } catch (e: SecurityException) {
        handler.post { dispatch(ConnEvent.PermissionResult(granted = false, blocked = false)) }
        fallback
    }

    // --- screen ---

    private fun buildScreen() {
        dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        dotView = View(this).apply { background = dot }
        title = TextView(this).apply {
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(getColor(R.color.text))
        }
        chip = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            minWidth = dp(56)
            setPadding(dp(12), 0, dp(12), 0)
            setTextColor(getColor(R.color.accent))
            background = keyBackground(this, R.color.key)
            setOnClickListener { chooseLayout(it) }
        }
        modeButtons = mapOf(
            Mode.KEYBOARD to modeButton(Mode.KEYBOARD, R.drawable.ic_keyboard, R.string.mode_keyboard),
            Mode.CONTROLLER to modeButton(Mode.CONTROLLER, R.drawable.ic_gamepad, R.string.mode_controller),
        )
        val status = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(dotView, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) })
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            for (b in modeButtons.values) addView(b, LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.MATCH_PARENT))
            addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(4) })
            addView(
                ImageButton(context).apply {
                    setImageResource(R.drawable.ic_menu)
                    contentDescription = getString(R.string.menu)
                    background = keyBackground(this, R.color.background)
                    setOnClickListener { if (mode == Mode.CONTROLLER) openPadMenu(it) else openMenu(it) }
                },
                LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.MATCH_PARENT),
            )
        }

        trackpad = TrackpadView(this).also {
            it.session = session
            it.onUsed = {
                if (!prefs.hintSeen) {
                    prefs.hintSeen = true
                    hint.visibility = View.GONE
                }
            }
        }
        hint = TextView(this).apply {
            setText(R.string.trackpad_hint)
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(getColor(R.color.text_dim))
            setPadding(dp(24), 0, dp(24), 0)
            visibility = if (prefs.hintSeen) View.GONE else View.VISIBLE
        }
        notice = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(getColor(R.color.on_accent))
            background = keyBackground(this, R.color.accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        spareButton = keyboardButton(this, ::toggleKeyboard)
        val pad = FrameLayout(this).apply {
            addView(trackpad)
            val wrap = FrameLayout.LayoutParams.WRAP_CONTENT
            addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, wrap, Gravity.CENTER))
            addView(notice, FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
            addView(spareButton, FrameLayout.LayoutParams(dp(56), dp(48), Gravity.BOTTOM or Gravity.START))
            // An invisible text field of 1 dp: it needs a size to be able to take the focus.
            addView(capture, FrameLayout.LayoutParams(dp(1), dp(1)))
        }
        keyRow = KeyRowView(this, session, ::toggleKeyboard)
        panel = SetupPanelView(this, ::dispatch)
        controller = ControllerView(this, padSession, onKeyboard = { setMode(Mode.KEYBOARD) }, onMenu = ::openPadMenu)
        screen = ScreenLayout(this, status, pad, keyRow, panel, spareButton, controller)
        setContentView(screen)

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            screen.setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                onKeyboardVisible(insets.isVisible(WindowInsets.Type.ime()))
                WindowInsets.CONSUMED
            }
        } else {
            screen.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                val height = bottom - top
                if (right - left != tallestWidth || height > tallest) {
                    tallestWidth = right - left
                    tallest = height
                }
                onKeyboardVisible(tallest - height > screen.dp(150))
            }
        }
        showLayout()
    }

    private fun modeButton(m: Mode, icon: Int, name: Int) = ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = getString(name)
        setOnClickListener { setMode(m) }
    }

    /** Only the screen changes: the laptop always sees keyboard, mouse and controller. */
    private fun setMode(m: Mode) {
        if (m == mode) return
        releaseInput()
        mode = m
        prefs.mode = m
        render()
    }

    private fun render() {
        val now = state.started && state.phase == Phase.CONNECTED
        val host = state.target
        // Once shown it stays while the link is down, so removing the phone in Windows first does not take it away.
        stepShown = mode == Mode.CONTROLLER && host != null && !prefs.knowsPad(host.address) &&
            (now || stepShown && state.phase == Phase.CONNECTING)
        if (now != connected) {
            connected = now
            hid.setActive(if (now) host else null)
            session.onConnected(now)
        }
        val play = now && mode == Mode.CONTROLLER && !stepShown
        if (play != playing) {
            playing = play
            padSession.onConnected(play)
            showSystemBars(!play)
        }
        val type = now && mode == Mode.KEYBOARD
        screen.show(if (play) ScreenLayout.Content.CONTROLLER else if (type) ScreenLayout.Content.TRACKPAD else ScreenLayout.Content.PANEL)
        if (type != typing) {
            typing = type
            keyboardWanted = type
            if (type) showKeyboard() else hideKeyboard()
        }
        // From the start and while the link is down too, so that coming back to a game does not turn the screen.
        val wanted = host ?: state.remembered
        val sideways = mode == Mode.CONTROLLER && wanted != null && prefs.knowsPad(wanted.address) &&
            state.phase in setOf(Phase.STARTING, Phase.CONNECTING, Phase.UNREACHABLE, Phase.CONNECTED)
        val turn = if (sideways) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (requestedOrientation != turn) requestedOrientation = turn

        for ((m, b) in modeButtons) {
            b.isSelected = m == mode
            b.background = keyBackground(b, if (m == mode) R.color.accent else R.color.key)
            b.setColorFilter(getColor(if (m == mode) R.color.on_accent else R.color.text))
        }
        chip.visibility = if (mode == Mode.KEYBOARD) View.VISIBLE else View.GONE
        dot.setColor(getColor(if (now) R.color.accent else R.color.dot_off))
        dotView.contentDescription = getString(if (now) R.string.connected else R.string.not_connected)
        title.text = (state.target ?: state.remembered)?.name.orEmpty()
        if (stepShown) panel.showControllerStep(host!!.name) { rememberPad(host.address) } else if (!now) panel.show(state, phoneName(), visibleUntil)

        if (state.started && state.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

    // --- controller ---

    override fun padChanged(state: PadState) {
        if (::controller.isInitialized) controller.show(state)
    }

    override fun pressed() {
        if (prefs.padVibration) controller.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // --- phone keyboard ---

    private fun showKeyboard() {
        keyboardWanted = true
        capture.post {
            if (!typing || !keyboardWanted) return@post
            capture.requestFocus()
            imm.showSoftInput(capture, 0)
        }
    }

    private fun hideKeyboard() {
        keyboardWanted = false
        imm.hideSoftInputFromWindow(capture.windowToken, 0)
    }

    private fun toggleKeyboard() = if (keyboardVisible) hideKeyboard() else showKeyboard()

    private fun onKeyboardVisible(visible: Boolean) {
        if (keyboardVisible && !visible && hasWindowFocus()) keyboardWanted = false // hidden with Back
        if (keyboardVisible != visible) {
            keyboardVisible = visible
            keyRow.setKeyboardVisible(visible)
            spareButton.describe(visible)
        }
    }

    // --- InputUi ---

    override fun resetBuffer() = capture.clearBuffer()

    override fun modifiersChanged() {
        if (::keyRow.isInitialized) keyRow.update()
    }

    override fun cantType(codePoints: List<Int>) {
        cantType += codePoints
        val shown = cantType.toList().takeLast(8).joinToString(" ") { String(Character.toChars(it)) }
        showNotice(getString(R.string.cant_type, shown), NOTICE_MS)
    }

    private fun showNotice(text: String, ms: Long) {
        notice.text = text
        notice.visibility = View.VISIBLE
        handler.removeCallbacks(hideNotice)
        handler.postDelayed(hideNotice, ms)
    }

    private val hideNotice = Runnable {
        cantType.clear()
        notice.visibility = View.GONE
        notice.text = ""
    }

    // --- menus ---

    private fun showLayout() {
        val (short, long) = LAYOUT_NAMES.getValue(session.layout)
        chip.setText(short)
        chip.contentDescription = getString(R.string.layout_description, getString(long))
    }

    private fun chooseLayout(anchor: View) = PopupMenu(this, anchor).run {
        menu.add(R.string.layout_title).isEnabled = false
        LayoutId.values().forEach { id ->
            menu.add(1, id.ordinal, 0, LAYOUT_NAMES.getValue(id).second).setChecked(id == session.layout).setOnMenuItemClickListener {
                session.layout = id
                prefs.layout = id
                showLayout()
                true
            }
        }
        menu.setGroupCheckable(1, true, true)
        menu.add(R.string.layout_test).setEnabled(connected).setOnMenuItemClickListener {
            session.type(TEST_LINE)
            showNotice(getString(R.string.layout_test_help, TEST_LINE), HELP_MS)
            true
        }
        show()
    }

    private fun openMenu(anchor: View) = PopupMenu(this, anchor).run {
        val speeds = menu.addSubMenu(R.string.menu_speed)
        SPEEDS.forEachIndexed { i, speed ->
            speeds.add(1, i, 0, SPEED_NAMES[i]).setChecked(speed == session.sensitivity).setOnMenuItemClickListener {
                session.sensitivity = speed
                prefs.sensitivity = speed
                true
            }
        }
        speeds.setGroupCheckable(1, true, true)
        menu.add(R.string.menu_natural).setCheckable(true).setChecked(session.naturalScroll).setOnMenuItemClickListener {
            session.naturalScroll = !session.naturalScroll
            prefs.naturalScroll = session.naturalScroll
            true
        }
        menu.add(R.string.menu_exact).setCheckable(true).setChecked(capture.exactTyping).setOnMenuItemClickListener {
            capture.setTypingMode(!capture.exactTyping)
            prefs.exactTyping = capture.exactTyping
            if (capture.exactTyping) Toast.makeText(this@MainActivity, R.string.menu_exact_help, Toast.LENGTH_LONG).show()
            true
        }
        menu.add(R.string.menu_change).setEnabled(state.remembered != null || state.target != null).setOnMenuItemClickListener {
            dispatch(ConnEvent.ChangeLaptopTapped)
            true
        }
        show()
    }

    private fun openPadMenu(anchor: View) = PopupMenu(this, anchor).run {
        padSession.releaseAll()
        menu.add(R.string.pad_vibration).setCheckable(true).setChecked(prefs.padVibration).setOnMenuItemClickListener {
            prefs.padVibration = !prefs.padVibration
            true
        }
        menu.add(R.string.pad_help).setOnMenuItemClickListener {
            showPadHelp()
            true
        }
        menu.add(R.string.menu_change).setEnabled(state.remembered != null || state.target != null).setOnMenuItemClickListener {
            dispatch(ConnEvent.ChangeLaptopTapped)
            true
        }
        show()
    }

    private fun showPadHelp() {
        padSession.releaseAll()
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pad_help)
            .setMessage(listOf(R.string.pad_help_1, R.string.pad_help_2, R.string.pad_help_3, R.string.pad_help_4).joinToString("\n\n") { getString(it) })
            .setPositiveButton(android.R.string.ok, null)
        if (state.remembered != null || state.target != null) {
            dialog.setNegativeButton(R.string.pair_again) { _, _ -> dispatch(ConnEvent.PairAgainTapped) }
        }
        dialog.show()
    }

    private companion object {
        const val REQUEST_PERMISSION = 1
        const val REQUEST_DISCOVERABLE = 2
        const val VISIBLE_S = 300
        const val NOTICE_MS = 2000L
        const val HELP_MS = 10_000L
        const val EXIT_MS = 2000L
        const val TEST_LINE = "ñ Ñ á ü ¿? ¡! @ # / ( ) [ ] { }"
        val PERMISSIONS = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyArray()
        }
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.5f, 2f)
        val SPEED_NAMES = listOf(R.string.speed_very_slow, R.string.speed_slow, R.string.speed_normal, R.string.speed_fast, R.string.speed_very_fast)
        val LAYOUT_NAMES = mapOf(
            LayoutId.US to (R.string.layout_us to R.string.layout_us_long),
            LayoutId.ES_LATAM to (R.string.layout_latam to R.string.layout_latam_long),
            LayoutId.ES_ES to (R.string.layout_es to R.string.layout_es_long),
        )
    }
}
