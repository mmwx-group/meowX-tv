package net.meowx.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import android.widget.GridView
import android.widget.ListView
import net.meowx.tv.R
import org.json.JSONObject

/** 整屏背景：右边品牌大图，往左、往下压暗到底色。不做实时模糊；低内存设备按 RGB_565 解码。 */
@SuppressLint("ViewConstructor")
class Backdrop(context: Context, lowMemory: Boolean) : View(context) {
    private val art: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.hero, BitmapFactory.Options().apply {
        inScaled = false
        if (lowMemory) inPreferredConfig = Bitmap.Config.RGB_565
    })
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val floor = Paint()
    /** 1 = 首页；别的页压淡 */
    var strength = 1f
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        fun bg(alpha: Float) = Color.argb((alpha * 255).toInt(), 11, 10, 16)
        shade.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(bg(1f), bg(.82f), bg(.25f), bg(.55f)),
            floatArrayOf(.3f, .52f, .78f, 1f), Shader.TileMode.CLAMP)
        floor.shader = LinearGradient(0f, h.toFloat(), 0f, 0f, intArrayOf(bg(1f), bg(0f)), floatArrayOf(.04f, .46f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Palette.BG)
        val side = height * 1.1f
        val left = width - side + height * .03f
        val top = -height * .07f
        paint.alpha = ((.35f + .65f * strength) * 255).toInt()
        canvas.drawBitmap(art, null, RectF(left, top, left + side, top + side), paint)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), floor)
    }
}

/** 用量条 */
@SuppressLint("ViewConstructor")
class UsageBar(context: Context, private val radius: Float) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 255, 255, 255) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    var fraction = 0f
        set(value) { val next = value.coerceIn(0f, 1f); if (field != next) { field = next; invalidate() } }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        fill.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, Palette.PINK, Palette.LILAC, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, track)
        if (fraction > 0) canvas.drawRoundRect(0f, 0f, maxOf(width * fraction, height.toFloat()), height.toFloat(), radius, radius, fill)
    }
}

/** 二维码：内核给每个格子是黑是白，这里照着画，四周留 4 格白边 */
class QrView(context: Context) : View(context) {
    private var rows: List<String> = emptyList()
    private val paint = Paint().apply { color = Color.BLACK }

    fun set(qr: JSONObject?) {
        val list = qr?.optJSONArray("rows")
        val next = if (list == null) emptyList() else List(list.length()) { list.getString(it) }
        if (next != rows) { rows = next; invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        if (rows.isEmpty()) return
        // 每格取整数像素：有的格子宽有的窄，手机不好扫
        val cell = maxOf(1, minOf(width, height) / (rows.size + 8))
        val left = (width - cell * rows.size) / 2
        val top = (height - cell * rows.size) / 2
        for ((y, row) in rows.withIndex()) for ((x, bit) in row.withIndex()) if (bit == '1') {
            canvas.drawRect((left + x * cell).toFloat(), (top + y * cell).toFloat(), (left + (x + 1) * cell).toFloat(), (top + (y + 1) * cell).toFloat(), paint)
        }
    }
}

/** 焦点回到列表时停在原来那一项。系统的做法是挑离上一个焦点最近的，会跳到别的代理组去 */
class KeepList(context: Context) : ListView(context) {
    init { divider = null; selector = ColorDrawable(Color.TRANSPARENT); isVerticalScrollBarEnabled = false; clipToPadding = false }
    override fun onFocusChanged(gain: Boolean, direction: Int, from: android.graphics.Rect?) = super.onFocusChanged(gain, direction, null)
}

class KeepGrid(context: Context) : GridView(context) {
    init { selector = ColorDrawable(Color.TRANSPARENT); isVerticalScrollBarEnabled = false; clipToPadding = false }
    override fun onFocusChanged(gain: Boolean, direction: Int, from: android.graphics.Rect?) = super.onFocusChanged(gain, direction, null)
}

/** 旗帜 emoji 原样显示；电视的系统字体缺这面旗时用随包的图片顶上，不换成国家码 */
object Flags {
    private val paint = Paint()
    private val known = HashMap<String, Boolean>()
    private val images = HashMap<String, Bitmap?>()
    private val pair = Regex("[\\uD83C][\\uDDE6-\\uDDFF][\\uD83C][\\uDDE6-\\uDDFF]")

    fun show(context: Context, text: String, size: Float): CharSequence {
        val missing = pair.findAll(text).filterNot { m -> known.getOrPut(m.value) { paint.hasGlyph(m.value) } }.toList()
        if (missing.isEmpty()) return text
        val out = SpannableString(text)
        for (match in missing) {
            val code = "" + ('a' + (match.value[1].code - 0xDDE6)) + ('a' + (match.value[3].code - 0xDDE6))
            val image = images.getOrPut(code) {
                runCatching { context.assets.open("flags/$code.png").use(BitmapFactory::decodeStream) }.getOrNull()
            } ?: continue
            val drawable = BitmapDrawable(context.resources, image)
            drawable.setBounds(0, 0, Math.round(size * image.width / image.height * .86f), Math.round(size * .86f))
            out.setSpan(ImageSpan(drawable, ImageSpan.ALIGN_BASELINE), match.range.first, match.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }
}
