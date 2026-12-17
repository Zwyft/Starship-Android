package com.zwyft.starship

import android.content.Context

/** The shell's preferences. They are applied to the engine's settings at each game start. */
class GamePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("starship", Context.MODE_PRIVATE)

    var scalePercent: Int
        get() = prefs.getInt("scale_percent", 75).coerceIn(50, 100)
        set(value) = prefs.edit().putInt("scale_percent", value.coerceIn(50, 100)).apply()

    /** 0 means uncapped; 30 and 60 are the offered caps. */
    var frameCap: Int
        get() = prefs.getInt("frame_cap", 60).let { if (it == 0 || it == 30 || it == 60) it else 60 }
        set(value) = prefs.edit().putInt("frame_cap", if (value == 0 || value == 30 || value == 60) value else 60).apply()

    var volume: Float
        get() = prefs.getFloat("volume", 1.0f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat("volume", value.coerceIn(0f, 1f)).apply()

    var touchOpacity: Int
        get() = prefs.getInt("touch_opacity", 70).coerceIn(20, 100)
        set(value) = prefs.edit().putInt("touch_opacity", value.coerceIn(20, 100)).apply()

    var touchScale: Int
        get() = prefs.getInt("touch_scale", 100).coerceIn(70, 130)
        set(value) = prefs.edit().putInt("touch_scale", value.coerceIn(70, 130)).apply()

    var leftHanded: Boolean
        get() = prefs.getBoolean("left_handed", false)
        set(value) = prefs.edit().putBoolean("left_handed", value).apply()

    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) = prefs.edit().putBoolean("haptics", value).apply()

    var language: String
        get() = prefs.getString("language", "en") ?: "en"
        set(value) = prefs.edit().putString("language", value).apply()
}
