package com.zwyft.starship

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Process
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import java.io.File

/** Fullscreen game activity: a SurfaceView for Vulkan, the touch overlay and the native lifecycle. */
class GameActivity : Activity(), NativeBridge.Listener, SurfaceHolder.Callback {
    private lateinit var surfaceView: SurfaceView
    private lateinit var touchView: TouchControlsView
    private lateinit var loadingPanel: View
    private var nativeStarted = false
    private var hadError = false
    private var audioFocusRequest: AudioFocusRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        setContentView(R.layout.activity_game)
        surfaceView = findViewById(R.id.game_surface)
        touchView = findViewById(R.id.touch_controls)
        loadingPanel = findViewById(R.id.loading_panel)

        val prefs = GamePrefs(this)
        touchView.configure(prefs)
        try {
            NativeBridge.listener = this
            val external = getExternalFilesDir(null) ?: filesDir
            val discDir = File(external, "game")
            val nandDir = File(filesDir, "nand")
            val settingsPath = File(filesDir, "settings.toml")
            NativeBridge.nativeStart(
                discDir.absolutePath,
                nandDir.absolutePath,
                filesDir.absolutePath,
                cacheDir.absolutePath,
                settingsPath.absolutePath,
                prefs.language,
                prefs.scalePercent,
                prefs.frameCap,
                prefs.volume,
            )
            nativeStarted = true
        } catch (t: Throwable) {
            hadError = true
            showError("The native game library could not be loaded: ${t.message ?: t.javaClass.simpleName}")
        }

        surfaceView.holder.setFormat(PixelFormat.RGBA_8888)
        surfaceView.holder.addCallback(this)
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        requestAudioFocus()
        if (nativeStarted) NativeBridge.nativeResume()
    }

    override fun onPause() {
        if (nativeStarted) {
            touchView.releaseAll()
            NativeBridge.nativeReleaseTouch()
            NativeBridge.nativePause()
        }
        abandonAudioFocus()
        super.onPause()
    }

    override fun onDestroy() {
        NativeBridge.listener = null
        if (isFinishing && nativeStarted && !hadError) {
            try {
                NativeBridge.nativeShutdown()
            } catch (_: Throwable) {
            }
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (nativeStarted) {
            NativeBridge.nativeBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!nativeStarted) return
        val frame = holder.surfaceFrame
        val width = if (frame.width() > 0) frame.width() else surfaceView.width
        val height = if (frame.height() > 0) frame.height() else surfaceView.height
        NativeBridge.nativeSurfaceCreated(holder.surface, width, height, refreshRate())
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (nativeStarted) NativeBridge.nativeSurfaceChanged(width, height, refreshRate())
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        touchView.releaseAll()
        if (nativeStarted) NativeBridge.nativeSurfaceDestroyed()
    }

    override fun onNativeReady() {
        loadingPanel.visibility = View.GONE
    }

    override fun onNativeError(message: String) {
        hadError = true
        showError(message)
    }

    override fun onNativeExit(code: Int) {
        if (hadError) return
        if (code == 64) {
            scheduleRestart()
        } else {
            finish()
        }
    }

    override fun onNativeMenuChanged(open: Boolean) {
        touchView.onMenuChanged(open)
    }

    private fun refreshRate(): Float {
        val display = display ?: return 60f
        val rate = display.mode?.refreshRate ?: display.refreshRate
        return if (rate > 0f) rate else 60f
    }

    private fun hideSystemBars() {
        window.insetsController?.let { controller ->
            controller.hide(WindowInsets.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestAudioFocus() {
        val manager = getSystemService(AudioManager::class.java) ?: return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }
            .build()
        audioFocusRequest = request
        manager.requestAudioFocus(request)
    }

    private fun abandonAudioFocus() {
        val manager = getSystemService(AudioManager::class.java)
        val request = audioFocusRequest
        if (manager != null && request != null) manager.abandonAudioFocusRequest(request)
        audioFocusRequest = null
    }

    private fun scheduleRestart() {
        val intent = Intent(this, GameActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val pending = PendingIntent.getActivity(
            this,
            42,
            intent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = getSystemService(AlarmManager::class.java)
        alarm?.set(AlarmManager.RTC, System.currentTimeMillis() + 500L, pending)
        finishAndRemoveTask()
    }

    private fun showError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Starship could not start")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("OK") { _, _ ->
                finishAndRemoveTask()
                Process.killProcess(Process.myPid())
            }
            .show()
    }
}
