package com.mmbasic.keyboard

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Everything the settings screen edits. */
data class Settings(
    val host: String,
    val port: Int,
    val dark: Boolean,
    val vibrate: Boolean,
    val intensity: Int,      // 10..100 %
    val repeatDelay: Int,    // ms
    val repeatRate: Int,     // repeats per second
)

/** What the Connection tab's status panel shows; read again every few hundred ms. */
class LinkStatus(val state: Int, val reason: String, val waiting: Int, val lastSent: String)

/**
 * Full-screen settings with tabs down the left: Connection (with a live status panel),
 * Look & feel, and Key repeat. Cancel and Save sit at the bottom right.
 * Built in code, so it needs no layout files or extra libraries.
 */
class SettingsScreen(
    private val activity: Activity,
    start: Settings,
    private val status: () -> LinkStatus,
    private val onSave: (Settings) -> Unit,
    private val onClosed: () -> Unit,
) {
    private var draft = start
    private var tab = 0            // 0 Connection, 1 Look & feel, 2 Key repeat
    private val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    private val root = FrameLayout(activity)
    private val ticker = Handler(Looper.getMainLooper())

    // live status views (only while the Connection tab is showing)
    private var statusDot: View? = null
    private var statusTitle: TextView? = null
    private var statusDetail: TextView? = null
    private var statusLast: TextView? = null

    private class Palette(
        val bg: Int, val surface: Int, val raised: Int, val field: Int, val line: Int,
        val text: Int, val muted: Int, val accent: Int, val accentText: Int,
        val trackOff: Int, val segBg: Int, val segText: Int,
    )
    private val darkPalette = Palette(
        0xFF0E1116.toInt(), 0xFF161B22.toInt(), 0xFF1E252E.toInt(), 0xFF0E1116.toInt(), 0xFF2C3540.toInt(),
        0xFFE6EDF3.toInt(), 0xFF9AA7B7.toInt(), 0xFFF2A93B.toInt(), 0xFF1A1205.toInt(),
        0xFF3A4452.toInt(), 0xFF0E1116.toInt(), 0xFFC9D3DE.toInt())
    private val lightPalette = Palette(
        0xFFD1D5DB.toInt(), 0xFFFFFFFF.toInt(), 0xFFF3F5F8.toInt(), 0xFFFFFFFF.toInt(), 0xFFC9D0D9.toInt(),
        0xFF111418.toInt(), 0xFF4A5361.toInt(), 0xFFE39A2D.toInt(), 0xFF1A1205.toInt(),
        0xFFB8C1CC.toInt(), 0xFFEEF1F5.toInt(), 0xFF2B323D.toInt())
    private val c get() = if (draft.dark) darkPalette else lightPalette

    private val delays = listOf(250, 400, 500, 750, 1000)
    private val rates = listOf(10, 15, 20, 30, 40)

    fun show(hideBars: (Dialog) -> Unit) {
        dialog.setContentView(root)
        // When the on-screen keyboard opens, slide the screen up rather than shrinking it
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        // Re-fit whenever the screen size changes (e.g. rotation)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) fitToScreen()
        }
        dialog.setOnDismissListener { ticker.removeCallbacksAndMessages(null); onClosed() }
        dialog.setOnShowListener { hideBars(dialog) }
        render()
        dialog.show()
        tick()
    }

    // ---------------- building the screen ----------------

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.resources.displayMetrics)
    private fun dpi(v: Int) = dp(v.toFloat()).toInt()

    private fun rounded(color: Int, radius: Float, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius)
        if (strokeColor != null) setStroke(dpi(1), strokeColor)
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        else typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dpi(top) }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun render() {
        statusDot = null; statusTitle = null; statusDetail = null; statusLast = null
        root.removeAllViews()
        root.setBackgroundColor(c.bg)

        // The screen is laid out at the keyboard's design size (844 x 390) and then
        // enlarged evenly to fit, so a tablet shows the phone layout, just bigger.
        val box = FrameLayout(activity)
        root.addView(box, FrameLayout.LayoutParams(dpi(DESIGN_W), dpi(DESIGN_H), Gravity.CENTER))
        frame = box
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(row, FrameLayout.LayoutParams(MATCH, MATCH))

        // ---- tabs down the left ----
        val rail = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(c.surface) }
            setPadding(dpi(40), dpi(14), dpi(12), dpi(14))
        }
        row.addView(rail, LinearLayout.LayoutParams(dpi(220), MATCH))
        rail.addView(text("Settings", 20f, c.text, bold = true).apply { setPadding(dpi(16), 0, 0, dpi(10)) })
        listOf("Connection", "Look & feel", "Key repeat").forEachIndexed { i, name ->
            val on = i == tab
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (on) rounded(c.raised, 10f) else null
                isClickable = true
                contentDescription = name
                setOnClickListener { tab = i; render() }
            }
            item.addView(View(activity).apply { setBackgroundColor(if (on) c.accent else 0) }, LinearLayout.LayoutParams(dpi(3), dpi(28)))
            item.addView(text(name, 15f, if (on) c.text else c.muted, bold = on).apply { setPadding(dpi(13), 0, dpi(8), 0) })
            rail.addView(item, lp(MATCH, dpi(48), top = 4))
        }
        // thin line between the tabs and the content
        row.addView(View(activity).apply { setBackgroundColor(c.line) }, LinearLayout.LayoutParams(dpi(1), MATCH))

        // ---- content on the right ----
        val right = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(28), dpi(16), dpi(40), dpi(12))
        }
        row.addView(right, LinearLayout.LayoutParams(0, MATCH, 1f))
        val scroll = ScrollView(activity).apply { isFillViewport = true }
        right.addView(scroll, lp(MATCH, 0, 1f))
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        when (tab) {
            0 -> connectionTab(body)
            1 -> lookTab(body)
            else -> repeatTab(body)
        }

        // ---- Cancel / Save ----
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        right.addView(buttons, lp(MATCH, WRAP, top = 8))
        buttons.addView(button("Cancel", filled = false) { dialog.dismiss() })
        buttons.addView(button("Save", filled = true) { save() }, LinearLayout.LayoutParams(WRAP, dpi(44)).apply { leftMargin = dpi(10) })
        fitToScreen()
    }

    private val DESIGN_W = 844
    private val DESIGN_H = 390
    private var frame: View? = null

    private fun fitToScreen() {
        val f = frame ?: return
        if (root.width == 0 || root.height == 0) { root.post { fitToScreen() }; return }
        val s = minOf(root.width / dp(DESIGN_W.toFloat()), root.height / dp(DESIGN_H.toFloat()))
        f.scaleX = s
        f.scaleY = s
    }

    private fun button(label: String, filled: Boolean, click: () -> Unit) = text(label, 15f, if (filled) c.accentText else c.text, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dpi(44)
        setPadding(dpi(if (filled) 26 else 20), 0, dpi(if (filled) 26 else 20), 0)
        background = if (filled) rounded(c.accent, 10f) else rounded(0, 10f, c.line)
        isClickable = true
        setOnClickListener { click() }
    }

    private fun section(parent: LinearLayout, name: String, top: Int = 0) {
        parent.addView(text(name.uppercase(), 11f, c.accent, bold = true).apply { letterSpacing = 0.08f }, lp(WRAP, WRAP, top = top))
    }

    private fun label(s: String) = text(s, 12f, c.muted, bold = true)

    // ---------------- Connection ----------------

    private fun connectionTab(body: LinearLayout) {
        section(body, "Connection")

        // live status panel
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.raised, 12f, c.line)
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
        }
        body.addView(panel, lp(MATCH, WRAP, top = 12))
        val dot = View(activity)
        panel.addView(dot, LinearLayout.LayoutParams(dpi(14), dpi(14)))
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(12), 0, dpi(8), 0) }
        panel.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        val title = text("", 15f, c.text, bold = true)
        val detail = text("", 12f, c.muted)
        words.addView(title); words.addView(detail)
        val lastBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        panel.addView(lastBox)
        lastBox.addView(text("Last sent", 12f, c.muted).apply { gravity = Gravity.END })
        val last = text("", 13f, c.text).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.END }
        lastBox.addView(last)
        statusDot = dot; statusTitle = title; statusDetail = detail; statusLast = last
        updateStatus()

        // Dongle IP and Port side by side
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(fields, lp(MATCH, WRAP, top = 14))
        fields.addView(field("Dongle IP", draft.host, numeric = false) { draft = draft.copy(host = it) }, LinearLayout.LayoutParams(0, WRAP, 2f))
        fields.addView(field("Port", draft.port.toString(), numeric = true) {
            draft = draft.copy(port = it.toIntOrNull() ?: draft.port)
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dpi(12) })

        body.addView(text("Join the PicoKeyboard Wi-Fi in Android settings first. If Android says it has no internet, choose to stay connected.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))
    }

    private fun field(name: String, value: String, numeric: Boolean, changed: (String) -> Unit): View {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label(name))
        val edit = EditText(activity).apply {
            setText(value)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(c.text)
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            background = rounded(c.field, 9f, c.line)
            setPadding(dpi(12), 0, dpi(12), 0)
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            contentDescription = name
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(s: Editable?) { changed(s?.toString()?.trim() ?: "") }
            })
        }
        box.addView(edit, lp(MATCH, dpi(44), top = 4))
        return box
    }

    private fun updateStatus() {
        val dot = statusDot ?: return
        val s = status()
        val addr = "${draft.host}:${draft.port}"
        val (color, title, detail) = when (s.state) {
            1 -> if (s.waiting > 0) Triple(0xFFF2A93B.toInt(), "Connected", "Dongle at $addr · ${s.waiting} waiting")
                 else Triple(0xFF3FB950.toInt(), "Connected", "Dongle at $addr")
            2 -> Triple(0xFFF85149.toInt(), "Not connected", s.reason)
            else -> Triple(0xFFF2A93B.toInt(), "Connecting…",
                "Trying $addr" + if (s.waiting > 0) " · ${s.waiting} waiting to send" else "")
        }
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        statusTitle?.text = title
        statusDetail?.text = detail
        statusLast?.text = s.lastSent
    }

    private fun tick() {
        updateStatus()
        ticker.postDelayed({ tick() }, 300)
    }

    // ---------------- Look & feel ----------------

    private fun lookTab(body: LinearLayout) {
        section(body, "Look & feel")
        body.addView(switchRow("Dark Style", "Dark keys with amber highlights", draft.dark) {
            draft = draft.copy(dark = it); root.post { render() }
        }, lp(MATCH, WRAP, top = 8))
        body.addView(switchRow("Vibrate", "Buzz on each key press", draft.vibrate) {
            draft = draft.copy(vibrate = it); root.post { render() }
        }, lp(MATCH, WRAP, top = 6))
        if (draft.vibrate) body.addView(intensityBox(), lp(MATCH, WRAP, top = 8))
    }

    private fun switchRow(name: String, sub: String, on: Boolean, changed: (Boolean) -> Unit): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dpi(48)
        }
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(name, 15f, c.text))
        words.addView(text(sub, 12f, c.muted))
        val sw = Switch(activity).apply {
            isChecked = on
            contentDescription = name
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()))
            trackTintList = ColorStateList(states, intArrayOf(c.accent, c.trackOff))
            trackTintMode = android.graphics.PorterDuff.Mode.SRC
            setOnCheckedChangeListener { _, v -> changed(v) }
        }
        row.addView(sw)
        row.isClickable = true
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun intensityBox(): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(c.raised, 10f)
            setPadding(dpi(12), dpi(8), dpi(12), dpi(8))
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(head)
        head.addView(label("Intensity"), LinearLayout.LayoutParams(0, WRAP, 1f))
        val pct = text("${draft.intensity}%", 13f, c.text, bold = true)
        head.addView(pct)
        val bar = SeekBar(activity).apply {
            max = 18                                     // 10..100 in steps of 5
            progress = ((draft.intensity - 10) / 5).coerceIn(0, 18)
            progressTintList = ColorStateList.valueOf(c.accent)
            thumbTintList = ColorStateList.valueOf(c.accent)
            progressBackgroundTintList = ColorStateList.valueOf(c.trackOff)
            contentDescription = "Intensity"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    draft = draft.copy(intensity = 10 + p * 5)
                    pct.text = "${draft.intensity}%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(bar, lp(MATCH, dpi(32), top = 2))
        val ends = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        ends.addView(text("Light", 11f, c.muted), LinearLayout.LayoutParams(0, WRAP, 1f))
        ends.addView(text("Strong", 11f, c.muted))
        box.addView(ends)
        return box
    }

    // ---------------- Key repeat ----------------

    private fun repeatTab(body: LinearLayout) {
        section(body, "Key repeat")
        body.addView(segmented("Repeat Delay", "ms before repeating", delays, draft.repeatDelay) {
            draft = draft.copy(repeatDelay = it); render()
        }, lp(MATCH, WRAP, top = 12))
        body.addView(segmented("Repeat Rate", "repeats per second", rates, draft.repeatRate) {
            draft = draft.copy(repeatRate = it); render()
        }, lp(MATCH, WRAP, top = 14))
        body.addView(text("Hold a key and it repeats after the delay, at the rate, like a PC keyboard. Shift, Sym, Ctrl, Cursor and Caps don't repeat.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))
    }

    private fun segmented(name: String, unit: String, values: List<Int>, current: Int, picked: (Int) -> Unit): View {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(head)
        head.addView(label(name), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(text(unit, 12f, c.muted))
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(c.segBg, 9f, c.line)
            setPadding(dpi(2), dpi(2), dpi(2), dpi(2))
        }
        box.addView(bar, lp(MATCH, WRAP, top = 5))
        for (v in values) {
            val on = v == current
            bar.addView(text(v.toString(), 14f, if (on) c.accentText else c.segText, bold = on).apply {
                gravity = Gravity.CENTER
                background = if (on) rounded(c.accent, 7f) else null
                isClickable = true
                contentDescription = "$name $v $unit"
                setOnClickListener { picked(v) }
            }, LinearLayout.LayoutParams(0, dpi(40), 1f))
        }
        return box
    }

    // ---------------- Save ----------------

    private fun save() {
        val host = draft.host.trim().ifEmpty { "192.168.4.1" }
        val port = draft.port.takeIf { it in 1..65535 } ?: 5000
        onSave(draft.copy(host = host, port = port))
        dialog.dismiss()
    }
}
