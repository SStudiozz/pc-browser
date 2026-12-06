package com.duckduckgo.app.browser

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Branded, deliberately small desktop start surface. Search remains in the compact toolbar. */
class PcBrowserHomeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    var onSettings: (() -> Unit)? = null
    var onInspector: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(32, 24, 32, 24)
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(9, 16, 30), Color.rgb(20, 35, 58)),
        )

        val title = TextView(context).apply {
            text = "P.C. Browser"
            textSize = 32f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val subtitle = TextView(context).apply {
            text = "Linux desktop identity  •  landscape mode  •  private browsing"
            textSize = 14f
            setTextColor(Color.rgb(186, 205, 230))
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 20)
        }
        addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val hint = TextView(context).apply {
            text = "Use the search field above to search or open a URL. Your active page will use the full browser surface."
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 20)
        }
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(context).apply {
            gravity = Gravity.CENTER
        }
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        actions.addView(Button(context).apply {
            text = "Performance"
            setOnClickListener { onInspector?.invoke() }
        })
        actions.addView(Button(context).apply {
            text = "Settings"
            setOnClickListener { onSettings?.invoke() }
        })
    }
}
