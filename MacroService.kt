package com.example.minitask

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

data class Step(
    val delay: Long,
    val duration: Long,
    val x1: Float, val y1: Float,
    val x2: Float, val y2: Float
)

class MacroService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var panel: View? = null
    private var recView: View? = null
    private var recParams: WindowManager.LayoutParams? = null

    private val steps = mutableListOf<Step>()
    private var lastEnd = 0L
    private var downX = 0f
    private var downY = 0f
    private var downT = 0L

    private var playing = false
    private var loop = false
    private var loopBtn: TextView? = null

    override fun onServiceConnected() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        showPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        playing = false
        panel?.let { runCatching { wm.removeView(it) } }
        recView?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }

    // ---------- Painel flutuante ----------

    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 22f
        setTextColor(Color.WHITE)
        setPadding(28, 16, 28, 16)
        setOnClickListener { onClick() }
    }

    private fun showPanel() {
        panel?.let { runCatching { wm.removeView(it) } }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xCC222222.toInt())
        }

        val handle = TextView(this).apply {
            text = "≡"
            textSize = 22f
            setTextColor(Color.LTGRAY)
            setPadding(28, 16, 28, 16)
        }

        layout.addView(handle)
        layout.addView(button("●") { startRecording() })
        layout.addView(button("■") { stopAll() })
        layout.addView(button("▶") { startPlaying() })
        loopBtn = button("↻") {
            loop = !loop
            loopBtn?.setTextColor(if (loop) Color.GREEN else Color.WHITE)
        }
        layout.addView(loopBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 200
        }

        // Arrastar o painel pelo "≡"
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = e.rawX; touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    wm.updateViewLayout(layout, params)
                }
            }
            true
        }

        wm.addView(layout, params)
        panel = layout
    }

    // ---------- Gravação ----------

    private fun startRecording() {
        stopAll()
        steps.clear()
        lastEnd = 0L

        val view = View(this).apply {
            setBackgroundColor(0x22FF0000)
            setOnTouchListener { _, e -> onRecordTouch(e); true }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(view, params)
        recView = view
        recParams = params

        // Recria o painel para ele ficar por cima da camada de gravação
        showPanel()
        Toast.makeText(this, "Gravando… faça os toques e toque em ■", Toast.LENGTH_SHORT).show()
    }

    private fun onRecordTouch(e: MotionEvent) {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; downT = e.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val duration = maxOf(e.eventTime - downT, 50L)
                val delay = if (steps.isEmpty()) 0L else maxOf(downT - lastEnd, 0L)
                lastEnd = e.eventTime
                val step = Step(delay, duration, downX, downY, e.rawX, e.rawY)
                steps.add(step)
                passThrough(step)
            }
        }
    }

    // Deixa o toque gravado chegar ao app que está por baixo
    private fun passThrough(step: Step) {
        val v = recView ?: return
        val p = recParams ?: return
        p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(v, p)

        val restore = {
            if (recView === v) {
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                runCatching { wm.updateViewLayout(v, p) }
            }
        }
        val ok = dispatchGesture(buildGesture(step), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) = restore()
            override fun onCancelled(g: GestureDescription?) = restore()
        }, null)
        if (!ok) restore()
    }

    private fun stopAll() {
        playing = false
        recView?.let { runCatching { wm.removeView(it) } }
        recView = null
        recParams = null
    }

    // ---------- Reprodução ----------

    private fun startPlaying() {
        if (steps.isEmpty()) {
            Toast.makeText(this, "Nada gravado ainda", Toast.LENGTH_SHORT).show()
            return
        }
        stopAll()
        playing = true
        playStep(0)
    }

    private fun playStep(i: Int) {
        if (!playing) return
        if (i >= steps.size) {
            if (loop) handler.postDelayed({ playStep(0) }, 300) else playing = false
            return
        }
        val s = steps[i]
        handler.postDelayed({
            if (!playing) return@postDelayed
            val ok = dispatchGesture(buildGesture(s), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = playStep(i + 1)
                override fun onCancelled(g: GestureDescription?) = playStep(i + 1)
            }, null)
            if (!ok) playStep(i + 1)
        }, s.delay)
    }

    private fun buildGesture(s: Step): GestureDescription {
        val path = Path().apply {
            moveTo(s.x1, s.y1)
            if (s.x1 != s.x2 || s.y1 != s.y2) lineTo(s.x2, s.y2)
        }
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, s.duration))
            .build()
    }
}
