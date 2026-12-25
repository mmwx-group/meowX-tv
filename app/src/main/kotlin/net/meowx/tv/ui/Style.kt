package net.meowx.tv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 影院暗色，取值同 Apple TV 版（miaomiaowuC Design/tv-redesign 方向 A） */
object Palette {
    val BG = Color.rgb(11, 10, 16)
    val T1 = Color.rgb(244, 238, 243)
    val T2 = Color.argb(153, 255, 255, 255)
    val T3 = Color.argb(107, 255, 255, 255)
    val PINK = Color.rgb(255, 179, 205)
    val LILAC = Color.rgb(199, 156, 255)
    val INK = Color.rgb(28, 23, 33)
    val INK2 = Color.argb(166, 28, 23, 33)
    val GLASS = Color.argb(168, 28, 24, 36)
    val FILL = Color.argb(23, 255, 255, 255)
    val FOCUS = Color.rgb(245, 243, 246)
    val GOOD = Color.rgb(95, 224, 166)
    val MID = Color.rgb(255, 196, 107)
    val BAD = Color.rgb(255, 122, 138)

    fun soft(color: Int) = Color.argb(36, Color.red(color), Color.green(color), Color.blue(color))

    /** 0 = 没测过，-1 = 超时 */
    fun delay(ms: Int, onLight: Boolean = false): Int = when {
        ms == 0 -> if (onLight) INK2 else T3
        ms < 0 || ms >= 250 -> if (onLight) Color.rgb(199, 43, 77) else BAD
        ms >= 150 -> if (onLight) Color.rgb(184, 115, 0) else MID
        else -> if (onLight) Color.rgb(15, 140, 92) else GOOD
    }
}

object Format {
    fun size(bytes: Long): String = when {
        bytes >= 1L shl 40 -> "%.2f TB".format(Locale.ROOT, bytes / (1L shl 40).toDouble())
        bytes >= 1L shl 30 -> "%.2f GB".format(Locale.ROOT, bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.1f MB".format(Locale.ROOT, bytes / (1L shl 20).toDouble())
        else -> "${bytes / 1024} KB"
    }

    fun span(seconds: Long): String =
        if (seconds >= 3600) "%d:%02d:%02d".format(Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%02d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)

    fun delay(ms: Int): String = if (ms == 0) "—" else if (ms < 0) "超时" else "$ms ms"
    fun date(seconds: Long): String = SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(seconds * 1000))

    fun ago(millis: Long): String {
        val minutes = (System.currentTimeMillis() - millis) / 60_000
        return when {
            millis <= 0 -> "没更新过"
            minutes < 1 -> "刚刚更新"
            minutes < 60 -> "$minutes 分钟前更新"
            minutes < 48 * 60 -> "${minutes / 60} 小时前更新"
            else -> "${minutes / 1440} 天前更新"
        }
    }

    fun usage(used: Long, total: Long, expire: Long, separator: String = " · "): String = listOfNotNull(
        if (total > 0) "已用 ${size(used)} / ${size(total)}" else if (used > 0) "已用 ${size(used)}" else null,
        if (expire > 0) "到期 ${date(expire)}" else null).joinToString(separator)
}

/**
 * 画布按 960×540 排，所有尺寸按屏幕实际大小换算，不用系统的 dp：老盒子报的密度五花八门，1080p 报 160、213、320 的都有。
 */
class Ui(val context: Context, val lowMemory: Boolean) {
    private val unit = context.resources.displayMetrics.let { minOf(it.widthPixels / 960f, it.heightPixels / 540f) }
    fun px(value: Number): Int = Math.round(value.toFloat() * unit)

    fun text(value: CharSequence = "", size: Number = 14, color: Int = Palette.T1, bold: Boolean = false, lines: Int = 1) =
        TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat() * unit)
            setTextColor(color)
            includeFontPadding = false
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
            if (lines == 1) setSingleLine() else setLineSpacing(0f, 1.25f)
        }

    fun box(color: Int, radius: Number, stroke: Int = 0, width: Number = 1) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = px(radius).toFloat()
        if (stroke != 0) setStroke(maxOf(1, px(width)), stroke)
    }

    /** 焦点（列表里是 selected）、选中（activated）、平时三种样子。焦点必须一眼看得见：遥控器没有光标 */
    fun states(normal: Drawable, focused: Drawable, active: Drawable? = null) = StateListDrawable().apply {
        for (state in FOCUS) addState(intArrayOf(state), focused)
        if (active != null) addState(intArrayOf(android.R.attr.state_activated), active)
        addState(intArrayOf(), normal)
    }

    fun colors(normal: Int, focused: Int, active: Int = normal) = ColorStateList(
        arrayOf(intArrayOf(FOCUS[0]), intArrayOf(FOCUS[1]), intArrayOf(android.R.attr.state_activated), intArrayOf()),
        intArrayOf(focused, focused, active, normal))

    fun row(vararg views: View, gap: Number = 0) = line(LinearLayout.HORIZONTAL, views, gap).apply { gravity = Gravity.CENTER_VERTICAL }
    fun column(vararg views: View, gap: Number = 0) = line(LinearLayout.VERTICAL, views, gap)

    private fun line(direction: Int, views: Array<out View>, gap: Number) = LinearLayout(context).apply {
        orientation = direction
        clipChildren = false
        clipToPadding = false
        for ((i, view) in views.withIndex()) {
            val params = view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
                if (direction == LinearLayout.VERTICAL && view is ViewGroup) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT)
            if (i > 0) if (direction == LinearLayout.VERTICAL) params.topMargin += px(gap) else params.leftMargin += px(gap)
            addView(view, params)
        }
    }

    fun space() = View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 1f) }

    /** 按钮：平时玻璃底，焦点白底黑字；主按钮是樱粉 */
    fun button(label: String, primary: Boolean = false, action: () -> Unit) = text(label, 16, bold = true).apply {
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        setPadding(px(26), px(14), px(26), px(14))
        val normal = if (primary) box(Palette.soft(Palette.PINK), 30, Palette.PINK) else box(Palette.FILL, 30)
        background = states(normal, box(if (primary) Palette.PINK else Palette.FOCUS, 30))
        setTextColor(colors(if (primary) Palette.PINK else Palette.T1, Palette.INK))
        setOnClickListener { action() }
        lift(this)
    }

    /** 焦点放大一点。低内存的盒子省掉动画 */
    fun lift(view: View, factor: Float = 1.06f) {
        if (lowMemory) return
        view.setOnFocusChangeListener { v, focused ->
            v.animate().scaleX(if (focused) factor else 1f).scaleY(if (focused) factor else 1f).setDuration(120).start()
        }
    }

    /** 跟着父视图的焦点 / 选中变色的文字，要在加进父视图之前设 */
    fun follow(view: TextView, normal: Int, focused: Int, active: Int = normal) = view.apply {
        isDuplicateParentStateEnabled = true
        setTextColor(colors(normal, focused, active))
    }

    fun glass(vararg views: View, gap: Number = 6) = column(*views, gap = gap).apply {
        background = box(Palette.GLASS, 16, Palette.FILL)
        setPadding(px(16), px(14), px(16), px(14))
    }

    companion object {
        val FOCUS = intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected)
    }
}

/** 内容没变就不重排：首页每秒刷新一次 */
fun TextView.show(value: CharSequence) { if (text.toString() != value.toString()) text = value }
fun View.visible(on: Boolean) { val next = if (on) View.VISIBLE else View.GONE; if (visibility != next) visibility = next }
fun weight(value: Float, height: Int = WRAP_CONTENT) = LinearLayout.LayoutParams(0, height, value)
