package com.duckduckgo.app.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight on-screen rendering of pc_controller_default.json.
 * The overlay is deliberately local to the browser surface; it is not an Android system overlay.
 */
class PcControllerOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private data class Control(
        val name: String,
        val keyCode: Int,
        val opacity: Float,
        val profileWidth: Float,
        val profileHeight: Float,
        val rect: RectF = RectF(),
    )

    private val controls = loadProfile()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88101827.toInt() }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99d7e3f4.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private var activeControl: Control? = null
    var onControlPressed: ((Int) -> Unit)? = null

    init {
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "P.C. Browser controller"
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        textPaint.textSize = (10f * density).coerceAtLeast(10f)
        controls.forEach { control ->
            position(control)
            fillPaint.color = Color.argb((control.opacity.coerceIn(0.16f, 0.62f) * 255).toInt(), 16, 24, 39)
            canvas.drawRoundRect(control.rect, 7f * density, 7f * density, fillPaint)
            strokePaint.color = if (control == activeControl) 0xfff4b860.toInt() else 0x99d7e3f4.toInt()
            canvas.drawRoundRect(control.rect, 7f * density, 7f * density, strokePaint)
            canvas.drawText(control.name, control.rect.centerX(), control.rect.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeControl = controls.lastOrNull { position(it); it.rect.contains(event.x, event.y) }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val control = activeControl
                activeControl = null
                invalidate()
                if (control != null && position(control).contains(event.x, event.y)) {
                    if (control.keyCode > 0) onControlPressed?.invoke(control.keyCode)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activeControl = null
                invalidate()
                return true
            }
        }
        return true
    }

    private fun position(control: Control): RectF {
        val w = width.toFloat()
        val h = height.toFloat()
        val designWidth = 1920f
        val designHeight = 1070f
        val profileW = (control.profileWidth / designWidth * w)
            .coerceIn(72f * resources.displayMetrics.density, w * .16f)
        val profileH = (control.profileHeight / designHeight * h)
            .coerceIn(58f * resources.displayMetrics.density, h * .18f)
        fun set(x: Float, y: Float, cw: Float, ch: Float) {
            control.rect.set(x * w, y * h, (x * w + cw).coerceAtMost(w), (y * h + ch).coerceAtMost(h))
        }
        when (control.name) {
            "Input" -> set(.07f, .035f, profileW, profileH)
            "T", "F5", "TAB", "ESC", "Ctrl", "Alt" -> {
                val order = listOf("ESC", "T", "F5", "TAB", "Ctrl", "Alt").indexOf(control.name)
                set(.07f + (order % 3) * .075f, .12f + (order / 3) * .075f, profileW, profileH)
            }
            "PRI" -> set(.76f, .025f, profileW, profileH)
            "SEC" -> set(.69f, .025f, profileW, profileH)
            "F3", "Mouse" -> set(.69f + if (control.name == "Mouse") .09f else 0f, .15f, profileW, profileH)
            "▲" -> set(.12f, .73f, profileW, profileH)
            "▼" -> set(.12f, .89f, profileW, profileH)
            "◀" -> set(.04f, .81f, profileW, profileH)
            "▶" -> set(.20f, .81f, profileW, profileH)
            "◤", "◥", "◣", "◢" -> {
                val positions = mapOf(
                    "◤" to (.04f to .72f),
                    "◥" to (.20f to .72f),
                    "◣" to (.04f to .90f),
                    "◢" to (.20f to .90f),
                )
                val p = positions[control.name] ?: (.04f to .72f)
                set(p.first, p.second, profileW, profileH)
            }
            "■" -> set(.78f, .72f, profileW, profileH)
            "1", "E", "M" -> {
                val order = listOf("1", "E", "M").indexOf(control.name)
                set(.92f, .70f - order * .10f, profileW, profileH)
            }
            else -> {
                val order = controls.indexOf(control).coerceAtLeast(0)
                set(.35f + (order % 4) * .08f, .08f + (order / 4) * .07f, profileW, profileH)
            }
        }
        return control.rect
    }

    private fun loadProfile(): MutableList<Control> {
        val result = mutableListOf<Control>()
        runCatching {
            val json = context.assets.open("pc_controller_default.json").bufferedReader().use { it.readText() }
            val list = JSONObject(json).optJSONArray("mControlDataList") ?: JSONArray()
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                if (!item.optBoolean("displayInGame", true)) continue
                // Keep the overlay readable and gamepad-like. The remaining controls are still
                // taken from the supplied profile, including their key codes and dimensions.
                if (item.optString("name") !in setOf("Input", "PRI", "SEC", "Mouse", "F3", "T", "F5", "TAB", "▲", "▼", "▶", "■", "ESC", "◀")) continue
                result += Control(
                    name = item.optString("name", "CTRL"),
                    keyCode = item.optJSONArray("keycodes")?.optInt(0, 0) ?: 0,
                    opacity = item.optDouble("opacity", .3).toFloat(),
                    profileWidth = item.optDouble("width", 72.0).toFloat(),
                    profileHeight = item.optDouble("height", 40.0).toFloat(),
                )
            }
        }
        return result
    }
}
