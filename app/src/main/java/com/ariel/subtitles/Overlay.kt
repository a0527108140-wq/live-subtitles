package com.ariel.subtitles

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** Floating, draggable subtitle bar drawn above all other apps. */
class Overlay(private val ctx: Context, private val onClose: () -> Unit) {

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val density = ctx.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var textView: TextView? = null

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = dp(90)
    }

    private fun dp(v: Int) = (v * density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (root != null) return
        val bg = GradientDrawable().apply {
            setColor(Color.argb(190, 0, 0, 0))
            cornerRadius = dp(14).toFloat()
        }
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(12), dp(8), dp(8), dp(8))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val tv = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_RTL
            maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.82).toInt()
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        val close = TextView(ctx).apply {
            text = "✕"
            setTextColor(Color.argb(200, 255, 255, 255))
            textSize = 16f
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { onClose() }
        }
        layout.addView(tv)
        layout.addView(close)

        // Drag the bar anywhere on the screen.
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        layout.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - downX).toInt()
                    params.y = startY - (e.rawY - downY).toInt()
                    wm.updateViewLayout(layout, params)
                    true
                }
                else -> false
            }
        }

        wm.addView(layout, params)
        root = layout
        textView = tv
    }

    fun setText(text: String) {
        val tv = textView ?: return
        if (text.isBlank()) {
            tv.text = "🎧"
            root?.alpha = 0.5f
        } else {
            tv.text = text
            root?.alpha = 1f
        }
    }

    fun hide() {
        root?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        root = null
        textView = null
    }
}
