package com.btkeytrackpad

import android.content.Context
import com.btkeytrackpad.core.HidDescriptor
import com.btkeytrackpad.core.Host
import com.btkeytrackpad.core.LayoutId
import java.util.Locale

enum class Mode { KEYBOARD, CONTROLLER }

/** Settings and the remembered laptop. Typed text is never stored. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var remembered: Host?
        get() = p.getString("host_address", null)?.let { Host(it, p.getString("host_name", null) ?: it) }
        set(value) = p.edit().putString("host_address", value?.address).putString("host_name", value?.name).apply()

    var layout: LayoutId
        get() = LayoutId.values().firstOrNull { it.name == p.getString("layout", null) }
            ?: Locale.getDefault().let { LayoutId.forLocale(it.language, it.country) }
        set(value) = p.edit().putString("layout", value.name).apply()

    var sensitivity: Float
        get() = p.getFloat("sensitivity", 1f)
        set(value) = p.edit().putFloat("sensitivity", value).apply()

    var naturalScroll: Boolean
        get() = p.getBoolean("natural_scroll", true)
        set(value) = p.edit().putBoolean("natural_scroll", value).apply()

    var exactTyping: Boolean
        get() = p.getBoolean("exact_typing", false)
        set(value) = p.edit().putBoolean("exact_typing", value).apply()

    /** The person has refused the permission at least once. */
    var permissionDenied: Boolean
        get() = p.getBoolean("permission_denied", false)
        set(value) = p.edit().putBoolean("permission_denied", value).apply()

    var mode: Mode
        get() = if (p.getString("mode", null) == Mode.CONTROLLER.name) Mode.CONTROLLER else Mode.KEYBOARD
        set(value) = p.edit().putString("mode", value.name).apply()

    var padVibration: Boolean
        get() = p.getBoolean("pad_vibration", true)
        set(value) = p.edit().putBoolean("pad_vibration", value).apply()

    /** Laptop address to version of the descriptor it paired with. One that is missing only knows keyboard and mouse. */
    var padLaptops: Map<String, Int>
        get() = p.getStringSet("pad_laptops", null).orEmpty().associate { it.substringBefore('=') to (it.substringAfter('=').toIntOrNull() ?: 0) }
        set(value) = p.edit().putStringSet("pad_laptops", value.map { "${it.key}=${it.value}" }.toSet()).apply()

    fun knowsPad(address: String) = (padLaptops[address] ?: 0) >= HidDescriptor.VERSION

    var hintSeen: Boolean
        get() = p.getBoolean("hint_seen", false)
        set(value) = p.edit().putBoolean("hint_seen", value).apply()
}
