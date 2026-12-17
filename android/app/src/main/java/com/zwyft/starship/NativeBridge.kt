package com.zwyft.starship

import android.os.Handler
import android.os.Looper
import android.view.Surface

/**
 * The JNI bridge to the native game library (`libsb4_game.so`).
 *
 * The `native*` methods are called from the UI thread. The `onNative*` methods are called from
 * native threads and are posted to the main thread before they reach [listener].
 */
object NativeBridge {
    interface Listener {
        fun onNativeReady()
        fun onNativeError(message: String)
        fun onNativeExit(code: Int)
        fun onNativeMenuChanged(open: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var listener: Listener? = null

    init {
        System.loadLibrary("sb4_game")
    }

    external fun nativeStart(
        discDir: String,
        nandDir: String,
        dataDir: String,
        cacheDir: String,
        settingsPath: String,
        language: String,
        scalePercent: Int,
        frameCap: Int,
        volume: Float,
    )

    external fun nativeSurfaceCreated(surface: Surface, width: Int, height: Int, refreshHz: Float)
    external fun nativeSurfaceChanged(width: Int, height: Int, refreshHz: Float)
    external fun nativeSurfaceDestroyed()

    external fun nativeSetTouch(
        buttons: Int,
        stickX: Float,
        stickY: Float,
        pointerActive: Boolean,
        pointerX: Float,
        pointerY: Float,
    )

    external fun nativeSpin()
    external fun nativeReleaseTouch()
    external fun nativeMenuPointer(action: Int, x: Float, y: Float)
    external fun nativeToggleMenu()
    external fun nativeBack()
    external fun nativePause()
    external fun nativeResume()
    external fun nativeShutdown()

    @JvmStatic
    fun onNativeReady() {
        main.post { listener?.onNativeReady() }
    }

    @JvmStatic
    fun onNativeError(message: String) {
        main.post { listener?.onNativeError(message) }
    }

    @JvmStatic
    fun onNativeExit(code: Int) {
        main.post { listener?.onNativeExit(code) }
    }

    @JvmStatic
    fun onNativeMenuChanged(open: Boolean) {
        main.post { listener?.onNativeMenuChanged(open) }
    }
}
