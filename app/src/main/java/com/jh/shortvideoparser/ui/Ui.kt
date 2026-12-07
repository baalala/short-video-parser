package com.jh.shortvideoparser.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** 搭界面用的小零件，配色照「鲸解析」那套暗色。 */
object Ui {

    const val BG = 0xFF0B0D11.toInt()
    const val CARD = 0xFF171C25.toInt()
    const val SUB = 0xFF1F2632.toInt()
    const val TEXT = 0xFFE8ECF4.toInt()
    const val DIM = 0xFF8A94A6.toInt()
    const val FAINT = 0xFF636C7D.toInt()
    const val ACCENT = 0xFF4C8DFF.toInt()
    const val DOUYIN = 0xFFFE2C55.toInt()
    const val KUAISHOU = 0xFFFF8C1A.toInt()
    const val BILI = 0xFF00AEEC.toInt()
    const val GREEN = 0xFF3FCF8E.toInt()
    const val LINE = 0x14FFFFFF

    fun dp(c: Context, v: Float): Int =
        (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun dp(c: Context, v: Int): Int = dp(c, v.toFloat())

    fun card(c: Context, color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radius).toFloat()
        }

    fun pill(c: Context, color: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, 999).toFloat()
        }

    fun text(c: Context, s: CharSequence, sp: Float, color: Int): TextView =
        TextView(c).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
        }

    fun bold(c: Context, s: CharSequence, sp: Float, color: Int): TextView =
        text(c, s, sp, color).apply {
            typeface = Typeface.create(typeface, Typeface.BOLD)
        }

    /** 实心主按钮 */
    fun primary(c: Context, label: CharSequence, onClick: (View) -> Unit): TextView =
        text(c, label, 14f, 0xFFFFFFFF.toInt()).apply {
            typeface = Typeface.create(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(c, 16), dp(c, 11), dp(c, 16), dp(c, 11))
            background = card(c, ACCENT, 10f)
            setOnClickListener { onClick(it) }
        }

    /** 次要按钮 */
    fun ghost(c: Context, label: CharSequence, onClick: (View) -> Unit): TextView =
        text(c, label, 13f, TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10))
            background = card(c, SUB, 10f)
            setOnClickListener { onClick(it) }
        }

    /** 小标签 */
    fun tag(c: Context, label: CharSequence, color: Int): TextView =
        text(c, label, 11f, color).apply {
            typeface = Typeface.create(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3))
            background = pill(c, (color and 0x00FFFFFF) or 0x2A000000)
        }

    fun divider(c: Context): View =
        View(c).apply {
            setBackgroundColor(LINE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(c, 0.6f))
            )
        }

    fun lp(w: Int, h: Int): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h)

    fun lpw(weight: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            this.weight = weight
        }

    fun gap(c: Context, w: Float): View =
        View(c).apply { layoutParams = lp(dp(c, w), 1) }

    fun toast(c: Context, msg: String) {
        android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
}
