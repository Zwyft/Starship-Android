package com.zwyft.starship

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.hypot

/**
 * The touch overlay: draws the on-screen controls and turns multi-touch into the native touch
 * state. In menu mode it hides the game controls and sends pointer events to the settings menu.
 */
class TouchControlsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private companion object {
        const val P_POINTER = -1
        const val P_MENU_POINTER = -2
        const val DEADZONE = 0.12f
    }

    private class PointerState(
        val kind: Int,
        val control: TouchLayout.Circle? = null,
        var baseX: Float = 0f,
        var baseY: Float = 0f,
        var x: Float = 0f,
        var y: Float = 0f,
    )

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private var prefs: GamePrefs? = null
    private var layout: TouchLayout.Layout? = null
    private var menuMode = false
    private var overlayHidden = false
    private var opacity = 0.7f
    private var scale = 1f
    private var leftHanded = false
    private var haptics = true
    private var leftInset = 0f
    private var topInset = 0f
    private var rightInset = 0f
    private var bottomInset = 0f

    private val pointers = HashMap<Int, PointerState>()
    private var pointerId: Int? = null
    private var menuPointerId: Int? = null
    private var lastPointerX = 0f
    private var lastPointerY = 0f
    private var stickX = 0f
    private var stickY = 0f

    init {
        isFocusable = true
        isClickable = true
    }

    fun configure(prefs: GamePrefs) {
        this.prefs = prefs
        opacity = prefs.touchOpacity / 100f
        scale = prefs.touchScale / 100f
        leftHanded = prefs.leftHanded
        haptics = prefs.haptics
        rebuildLayout()
        invalidate()
    }

    fun onMenuChanged(open: Boolean) {
        if (menuMode != open) {
            menuMode = open
            releaseAllInternal()
            invalidate()
        }
    }

    fun releaseAll() {
        releaseAllInternal()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
        val bars = insets.getInsets(WindowInsets.Type.systemBars())
        leftInset = maxOf(cutout.left, bars.left).toFloat()
        topInset = maxOf(cutout.top, bars.top).toFloat()
        rightInset = maxOf(cutout.right, bars.right).toFloat()
        bottomInset = maxOf(cutout.bottom, bars.bottom).toFloat()
        rebuildLayout()
        return insets
    }

    private fun rebuildLayout() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        layout = TouchLayout.build(w, h, density, scale, leftHanded, leftInset, topInset, rightInset, bottomInset)
    }

    private fun alpha(a: Float): Int = (a * opacity * 255f).toInt().coerceIn(0, 255)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val l = layout ?: return
        if (menuMode) {
            drawButton(canvas, l.menuBack, false)
            textPaint.color = Color.argb(alpha(0.9f), 255, 255, 255)
            textPaint.textSize = 14f * density
            canvas.drawText("Touch the menu. Back closes it.", width / 2f, height - 20f * density, textPaint)
            return
        }
        if (overlayHidden) {
            drawButton(canvas, l.hide, false)
            return
        }

        val stick = l.stick
        val activeStick = pointers.values.firstOrNull { it.kind == TouchLayout.KIND_STICK }
        val baseX = activeStick?.baseX ?: stick.cx
        val baseY = activeStick?.baseY ?: stick.cy
        fillPaint.color = Color.argb(alpha(0.16f), 255, 255, 255)
        canvas.drawCircle(stick.cx, stick.cy, stick.radius, fillPaint)
        strokePaint.color = Color.argb(alpha(0.55f), 255, 255, 255)
        canvas.drawCircle(stick.cx, stick.cy, stick.radius, strokePaint)
        fillPaint.color = Color.argb(alpha(0.40f), 91, 192, 235)
        canvas.drawCircle(baseX + stickX * stick.radius, baseY - stickY * stick.radius, stick.radius * 0.38f, fillPaint)

        for (control in l.controls) {
            val pressed = pointers.values.any { it.control === control }
            drawButton(canvas, control, pressed)
        }
        drawButton(canvas, l.hide, false)

        if (pointerId != null && pointers[pointerId]?.kind == P_POINTER) {
            strokePaint.color = Color.argb(alpha(0.85f), 255, 255, 255)
            canvas.drawCircle(lastPointerX, lastPointerY, 14f * density, strokePaint)
        }
    }

    private fun drawButton(canvas: Canvas, control: TouchLayout.Circle, pressed: Boolean) {
        fillPaint.color = if (pressed) {
            Color.argb(alpha(0.75f), 91, 192, 235)
        } else {
            Color.argb(alpha(0.22f), 255, 255, 255)
        }
        canvas.drawCircle(control.cx, control.cy, control.radius, fillPaint)
        strokePaint.color = Color.argb(alpha(if (pressed) 0.95f else 0.65f), 255, 255, 255)
        canvas.drawCircle(control.cx, control.cy, control.radius, strokePaint)
        textPaint.color = Color.argb(alpha(0.95f), 255, 255, 255)
        textPaint.textSize = control.radius * if (control.label.length > 2) 0.52f else 0.78f
        val baseline = control.cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(control.label, control.cx, baseline, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val l = layout ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                if (menuMode) {
                    if (l.menuBack.contains(x, y, 8f * density)) {
                        haptic()
                        NativeBridge.nativeBack()
                    } else {
                        menuPointerId = id
                        pointers[id] = PointerState(P_MENU_POINTER)
                        NativeBridge.nativeMenuPointer(1, x, y)
                    }
                } else {
                    handleDown(l, id, x, y)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (menuMode) {
                    val id = menuPointerId
                    if (id != null) {
                        val index = event.findPointerIndex(id)
                        if (index >= 0) {
                            NativeBridge.nativeMenuPointer(0, event.getX(index), event.getY(index))
                        }
                    }
                } else {
                    handleMove(l, event)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                if (menuMode) {
                    if (id == menuPointerId) {
                        NativeBridge.nativeMenuPointer(2, x, y)
                        menuPointerId = null
                        pointers.remove(id)
                    }
                } else {
                    handleUp(id)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (menuMode) {
                    NativeBridge.nativeMenuPointer(3, 0f, 0f)
                    menuPointerId = null
                    pointers.clear()
                } else {
                    releaseAllInternal()
                }
            }
        }
        invalidate()
        return true
    }

    private fun handleDown(l: TouchLayout.Layout, id: Int, x: Float, y: Float) {
        if (overlayHidden) {
            if (l.hide.contains(x, y, 8f * density)) {
                overlayHidden = false
                haptic()
                invalidate()
            } else {
                setPointer(id, x, y)
            }
            return
        }
        if (l.hide.contains(x, y, 8f * density)) {
            overlayHidden = true
            haptic()
            releaseAllInternal()
            return
        }
        for (control in l.controls) {
            if (!control.contains(x, y)) continue
            when (control.kind) {
                TouchLayout.KIND_MENU -> {
                    haptic()
                    NativeBridge.nativeToggleMenu()
                }

                TouchLayout.KIND_SPIN -> {
                    haptic()
                    NativeBridge.nativeSpin()
                    pointers[id] = PointerState(control.kind, control)
                }

                else -> {
                    haptic()
                    pointers[id] = PointerState(control.kind, control)
                    sendTouch()
                }
            }
            return
        }
        val stick = l.stick
        if (stick.contains(x, y, 12f * density)) {
            val dx = x - stick.cx
            val dy = y - stick.cy
            val maxBase = stick.radius * 0.5f
            val length = hypot(dx, dy)
            val baseX = if (length > maxBase) stick.cx + dx / length * maxBase else x
            val baseY = if (length > maxBase) stick.cy + dy / length * maxBase else y
            pointers[id] = PointerState(TouchLayout.KIND_STICK, baseX = baseX, baseY = baseY)
            stickX = 0f
            stickY = 0f
            sendTouch()
            return
        }
        setPointer(id, x, y)
    }

    private fun setPointer(id: Int, x: Float, y: Float) {
        pointerId = id
        pointers[id] = PointerState(P_POINTER, x = x, y = y)
        lastPointerX = x
        lastPointerY = y
        sendTouch()
    }

    private fun handleMove(l: TouchLayout.Layout, event: MotionEvent) {
        for ((id, pointer) in pointers.toList()) {
            val index = event.findPointerIndex(id)
            if (index < 0) continue
            val x = event.getX(index)
            val y = event.getY(index)
            when (pointer.kind) {
                P_POINTER -> {
                    pointer.x = x
                    pointer.y = y
                    if (id == pointerId) {
                        lastPointerX = x
                        lastPointerY = y
                    }
                }

                TouchLayout.KIND_STICK -> {
                    val dx = x - pointer.baseX
                    val dy = y - pointer.baseY
                    val length = hypot(dx, dy)
                    val magnitude = (length / l.stick.radius).coerceIn(0f, 1f)
                    if (magnitude < DEADZONE || length <= 0f) {
                        stickX = 0f
                        stickY = 0f
                    } else {
                        val scaled = (magnitude - DEADZONE) / (1f - DEADZONE)
                        stickX = dx / length * scaled
                        stickY = -dy / length * scaled
                    }
                }

                else -> {
                    val control = pointer.control
                    if (control != null && !control.contains(x, y, 14f * density)) {
                        pointers.remove(id)
                    }
                }
            }
        }
        sendTouch()
    }

    private fun handleUp(id: Int) {
        val pointer = pointers.remove(id) ?: return
        when (pointer.kind) {
            P_POINTER -> {
                if (pointerId == id) {
                    val next = pointers.entries.firstOrNull { it.value.kind == P_POINTER }
                    if (next != null) {
                        pointerId = next.key
                        lastPointerX = next.value.x
                        lastPointerY = next.value.y
                    } else {
                        pointerId = null
                    }
                }
            }

            TouchLayout.KIND_STICK -> {
                stickX = 0f
                stickY = 0f
            }
        }
        sendTouch()
    }

    private fun releaseAllInternal() {
        pointers.clear()
        pointerId = null
        menuPointerId = null
        stickX = 0f
        stickY = 0f
        NativeBridge.nativeReleaseTouch()
    }

    private fun sendTouch() {
        var bits = 0
        for (pointer in pointers.values) {
            val control = pointer.control
            if (control != null && control.bit != 0) bits = bits or control.bit
        }
        val active = pointerId != null && pointers[pointerId]?.kind == P_POINTER
        NativeBridge.nativeSetTouch(bits, stickX, stickY, active, lastPointerX, lastPointerY)
    }

    private fun haptic() {
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
}
