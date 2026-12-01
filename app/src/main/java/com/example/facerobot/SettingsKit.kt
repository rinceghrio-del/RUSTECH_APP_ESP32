package com.example.facerobot

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Mga reusable na piyesa para sa magagandang settings screen (dark/modern, kapareho ng tema ng ModernDialog).
 *
 * Gamitin: gumawa ng page() -> magdagdag ng hero()/section() -> ilagay ang switchRow()/segmented()/slider()/field()
 * sa loob ng section -> ibigay ang scroll(page) sa ModernDialog().setView(...). May tag na "keepstyle" ang root kaya
 * HINDI na ito ire-restyle ng restyleDialogContent() ng MainActivity (sarili nating styling ang gamit dito).
 */
class SettingsKit(private val ctx: Context) {

    companion object {
        val ACCENT = 0xFF00E5C7.toInt()
        val ACCENT2 = 0xFF00B4FF.toInt()
        val ON_ACCENT = 0xFF04342C.toInt()
        val CARD = 0xFF171A23.toInt()
        val CARD_STROKE = 0x14FFFFFF
        val FIELD_BG = 0xFF0E1016.toInt()
        val TEXT = 0xFFE9EBF2.toInt()
        val DIM = 0xFF8B90A3.toInt()
        val WARN = 0xFFFFB84D.toInt()
        val BAD = 0xFFFF6B6B.toInt()
        val INFO = 0xFF7C9CFF.toInt()
        const val KEEP = "keepstyle"
    }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    // ------------------------------------------------------------------------------------ basics

    private fun rounded(fill: Int, radiusDp: Int, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }

    private fun rippleBg(fill: Int, strokeColor: Int, radiusDp: Int): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(0x30FFFFFF),
            rounded(fill, radiusDp, strokeColor),
            rounded(Color.WHITE, radiusDp)
        )

    fun label(text: CharSequence, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    // ------------------------------------------------------------------------------------ page

    fun page(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        tag = KEEP
    }

    fun scroll(page: View): ScrollView = ScrollView(ctx).apply {
        tag = KEEP
        isVerticalScrollBarEnabled = false
        addView(page)
    }

    /** Idagdag ang child sa parent na may espasyo sa itaas. */
    fun add(parent: LinearLayout, child: View, topDp: Int = 10) {
        parent.addView(
            child,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(topDp) }
        )
    }

    /** Pumasok nang isa-isa (fade + akyat) ang mga direktang anak ng page. Tawagin pagkatapos ma-show ang dialog. */
    fun staggerIn(parent: ViewGroup) {
        for (i in 0 until parent.childCount) {
            val v = parent.getChildAt(i)
            v.alpha = 0f
            v.translationY = dp(12).toFloat()
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(40L + i * 45L)
                .setDuration(240)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    // ------------------------------------------------------------------------------------ hero + chips

    fun chip(text: String, on: Boolean, tone: Int = ACCENT): TextView =
        label(text, 11f, if (on) tone else DIM, bold = true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rounded(
                if (on) withAlpha(tone, 0x26) else 0x14FFFFFF,
                20,
                if (on) withAlpha(tone, 0x66) else 0
            )
        }

    /** Malaking banner sa itaas ng page: icon, pamagat, paliwanag, at hanay ng status chips. */
    fun hero(icon: String, title: String, subtitle: String, chips: List<TextView> = emptyList()): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0x3300E5C7, 0x2200B4FF)
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x3300E5C7)
            }
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(label(icon, 30f, Color.WHITE))
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 17f, Color.WHITE, bold = true))
        col.addView(label(subtitle, 12f, DIM))
        top.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(12) })
        box.addView(top)
        if (chips.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            chips.forEachIndexed { i, c ->
                row.addView(c, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) leftMargin = dp(6) })
            }
            val scroller = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(row)
            }
            box.addView(scroller, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        }
        return box
    }

    // ------------------------------------------------------------------------------------ sections

    class Section(val card: LinearLayout, val body: LinearLayout)

    fun section(icon: String, title: String, subtitle: String? = null, tint: Int = 0x2200E5C7): Section {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(CARD, 18, CARD_STROKE)
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bubble = label(icon, 16f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(tint)
            }
        }
        head.addView(bubble, LinearLayout.LayoutParams(dp(34), dp(34)))
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 14.5f, Color.WHITE, bold = true))
        if (!subtitle.isNullOrBlank()) col.addView(label(subtitle, 11f, DIM))
        head.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(10) })
        card.addView(head)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(body, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        return Section(card, body)
    }

    fun Section.row(v: View, topDp: Int = 6) = add(body, v, topDp)

    fun divider(): View = View(ctx).apply {
        setBackgroundColor(0x14FFFFFF)
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
            topMargin = dp(6)
            bottomMargin = dp(2)
        }
    }

    /** Header ng grupo sa main menu (maliit na label + manipis na linya). */
    fun groupHeader(icon: String, text: String): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(label("$icon  $text", 11f, ACCENT, bold = true).apply { letterSpacing = 0.12f })
        val line = View(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x4400E5C7, 0x00000000)
            )
        }
        row.addView(line, LinearLayout.LayoutParams(0, dp(1), 1f).apply { leftMargin = dp(10) })
        return row
    }

    // ------------------------------------------------------------------------------------ switch

    class SwitchRow(val view: View, val sw: Switch) {
        var isChecked: Boolean
            get() = sw.isChecked
            set(v) { sw.isChecked = v }
    }

    fun switchRow(
        title: String,
        desc: String? = null,
        checked: Boolean,
        onChange: ((Boolean) -> Unit)? = null
    ): SwitchRow {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(8), dp(4), dp(8))
            background = rippleBg(0x00000000, 0, 12)
            isClickable = true
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 13.5f, TEXT, bold = true))
        if (!desc.isNullOrBlank()) col.addView(label(desc, 11f, DIM).apply { setPadding(0, dp(2), 0, 0) })
        val sw = Switch(ctx).apply {
            isChecked = checked
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(ACCENT, 0xFF9AA0B4.toInt())
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(0xFF00A896.toInt(), 0xFF3A3F52.toInt())
            )
            setOnCheckedChangeListener { _, v -> onChange?.invoke(v) }
        }
        row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        return SwitchRow(row, sw)
    }

    // ------------------------------------------------------------------------------------ segmented

    class Segmented(val view: LinearLayout) {
        var selected: Int = 0
    }

    fun segmented(options: List<String>, selected: Int, onSelect: ((Int) -> Unit)? = null): Segmented {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = rounded(FIELD_BG, 14, CARD_STROKE)
        }
        val seg = Segmented(wrap)
        seg.selected = selected.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        val tvs = ArrayList<TextView>()
        fun paint() {
            tvs.forEachIndexed { i, tv ->
                val on = i == seg.selected
                tv.setTextColor(if (on) ON_ACCENT else DIM)
                tv.background = if (on) GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(ACCENT, ACCENT2)
                ).apply { cornerRadius = dp(11).toFloat() }
                else rounded(Color.TRANSPARENT, 11)
            }
        }
        options.forEachIndexed { i, text ->
            val tv = label(text, 12.5f, DIM, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(9), dp(8), dp(9))
                setOnClickListener {
                    seg.selected = i
                    paint()
                    onSelect?.invoke(i)
                }
            }
            tvs.add(tv)
            wrap.addView(tv, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        paint()
        return seg
    }

    // ------------------------------------------------------------------------------------ text field

    class Field(val view: View, val edit: EditText) {
        val text: String get() = edit.text.toString()
    }

    fun field(
        title: String,
        hint: String,
        value: String,
        secret: Boolean = false,
        numeric: Boolean = false,
        helper: String? = null
    ): Field {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label(title, 12f, 0xFFC4C9DB.toInt(), bold = true))

        val edit = EditText(ctx).apply {
            this.hint = hint
            setHintTextColor(0xFF6B7084.toInt())
            setTextColor(Color.WHITE)
            textSize = 14f
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setText(value)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(FIELD_BG, 12, 0x26FFFFFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                textCursorDrawable = GradientDrawable().apply {
                    setColor(ACCENT)
                    setSize(dp(2), -1)
                }
            }
            if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(edit, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (secret) {
            var hidden = true
            val eye = label("👁", 16f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = rippleBg(0xFF1E212C.toInt(), 0, 12)
                alpha = 0.7f
                setOnClickListener {
                    hidden = !hidden
                    val sel = edit.selectionEnd.coerceIn(0, edit.text.length)
                    edit.transformationMethod =
                        if (hidden) PasswordTransformationMethod.getInstance()
                        else HideReturnsTransformationMethod.getInstance()
                    edit.setSelection(sel)
                    alpha = if (hidden) 0.7f else 1f
                }
            }
            row.addView(eye, LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) })
        }
        box.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        if (!helper.isNullOrBlank()) {
            box.addView(label(helper, 11f, DIM).apply { setPadding(0, dp(4), 0, 0) })
        }
        return Field(box, edit)
    }

    // ------------------------------------------------------------------------------------ slider

    class Slider(val view: View, private val bar: SeekBar, private val min: Int) {
        val value: Int get() = bar.progress + min
    }

    fun slider(
        title: String,
        desc: String?,
        lo: Int,
        hi: Int,
        value: Int,
        unit: String = ""
    ): Slider {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(2))
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(title, 13.5f, TEXT, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        val valueTv = label("", 12f, ACCENT, bold = true).apply {
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = rounded(0x1A00E5C7, 12)
        }
        head.addView(valueTv)
        box.addView(head)
        if (!desc.isNullOrBlank()) box.addView(label(desc, 11f, DIM).apply { setPadding(0, dp(2), 0, 0) })

        val span = (hi - lo).coerceAtLeast(1)
        val bar = SeekBar(ctx).apply {
            this.max = span
            progress = (value - lo).coerceIn(0, span)
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF3A3F52.toInt())
        }
        fun show() { valueTv.text = "${bar.progress + lo}$unit" }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = show()
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        show()
        box.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        return Slider(box, bar, lo)
    }

    // ------------------------------------------------------------------------------------ usage bar

    fun usageBar(used: Int, limit: Int, caption: String): View {
        val pct = if (limit > 0) (used * 100f / limit).coerceIn(0f, 100f) else 0f
        val color = when {
            pct >= 90f -> BAD
            pct >= 70f -> WARN
            else -> ACCENT
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(label(caption, 12.5f, TEXT, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(label("${pct.toInt()}%", 12f, color, bold = true))
        box.addView(head)

        val track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(0xFF0E1016.toInt(), 6)
        }
        val fill = View(ctx).apply { background = rounded(color, 6) }
        track.addView(fill, LinearLayout.LayoutParams(0, MATCH, pct.coerceAtLeast(1f)))
        track.addView(View(ctx), LinearLayout.LayoutParams(0, MATCH, (100f - pct).coerceAtLeast(0.01f)))
        box.addView(track, LinearLayout.LayoutParams(MATCH, dp(8)).apply { topMargin = dp(6) })
        return box
    }

    // ------------------------------------------------------------------------------------ misc

    fun note(text: String, tone: Int = INFO): View =
        label(text, 11.5f, 0xFFC4C9DB.toInt()).apply {
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(withAlpha(tone, 0x1A), 12, withAlpha(tone, 0x40))
        }

    fun actionButton(text: String, danger: Boolean = false, onClick: (TextView) -> Unit): TextView {
        val color = if (danger) BAD else ACCENT
        return label(text, 13f, color, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rippleBg(withAlpha(color, 0x1A), withAlpha(color, 0x55), 12)
            setOnClickListener { onClick(this) }
        }
    }

    /** Hanay ng maliliit na pindutan (hal. mga preset ng model). */
    fun chips(items: List<String>, onPick: (String) -> Unit): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, text ->
            val c = chip(text, false).apply {
                isClickable = true
                setOnClickListener { onPick(text) }
            }
            row.addView(c, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) leftMargin = dp(6) })
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
    }
}
