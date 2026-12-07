package com.mmbasic.keyboard

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
    val colLight: KeyColours,  // key colours for the Light keyboard
    val colDark: KeyColours,   // and for the Dark one
)

/** What the Connection tab's status panel shows; read again every few hundred ms. */
class LinkStatus(val state: Int, val reason: String, val waiting: Int, val lastSent: String)

/**
 * Full-screen settings with tabs down the left: Connection (with a live status panel),
 * Look & feel, Colours, and Key repeat. Cancel and Save sit at the bottom right.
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
    private var tab = 0            // 0 Connection, 1 Look & feel, 2 Colours, 3 Key repeat
    private var hideBarsFn: ((Dialog) -> Unit)? = null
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
        hideBarsFn = hideBars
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
        preview = null
        liveHooks.clear()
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
        listOf("Connection", "Look & feel", "Colours", "Key repeat").forEachIndexed { i, name ->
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
        if (tab == 2) {
            // Colours has its own scrolling list, so it is not inside the page's scroller
            val area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            right.addView(area, lp(MATCH, 0, 1f))
            coloursTab(area)
        } else {
            val scroll = ScrollView(activity).apply { isFillViewport = true }
            right.addView(scroll, lp(MATCH, 0, 1f))
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
            when (tab) {
                0 -> connectionTab(body)
                1 -> lookTab(body)
                else -> repeatTab(body)
            }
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

    // ---------------- Colours ----------------
    // A list of colour groups (keys with their own colours listed under Function keys and
    // Modifier keys), an editor with R, G and B sliders, a small live preview and a
    // full-size preview. Light and Dark keyboards each have their own colours.

    private class Slot(
        val id: String, val name: String, val sub: String,
        val two: Boolean = true, val singles: Boolean = false,
        val labels: Pair<String, String> = "Key" to "Legend",
    )

    private val slots = listOf(
        Slot("outside", "Outside border", "Around the keyboard", two = false),
        Slot("panel", "Keyboard panel", "Behind the keys", two = false),
        Slot("fkey", "Function keys", "F1–F12", singles = true),
        Slot("num", "Number keys", "1–0"),
        Slot("alpha", "Letter keys", "a–z"),
        Slot("mod", "Modifier keys", "Esc, Backspace, Del, Settings, Shift, Caps, Ctrl, Cursor, Sym", singles = true),
        Slot("enter", "Enter", "The tall key"),
        Slot("space", "Space bar", "The long key"),
        Slot("hi", "Held key", "Highlight while a modifier is held"),
        Slot("caps", "Caps Lock light", "The dot on the Caps key", labels = "On" to "Off"),
    )

    private val cols = hashMapOf(false to start.colLight.copy(), true to start.colDark.copy())
    private var editDark = start.dark          // which keyboard's colours are being edited
    private var sel: String? = null            // a slot id, or "single" for one key's own colours
    private var single = "F4"                  // the key whose own colours are being edited
    private var part = 0                       // 0 = key (or light on), 1 = legend (or light off)
    private var adding: String? = null         // "fkey" or "mod" while choosing a key to add
    private var tapped: String? = null         // a key tapped in the preview that could have its own colours
    private var preview: KeyboardView? = null
    private var updating = false
    private val liveHooks = ArrayList<() -> Unit>()
    private val kc: KeyColours get() = cols.getValue(editDark)

    private val swatchColours = listOf(
        0xFFFFFFFF.toInt(), 0xFFD1D5DB.toInt(), 0xFF6B7280.toInt(), 0xFF2B323D.toInt(), 0xFF000000.toInt(),
        0xFFD93A3F.toInt(), 0xFFF2A93B.toInt(), 0xFF2EA043.toInt(), 0xFF2563EB.toInt(), 0xFF8B5CF6.toInt())

    private fun slotOf(id: String?) = slots.firstOrNull { it.id == id }
    private fun isTwo() = sel == "single" || slotOf(sel)?.two == true
    private fun curPart() = if (isTwo()) part else 0

    /** The colour being edited: p = 0 key / light on, 1 legend / light off. */
    private fun getCol(p: Int): Int {
        val s = sel ?: return 0
        return when (s) {
            "single" -> (kc.singles[single] ?: kc.startFor(single))[p]
            "outside", "panel" -> kc[s]
            else -> kc[s + (if (p == 0) "K" else "L")]
        }
    }

    private fun setCol(v: Int) {
        val s = sel ?: return
        val p = curPart()
        when (s) {
            "single" -> kc.singles.getOrPut(single) { kc.startFor(single) }[p] = v
            "outside", "panel" -> kc.base[s] = v
            else -> kc.base[s + (if (p == 0) "K" else "L")] = v
        }
        refreshLive()
    }

    /** Bring the editor's controls and the preview up to date after a colour changes. */
    private fun refreshLive() {
        updating = true
        for (h in liveHooks) h()
        updating = false
        preview?.invalidate()
    }

    private fun channel(v: Int, ch: Int) = (v shr (16 - 8 * ch)) and 0xFF

    private fun withChannel(v: Int, ch: Int, x: Int): Int {
        val sh = 16 - 8 * ch
        return (v and (0xFF shl sh).inv()) or (x.coerceIn(0, 255) shl sh) or (0xFF shl 24)
    }

    private fun watcher(changed: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
        override fun afterTextChanged(s: Editable?) { changed(s?.toString() ?: "") }
    }

    private fun coloursTab(area: LinearLayout) {
        liveHooks.clear()

        // ---- top: which keyboard, and the full-size preview ----
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        area.addView(head, lp(MATCH, dpi(36)))
        head.addView(text("COLOURS", 11f, c.accent, bold = true).apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(choice(listOf("Light keyboard", "Dark keyboard"), if (editDark) 1 else 0, 13f) { i ->
            editDark = i == 1; adding = null; tapped = null; render()
        }, LinearLayout.LayoutParams(dpi(210), MATCH))
        head.addView(smallButton("Full size") { showFullPreview() }, LinearLayout.LayoutParams(WRAP, MATCH).apply { leftMargin = dpi(10) })

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(row, lp(MATCH, 0, 1f, top = 10))

        // ---- left: the list, a key picker, or the colour editor ----
        val leftScroll = ScrollView(activity)
        row.addView(leftScroll, LinearLayout.LayoutParams(dpi(262), MATCH))
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(left, FrameLayout.LayoutParams(MATCH, WRAP))
        when {
            adding != null -> addPicker(left)
            sel != null -> colourEditor(left)
            else -> colourList(left)
        }

        // ---- right: live preview, shortcuts ----
        val side = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(side, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(16) })
        val pv = makePreview(6f)
        pv.onPreviewTap = { g, s -> pickFromPreview(g, s) }
        pv.previewOutline = { g, s -> outlined(g, s) }
        pv.setPreviewState(sel == "hi", sel == "caps" && part == 0, (sel == "single" && single == "Set") || tapped == "Set")
        pv.background = rounded(0, 8f)
        pv.clipToOutline = true
        preview = pv
        side.addView(pv, lp(MATCH, dpi(125)))

        val t = tapped
        val s0 = sel
        if (t != null && s0 != null && s0 != "single" && KeyColours.groupOf(t) == s0) {
            side.addView(smallButton("Give ${KeyColours.nameOf(t)} its own colour", accent = true) {
                kc.singles.getOrPut(t) { kc.startFor(t) }
                sel = "single"; single = t; part = 0; tapped = null; render()
            }, lp(MATCH, dpi(36), top = 8))
        }
        side.addView(text(
            if (sel == null) "Tap a row, or a key in the picture. Keys listed under a group have their own colour; × puts them back to the group colour."
            else "Dashed outline = the keys this colour changes. Tap a key in the picture to jump to it.",
            11f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 8))

        val btns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        side.addView(btns, lp(MATCH, dpi(36), top = 8))
        val other = if (editDark) "Light" else "Dark"
        val mine = if (editDark) "Dark" else "Light"
        btns.addView(smallButton("Copy to $other") {
            cols[!editDark] = kc.copy(); render()
        }, LinearLayout.LayoutParams(0, MATCH, 1f))
        btns.addView(smallButton("Reset $mine") {
            cols[editDark] = KeyColours.defaults(editDark); sel = null; tapped = null; adding = null; render()
        }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(8) })
    }

    /** A keyboard drawn in the colours being edited; touches pick colours instead of typing. */
    private fun makePreview(border: Float) = KeyboardView(activity).apply {
        borderDp = border
        previewMode = true
        statusDot = 1
        theme = if (editDark) Theme.DARK else Theme.LIGHT
        colours = kc
    }

    private fun pickFromPreview(group: String, own: String?) {
        adding = null
        if (own != null && kc.singles.containsKey(own)) {
            sel = "single"; single = own; tapped = null
        } else {
            sel = group; tapped = own
        }
        part = 0
        root.post { render() }
    }

    /** Which keys get the dashed outline in the preview. */
    private fun outlined(group: String, own: String?): Boolean = when (val s = sel) {
        null -> false
        "single" -> own == single
        "hi" -> own == "Shift"
        "caps" -> own == "Caps"
        else -> group == s && (own == null || !kc.singles.containsKey(own)) &&
            !(own == "Set" && kc.singles.containsKey("Del"))
    }

    // ---- the list ----

    private fun colourList(left: LinearLayout) {
        slots.forEachIndexed { i, slot ->
            val bg: Int
            val fg: Int
            val sample: String
            when {
                slot.id == "caps" -> { bg = kc.pair("mod", "Caps")[0]; fg = kc["capsK"]; sample = "●" }
                !slot.two -> { bg = kc[slot.id]; fg = bg; sample = "" }
                else -> { bg = kc[slot.id + "K"]; fg = kc[slot.id + "L"]; sample = "Aa" }
            }
            left.addView(listRow(slot.name, slot.sub, bg, fg, sample) {
                sel = slot.id; part = 0; tapped = null; render()
            }, lp(MATCH, WRAP, top = if (i == 0) 0 else 6))
            if (slot.singles) {
                for ((id, cc) in kc.singles.entries.toList()) {
                    if (KeyColours.groupOf(id) != slot.id) continue
                    left.addView(singleRow(id, cc), lp(MATCH, dpi(36), top = 4).apply { leftMargin = dpi(18) })
                }
                left.addView(addRow(if (slot.id == "fkey") "Add a single function key" else "Add a single modifier key") {
                    adding = slot.id; render()
                }, lp(MATCH, dpi(34), top = 4).apply { leftMargin = dpi(18) })
            }
        }
    }

    private fun swatch(bg: Int, fg: Int, label: String, w: Int) = text(label, 12f, fg, bold = true).apply {
        gravity = Gravity.CENTER
        background = rounded(bg, 7f, c.line)
        layoutParams = LinearLayout.LayoutParams(dpi(w), dpi(28))
    }

    private fun listRow(name: String, sub: String, bg: Int, fg: Int, sample: String, click: () -> Unit): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dpi(44)
            setPadding(dpi(10), dpi(4), dpi(10), dpi(4))
            background = rounded(c.surface, 10f, c.line)
            isClickable = true
            contentDescription = name
            setOnClickListener { click() }
        }
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(name, 13f, c.text, bold = true))
        words.addView(text(sub, 11f, c.muted).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        row.addView(swatch(bg, fg, sample, 48))
        return row
    }

    private fun shortLabel(id: String) = when (id) { "Set" -> "Cog"; "Cursor" -> "Cur"; else -> id }

    private fun singleRow(id: String, cc: IntArray): View {
        val outer = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(4), 0, dpi(8), 0)
            background = rounded(c.surface, 9f, c.line)
            isClickable = true
            contentDescription = KeyColours.nameOf(id)
            setOnClickListener { sel = "single"; single = id; part = 0; tapped = null; render() }
        }
        outer.addView(row, LinearLayout.LayoutParams(0, MATCH, 1f))
        row.addView(swatch(cc[0], cc[1], shortLabel(id), 44))
        row.addView(text(KeyColours.nameOf(id), 12f, c.text).apply {
            setPadding(dpi(8), 0, 0, 0); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        outer.addView(text("×", 18f, c.muted).apply {
            gravity = Gravity.CENTER
            background = rounded(0, 9f, c.line)
            isClickable = true
            contentDescription = "Remove own colour for " + KeyColours.nameOf(id)
            setOnClickListener { kc.singles.remove(id); render() }
        }, LinearLayout.LayoutParams(dpi(36), MATCH).apply { leftMargin = dpi(6) })
        return outer
    }

    private fun addRow(label: String, click: () -> Unit) = text("+  $label", 12f, c.accent, bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dpi(10), 0, dpi(10), 0)
        background = GradientDrawable().apply {
            setColor(0); cornerRadius = dp(9f); setStroke(dpi(1), c.trackOff, dp(5f), dp(4f))
        }
        isClickable = true
        setOnClickListener { click() }
    }

    // ---- choosing a key to give its own colours ----

    private fun addPicker(left: LinearLayout) {
        val group = adding ?: return
        left.addView(editorHeader(if (group == "fkey") "Single function key" else "Single modifier key", null) {
            adding = null; render()
        })
        val ids = (if (group == "fkey") KeyColours.FKEYS else KeyColours.MKEYS).filter { !kc.singles.containsKey(it) }
        left.addView(text(
            if (ids.isEmpty()) "Every key in this group already has its own colour."
            else "Pick a key. It starts in its present colour; change it on the next screen.",
            12f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 6))
        var line: LinearLayout? = null
        ids.forEachIndexed { i, id ->
            if (i % 4 == 0) {
                val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                line = l
                left.addView(l, lp(MATCH, dpi(40), top = 6))
            }
            val startCol = kc.startFor(id)
            line!!.addView(text(KeyColours.shortOf(id), 12f, startCol[1], bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(startCol[0], 8f, c.line)
                isClickable = true
                contentDescription = KeyColours.nameOf(id)
                setOnClickListener {
                    kc.singles[id] = kc.startFor(id)
                    sel = "single"; single = id; part = 0; adding = null; tapped = null; render()
                }
            }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i % 4 != 0) leftMargin = dpi(6) })
        }
        val rem = ids.size % 4
        if (rem != 0) repeat(4 - rem) {
            line!!.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(6) })
        }
    }

    private fun editorHeader(title: String, sub: String?, back: () -> Unit): View {
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(36)
        }
        head.addView(text("‹", 22f, c.text, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(c.raised, 9f, c.line)
            isClickable = true
            contentDescription = "Back to the colour list"
            setOnClickListener { back() }
        }, LinearLayout.LayoutParams(dpi(36), dpi(36)))
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(8), 0, 0, 0) }
        head.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(title, 15f, c.text, bold = true))
        if (sub != null) words.addView(text(sub, 11f, c.muted).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        return head
    }

    // ---- the colour editor ----

    private fun colourEditor(left: LinearLayout) {
        val s = sel ?: return
        val isSingle = s == "single"
        val slot = slotOf(s)
        val title = if (isSingle) KeyColours.nameOf(single) else (slot?.name ?: s)
        val sub = when {
            isSingle && single == "Set" -> "Shown in place of Del while Ctrl is held"
            isSingle -> "Single key · overrides " + (if (KeyColours.groupOf(single) == "fkey") "Function keys" else "Modifier keys")
            else -> slot?.sub ?: ""
        }
        left.addView(editorHeader(title, sub) { sel = null; tapped = null; render() })

        // Key / Legend (or On / Off), a sample of the colour, and its hex code
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(top, lp(MATCH, dpi(36), top = 8))
        if (isTwo()) {
            val labels = slot?.labels ?: ("Key" to "Legend")
            top.addView(choice(listOf(labels.first, labels.second), curPart(), 13f) { i -> part = i; render() },
                LinearLayout.LayoutParams(0, MATCH, 1f))
        } else {
            top.addView(text("One colour", 12f, c.muted), LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        val chip = View(activity)
        top.addView(chip, LinearLayout.LayoutParams(dpi(28), dpi(28)).apply { leftMargin = dpi(8) })
        val hex = EditText(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(c.text)
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            gravity = Gravity.CENTER
            background = rounded(c.field, 9f, c.line)
            setPadding(dpi(4), 0, dpi(4), 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            contentDescription = "Hex colour"
        }
        top.addView(hex, LinearLayout.LayoutParams(dpi(92), MATCH).apply { leftMargin = dpi(8) })
        hex.addTextChangedListener(watcher { str ->
            if (updating) return@watcher
            val h = str.trim().removePrefix("#")
            if (h.length == 6) h.toLongOrNull(16)?.let { setCol((0xFF000000L or it).toInt()) }
        })
        liveHooks.add {
            val v = getCol(curPart())
            chip.background = rounded(v, 7f, c.line)
            if (!hex.hasFocus()) hex.setText(String.format("#%06X", v and 0xFFFFFF))
        }

        // Red, green and blue: a slider over its own colour range, and the number
        val names = listOf("Red", "Green", "Blue")
        for (ch in 0..2) {
            val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            left.addView(line, lp(MATCH, dpi(32), top = 6))
            line.addView(text(names[ch].substring(0, 1), 12f, c.muted, bold = true), LinearLayout.LayoutParams(dpi(14), WRAP))
            val track = FrameLayout(activity)
            line.addView(track, LinearLayout.LayoutParams(0, dpi(26), 1f).apply { leftMargin = dpi(4) })
            val bar = SeekBar(activity).apply {
                max = 255
                progressDrawable = ColorDrawable(0)          // the track's colour range shows through
                thumb = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFFFFFFF.toInt())
                    setStroke(dpi(2), 0xFF0E1116.toInt())
                    setSize(dpi(22), dpi(22))
                }
                splitTrack = false
                setPadding(dpi(12), 0, dpi(12), 0)
                contentDescription = names[ch]
            }
            track.addView(bar, FrameLayout.LayoutParams(MATCH, MATCH))
            val num = EditText(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(c.text)
                typeface = Typeface.MONOSPACE
                isSingleLine = true
                gravity = Gravity.CENTER
                background = rounded(c.field, 8f, c.line)
                setPadding(0, 0, 0, 0)
                inputType = InputType.TYPE_CLASS_NUMBER
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
                contentDescription = names[ch] + " value"
            }
            line.addView(num, LinearLayout.LayoutParams(dpi(48), dpi(30)).apply { leftMargin = dpi(8) })
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser || updating) return
                    setCol(withChannel(getCol(curPart()), ch, p))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            num.addTextChangedListener(watcher { str ->
                if (updating) return@watcher
                val v = str.trim().toIntOrNull() ?: return@watcher
                setCol(withChannel(getCol(curPart()), ch, v.coerceIn(0, 255)))
            })
            liveHooks.add {
                val v = getCol(curPart())
                val value = channel(v, ch)
                track.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(withChannel(v, ch, 0), withChannel(v, ch, 255))).apply {
                    cornerRadius = dp(13f); setStroke(dpi(1), c.line)
                }
                bar.progress = value
                if (!num.hasFocus()) num.setText(value.toString())
            }
        }

        // Quick colours
        val sws = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        left.addView(sws, lp(MATCH, dpi(24), top = 8))
        val swViews = ArrayList<Pair<View, Int>>()
        swatchColours.forEachIndexed { i, col ->
            val v = View(activity).apply {
                isClickable = true
                contentDescription = String.format("#%06X", col and 0xFFFFFF)
                setOnClickListener { setCol(col) }
            }
            sws.addView(v, LinearLayout.LayoutParams(dpi(22), dpi(22)).apply { if (i > 0) leftMargin = dpi(4) })
            swViews.add(v to col)
        }
        liveHooks.add {
            val cur = getCol(curPart())
            for ((v, col) in swViews) v.background = rounded(col, 6f, if (col == cur) c.text else c.line)
        }

        // Contrast check, and Reset (or Remove for a single key)
        val foot = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(foot, lp(MATCH, dpi(32), top = 8))
        val contrast = text("", 11f, c.muted)
        foot.addView(contrast, LinearLayout.LayoutParams(0, WRAP, 1f))
        foot.addView(smallButton(if (isSingle) "Remove single colour" else "Reset") {
            if (isSingle) {
                kc.singles.remove(single)
                sel = KeyColours.groupOf(single); tapped = single
            } else {
                val d = KeyColours.defaults(editDark)
                if (slot?.two == true) {
                    kc.base[s + "K"] = d[s + "K"]
                    kc.base[s + "L"] = d[s + "L"]
                } else {
                    kc.base[s] = d[s]
                }
            }
            render()
        }, LinearLayout.LayoutParams(WRAP, MATCH))
        liveHooks.add {
            if (isTwo()) {
                val isCaps = s == "caps"
                val r = if (isCaps) KeyColours.contrast(getCol(0), kc.pair("mod", "Caps")[0])
                        else KeyColours.contrast(getCol(0), getCol(1))
                val good = if (isCaps) 3.0 else 4.5
                val fair = if (isCaps) 2.0 else 3.0
                contrast.text = (if (isCaps) "On vs Caps key " else "Contrast ") + String.format("%.1f:1", r) +
                    when { r >= good -> " · clear"; r >= fair -> " · fair"; else -> " · hard to see" }
                contrast.setTextColor(if (r < fair) 0xFFF85149.toInt() else c.muted)
            } else {
                contrast.text = ""
            }
        }
        refreshLive()
    }

    private fun choice(options: List<String>, current: Int, sp: Float, picked: (Int) -> Unit): View {
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(c.segBg, 9f, c.line)
            setPadding(dpi(2), dpi(2), dpi(2), dpi(2))
        }
        options.forEachIndexed { i, name ->
            val on = i == current
            bar.addView(text(name, sp, if (on) c.accentText else c.segText, bold = on).apply {
                gravity = Gravity.CENTER
                background = if (on) rounded(c.accent, 7f) else null
                isClickable = true
                contentDescription = name
                setOnClickListener { picked(i) }
            }, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
        return bar
    }

    private fun smallButton(label: String, accent: Boolean = false, click: () -> Unit) = text(label, 12f, c.text, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dpi(12), 0, dpi(12), 0)
        background = rounded(if (accent) c.raised else 0, 9f, if (accent) c.accent else c.line)
        isClickable = true
        setOnClickListener { click() }
    }

    /** The whole screen as the keyboard, in the colours being edited. It does not type. */
    private fun showFullPreview() {
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val box = FrameLayout(activity)
        val kv = makePreview(Layout.BORDER_DP).apply {
            previewToggles = true
            onPreviewTap = { _, _ -> }
        }
        box.addView(kv, FrameLayout.LayoutParams(MATCH, MATCH))
        val pill = text("Preview · ${if (editDark) "Dark" else "Light"} keyboard · not typing · tap here or Back to close",
            12f, 0xFFFFFFFF.toInt(), bold = true).apply {
            background = rounded(0xB8000000.toInt(), 11f)
            setPadding(dpi(12), dpi(2), dpi(12), dpi(2))
            isClickable = true
            setOnClickListener { d.dismiss() }
        }
        box.addView(pill, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dpi(1) })
        d.setContentView(box)
        d.setOnShowListener { hideBarsFn?.invoke(d) }
        d.show()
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
        onSave(draft.copy(host = host, port = port, colLight = cols.getValue(false), colDark = cols.getValue(true)))
        dialog.dismiss()
    }
}
