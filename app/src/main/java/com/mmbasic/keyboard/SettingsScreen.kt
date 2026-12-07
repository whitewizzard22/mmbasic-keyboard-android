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
    // 0 Look, 1 Feel, 2 Connection. Settings opens on the tab last used.
    private val tabPrefs = activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    private var tab = tabPrefs.getInt("settingsTab3", 0).coerceIn(0, 2)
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
        listOf("Look", "Feel", "Connection").forEachIndexed { i, name ->
            val on = i == tab
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (on) rounded(c.raised, 10f) else null
                isClickable = true
                contentDescription = name
                setOnClickListener { tab = i; tabPrefs.edit().putInt("settingsTab3", i).apply(); render() }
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
        if (tab == 0) {
            // Look (the colours) has its own scrolling list, so it is not inside the page's scroller
            val area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            right.addView(area, lp(MATCH, 0, 1f))
            coloursTab(area)
        } else {
            val scroll = ScrollView(activity).apply { isFillViewport = true }
            right.addView(scroll, lp(MATCH, 0, 1f))
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
            if (tab == 1) feelTab(body) else connectionTab(body)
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

    // ---------------- Feel ----------------

    private fun feelTab(body: LinearLayout) {
        section(body, "Feel")
        body.addView(switchRow("Vibrate", "Buzz on each key press", draft.vibrate) {
            draft = draft.copy(vibrate = it); root.post { render() }
        }, lp(MATCH, WRAP, top = 8))
        if (draft.vibrate) body.addView(intensityBox(), lp(MATCH, WRAP, top = 8))
        section(body, "Key repeat", top = 18)
        body.addView(segmented("Repeat Delay", "ms before repeating", delays, draft.repeatDelay) {
            draft = draft.copy(repeatDelay = it); render()
        }, lp(MATCH, WRAP, top = 10))
        body.addView(segmented("Repeat Rate", "repeats per second", rates, draft.repeatRate) {
            draft = draft.copy(repeatRate = it); render()
        }, lp(MATCH, WRAP, top = 12))
        body.addView(text("Hold a key and it repeats after the delay, at the rate, like a PC keyboard. Shift, Sym, Ctrl, Cursor and Caps don't repeat.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))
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
    // A list of colour groups, with keys that have their own colours listed under their
    // group (keys sharing the same colours on one row). Keys can be picked several at a
    // time. A Normal / Sym / Ctrl switch: on Sym and Ctrl only legend colours change.
    // An editor with R, G and B sliders, a small live preview and a full-size preview.
    // Light and Dark keyboards each have their own colours.

    private class Slot(
        val id: String, val name: String, val sub: String,
        val two: Boolean = true, val singles: Boolean = false,
        val labels: Pair<String, String> = "Key" to "Legend",
    )

    private val slots = listOf(
        Slot("outside", "Outside border", "Around the keyboard", two = false),
        Slot("panel", "Keyboard panel", "Behind the keys", two = false),
        Slot("fkey", "Function keys", "F1–F12", singles = true),
        Slot("num", "Number keys", "1–0", singles = true),
        Slot("alpha", "Letter keys", "a–z", singles = true),
        Slot("mod", "Modifier keys", "Esc, Backspace, Del, Shift, Caps, Ctrl, Cursor, Sym", singles = true),
        Slot("cur", "Cursor keys", "The 10 keys on the Cursor screen", singles = true),
        Slot("enter", "Enter", "The tall key"),
        Slot("space", "Space bar", "The long key"),
        Slot("hi", "Held key", "Highlight while a modifier is held"),
        Slot("caps", "Caps Lock light", "The dot on the Caps key", labels = "On" to "Off"),
    )

    /** The groups whose legends change on each layer. */
    private val layerGroupIds = listOf("fkey", "num", "alpha", "mod", "enter", "space").let { mapOf("sym" to it, "ctrl" to it) }
    /** A group's name, including Enter and Space bar (which have no single keys). */
    private fun groupTitle(g: String) = groupNames[g] ?: slots.firstOrNull { it.id == g }?.name ?: g
    private val groupNames = mapOf("fkey" to "Function keys", "num" to "Number keys", "alpha" to "Letter keys",
        "mod" to "Modifier keys", "cur" to "Cursor keys")
    private val quickPicks = mapOf(
        "fkey" to listOf("F1–F4" to listOf("F1", "F2", "F3", "F4"), "F5–F8" to listOf("F5", "F6", "F7", "F8"),
            "F9–F12" to listOf("F9", "F10", "F11", "F12")),
        "num" to listOf("Even" to listOf("d2", "d4", "d6", "d8", "d0"), "Odd" to listOf("d1", "d3", "d5", "d7", "d9")),
        "alpha" to listOf("Vowels" to listOf("la", "le", "li", "lo", "lu")),
        "mod" to listOf("Esc Bksp Del" to listOf("Esc", "Bksp", "Del")),
        "cur" to listOf("Arrows" to listOf("Left", "Up", "Down", "Right"), "Page keys" to listOf("Home", "End", "PgUp", "PgDn"),
            "Tab keys" to listOf("Tab", "STab")),
    )

    private val cols = hashMapOf(false to start.colLight.copy(), true to start.colDark.copy())
    private var editDark = start.dark          // which keyboard's colours are being edited
    private var layer = "n"                    // "n" normal, "sym" or "ctrl"
    private var selGroup: String? = null       // a group being edited...
    private var selIds: List<String>? = null   // ...or keys with their own colours, edited together
    private var part = 0                       // 0 = key (or light on), 1 = legend (or light off)
    private var adding: String? = null         // the group whose keys are being picked
    private val picked = ArrayList<String>()
    private var tapped: String? = null         // a key tapped in the preview
    private var preview: KeyboardView? = null
    private var updating = false
    private val liveHooks = ArrayList<() -> Unit>()
    private val kc: KeyColours get() = cols.getValue(editDark)

    private val swatchColours = listOf(
        0xFFFFFFFF.toInt(), 0xFFD1D5DB.toInt(), 0xFF6B7280.toInt(), 0xFF2B323D.toInt(), 0xFF000000.toInt(),
        0xFFD93A3F.toInt(), 0xFFF2A93B.toInt(), 0xFF2EA043.toInt(), 0xFF2563EB.toInt(), 0xFF8B5CF6.toInt())

    private fun lname(): String? = if (layer == "n") null else layer
    private fun keyLabel(id: String) = KeyColours.labelOf(id, lname())
    private fun hasSel() = selGroup != null || selIds != null
    private fun clearSel() { selGroup = null; selIds = null; tapped = null }
    private fun layerName() = if (layer == "sym") "Sym" else "Ctrl"

    private fun isOwn(id: String): Boolean =
        if (layer == "n") kc.singles.containsKey(id) else kc.layerSingles[layer]?.containsKey(id) == true

    /** The key and legend colours of a key on the layer being edited. */
    private fun legendOf(group: String, id: String?) = kc.legendOn(lname(), group, id, kc.pair(group, id)[1])
    private fun keyOf(group: String, id: String?) = kc.keyOn(lname(), group, id, kc.pair(group, id)[0])

    /** Keys of a group with their own colours, grouped by identical colours, in keyboard order. */
    private fun ownSets(g: String): List<List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (id in KeyColours.keysOf(g)) {
            if (!isOwn(id)) continue
            val key = "${keyOf(g, id)}|${legendOf(g, id)}"
            out.getOrPut(key) { ArrayList() }.add(id)
        }
        return out.values.toList()
    }

    private fun sameColourSet(id: String): List<String> = ownSets(KeyColours.groupOf(id)).firstOrNull { id in it } ?: listOf(id)

    private fun onCursorScreen(): Boolean =
        adding == "cur" || selGroup == "cur" || (selIds?.firstOrNull()?.let { KeyColours.groupOf(it) == "cur" } == true)

    private fun curPart(): Int = when {
        selGroup == "outside" || selGroup == "panel" -> 0
        else -> part
    }

    /** The colour being edited: p = 0 key / light on, 1 legend / light off. */
    private fun getCol(p: Int): Int {
        val g = selGroup
        val ids = selIds
        if (layer != "n") {
            if (g != null) {
                val own = kc.layerGroups[layer]?.get(g)?.get(p) ?: 0
                return if (own != 0) own else kc[g + (if (p == 0) "K" else "L")]
            }
            if (ids != null) {
                val gi = KeyColours.groupOf(ids[0])
                return if (p == 0) keyOf(gi, ids[0]) else legendOf(gi, ids[0])
            }
            return 0
        }
        if (g != null) {
            return if (g == "outside" || g == "panel") kc[g] else kc[g + (if (p == 0) "K" else "L")]
        }
        if (ids != null) return kc.pair(KeyColours.groupOf(ids[0]), ids[0])[p]
        return 0
    }

    private fun setCol(v: Int) {
        val g = selGroup
        val ids = selIds
        val p = curPart()
        if (layer != "n") {
            if (g != null) {
                kc.layerGroups.getOrPut(layer) { HashMap() }.getOrPut(g) { IntArray(2) }[p] = v
            } else if (ids != null) {
                val m = kc.layerSingles.getOrPut(layer) { LinkedHashMap() }
                for (id in ids) {
                    val gi = KeyColours.groupOf(id)
                    m.getOrPut(id) { intArrayOf(keyOf(gi, id), legendOf(gi, id)) }[p] = v
                }
            }
        } else if (g != null) {
            if (g == "outside" || g == "panel") {
                kc.base[g] = v
            } else {
                kc.base[g + (if (p == 0) "K" else "L")] = v
            }
        } else if (ids != null) {
            for (id in ids) {
                val a = kc.singles.getOrPut(id) { kc.startFor(id) }
                a[p] = v
            }
        }
        refreshLive()
    }

    /** Give keys their own colours (on Sym / Ctrl: for that layer), starting from the first one's. */
    private fun makeOwn(ids: List<String>) {
        if (ids.isEmpty()) return
        val g = KeyColours.groupOf(ids[0])
        if (layer != "n") {
            val k = keyOf(g, ids[0])
            val l = legendOf(g, ids[0])
            val m = kc.layerSingles.getOrPut(layer) { LinkedHashMap() }
            for (id in ids) m[id] = intArrayOf(k, l)
        } else {
            val c = kc.pair(g, ids[0]).clone()
            for (id in ids) kc.singles[id] = c.clone()
        }
        selGroup = null; selIds = ids; adding = null; picked.clear(); tapped = null
        part = 0
        render()
    }

    private fun resetSel() {
        val g = selGroup
        val ids = selIds
        if (layer != "n") {
            if (g != null) {
                kc.layerGroups[layer]?.remove(g)
            } else if (ids != null) {
                for (id in ids) kc.layerSingles[layer]?.remove(id)
                selIds = null; selGroup = KeyColours.groupOf(ids[0])
            }
        } else if (g != null) {
            val d = KeyColours.defaults(editDark)
            if (g == "outside" || g == "panel") {
                kc.base[g] = d[g]
            } else {
                kc.base[g + "K"] = d[g + "K"]
                kc.base[g + "L"] = d[g + "L"]
            }
        } else if (ids != null) {
            for (id in ids) kc.singles.remove(id)
            selIds = null; selGroup = KeyColours.groupOf(ids[0])
        }
        render()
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

        // ---- top: which keyboard, which layer, and the full-size preview ----
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        area.addView(head, lp(MATCH, dpi(36)))
        // Light or Dark follows Android; this only picks which keyboard's colours to edit
        head.addView(choice(listOf("Light", "Dark"), if (editDark) 1 else 0, 12f) { i ->
            editDark = i == 1; adding = null; picked.clear(); clearSel(); render()
        }, LinearLayout.LayoutParams(dpi(130), MATCH))
        head.addView(choice(listOf("Normal", "Sym", "Ctrl"), listOf("n", "sym", "ctrl").indexOf(layer), 12f) { i ->
            layer = listOf("n", "sym", "ctrl")[i]; adding = null; picked.clear(); clearSel(); render()
        }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(8) })
        head.addView(smallButton("Full size") { showFullPreview() }, LinearLayout.LayoutParams(WRAP, MATCH).apply { leftMargin = dpi(8) })

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(row, lp(MATCH, 0, 1f, top = 8))

        // ---- left: the list, the key picker, or the colour editor ----
        val leftScroll = ScrollView(activity)
        row.addView(leftScroll, LinearLayout.LayoutParams(dpi(268), MATCH))
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(left, FrameLayout.LayoutParams(MATCH, WRAP))
        when {
            adding != null -> keyPicker(left)
            hasSel() -> colourEditor(left)
            else -> colourList(left)
        }

        // ---- right: live preview and shortcuts ----
        val side = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(side, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(14) })
        val pv = makePreview(6f)
        pv.onPreviewTap = { g, s -> pickFromPreview(g, s) }
        pv.previewOutline = { g, s -> outlined(g, s) }
        pv.previewTicked = { _, s -> adding != null && s != null && s in picked }
        pv.setPreviewState(
            shift = layer == "n" && selGroup == "hi",
            capsOn = layer == "n" && selGroup == "caps" && part == 0,
            ctrl = layer == "ctrl",
            sym = layer == "sym",
            cursor = onCursorScreen())
        pv.background = rounded(0, 8f)
        pv.clipToOutline = true
        preview = pv
        side.addView(pv, lp(MATCH, dpi(125)))

        val a = adding
        if (a != null) {
            // quick picks, two to a row, then Clear
            val picks = ArrayList<Pair<String, () -> Unit>>()
            for (qp in quickPicks[a] ?: emptyList()) {
                val keys = qp.second
                picks.add(qp.first to { picked.clear(); picked.addAll(keys); render() })
            }
            picks.add("Clear" to { picked.clear(); render() })
            var line: LinearLayout? = null
            picks.forEachIndexed { i, pk ->
                if (i % 2 == 0) {
                    val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    line = l
                    side.addView(l, lp(MATCH, dpi(32), top = 6))
                }
                line!!.addView(smallButton(pk.first) { pk.second() },
                    LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i % 2 == 1) leftMargin = dpi(6) })
            }
            if (picks.size % 2 == 1) line!!.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(6) })
            val n = picked.size
            side.addView(text(if (n == 0) "Tick some keys first" else "Colour $n " + (if (n == 1) "key" else "keys"), 13f,
                if (n > 0) c.accentText else c.muted, bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(if (n > 0) c.accent else c.trackOff, 9f)
                isClickable = true
                setOnClickListener { if (picked.isNotEmpty()) makeOwn(KeyColours.keysOf(a).filter { it in picked }) }
            }, lp(MATCH, dpi(36), top = 8))
        } else {
            val t = tapped
            val sg = selGroup
            val si = selIds
            if (t != null && sg != null && KeyColours.groupOf(t) == sg) {
                side.addView(smallButton("Give ${keyLabel(t)} its own " + (if (layer == "n") "colour" else "${layerName()} colours"), accent = true) {
                    makeOwn(listOf(t))
                }, lp(MATCH, dpi(34), top = 8))
            } else if (t != null && si != null && si.size > 1 && t in si) {
                side.addView(smallButton("Edit just ${keyLabel(t)}", accent = true) {
                    selIds = listOf(t); render()
                }, lp(MATCH, dpi(34), top = 8))
            }
            side.addView(text(
                when {
                    hasSel() -> "Dashed outline = the keys this colour changes. Tap a key in the picture to jump to it."
                    layer == "n" -> "Light or Dark follows Android; the switch above picks which to edit. Keys that share their own colour are listed together; × puts them back."
                    else -> "Only legend colours change on this layer. Tap a key in the picture to pick it."
                }, 11f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 8))
            if (layer == "n") {
                val btns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                side.addView(btns, lp(MATCH, dpi(34), top = 8))
                val other = if (editDark) "Light" else "Dark"
                val mine = if (editDark) "Dark" else "Light"
                btns.addView(smallButton("Copy to $other") {
                    cols[!editDark] = kc.copy(); render()
                }, LinearLayout.LayoutParams(0, MATCH, 1f))
                btns.addView(smallButton("Reset $mine") {
                    cols[editDark] = KeyColours.defaults(editDark); clearSel(); render()
                }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(8) })
            }
        }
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
        val a = adding
        if (a != null) {
            if (group == a && own != null) {
                if (own in picked) picked.remove(own) else picked.add(own)
                root.post { render() }
            }
            return
        }
        if (group == "outside" || group == "panel") {
            if (layer == "n") { selIds = null; selGroup = group; tapped = null; part = 0; root.post { render() } }
            return
        }
        if (layer != "n" && group !in layerGroupIds.getValue(layer)) return
        val hasSingles = group in groupNames
        if (own != null && hasSingles && isOwn(own)) {
            selGroup = null; selIds = sameColourSet(own); tapped = own
        } else {
            selIds = null; selGroup = group; tapped = if (hasSingles) own else null
        }
        part = 0
        root.post { render() }
    }

    /** Which keys get the dashed outline in the preview. */
    private fun outlined(group: String, own: String?): Boolean {
        if (adding != null) return false
        selIds?.let { return own != null && own in it }
        val g = selGroup ?: return false
        return when (g) {
            "outside", "panel" -> group == g
            "hi" -> own == "Shift"
            "caps" -> own == "Caps"
            else -> group == g && (own == null || !isOwn(own))
        }
    }

    // ---- the list ----

    private fun colourList(left: LinearLayout) {
        var first = true
        fun topGap(): Int { val g = if (first) 0 else 6; first = false; return g }
        if (layer == "n") {
            for (slot in slots) {
                val bg: Int
                val fg: Int
                val sample: String
                when {
                    slot.id == "caps" -> { bg = kc.pair("mod", "Caps")[0]; fg = kc["capsK"]; sample = "●" }
                    !slot.two -> { bg = kc[slot.id]; fg = bg; sample = "" }
                    else -> { bg = kc[slot.id + "K"]; fg = kc[slot.id + "L"]; sample = "Aa" }
                }
                left.addView(listRow(slot.name, slot.sub, bg, fg, sample) {
                    selGroup = slot.id; selIds = null; part = 0; tapped = null; render()
                }, lp(MATCH, WRAP, top = topGap()))
                if (slot.singles) singleRows(left, slot.id)
            }
        } else {
            left.addView(text("Legends while ${layerName()} is held. Key colours stay as in Normal.", 12f, c.muted).apply {
                setLineSpacing(0f, 1.15f)
            }, lp(MATCH, WRAP, top = topGap()))
            if (layer == "sym") {
                val action = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dpi(10), dpi(6), dpi(10), dpi(6))
                    background = rounded(c.raised, 10f, c.accent)
                    isClickable = true
                    contentDescription = "Colour Sym legends by type"
                    setOnClickListener { kc.applyTypes(editDark); render() }
                }
                action.addView(text("Colour Sym legends by type", 13f, c.text, bold = true))
                action.addView(text("Brackets · Maths · Punctuation · Other", 11f, c.muted))
                left.addView(action, lp(MATCH, WRAP, top = topGap()))
            }
            for (g in layerGroupIds.getValue(layer)) {
                val own = kc.layerGroups[layer]?.get(g)
                val ownKey = own != null && own[0] != 0
                val ownLegend = own != null && own[1] != 0
                val keys = KeyColours.keysOf(g)
                val sub = when {
                    ownKey && ownLegend -> "Own key and legend colours"
                    ownKey -> "Own key colour"
                    ownLegend -> "Own legend colour"
                    g == "mod" && layer == "ctrl" -> "Same as Normal · Del shows as the Settings cog"
                    else -> "Same as Normal"
                }
                left.addView(listRow(groupTitle(g), sub, getGroupOn(g, 0), getGroupOn(g, 1),
                    if (g == "mod" || keys.size < 2) "Aa" else keyLabel(keys[0]) + keyLabel(keys[1])) {
                    selGroup = g; selIds = null; part = 0; tapped = null; render()
                }, lp(MATCH, WRAP, top = topGap()))
                if (keys.isNotEmpty()) singleRows(left, g)
            }
        }
    }

    /** A group's key (0) or legend (1) colour on the layer being edited. */
    private fun getGroupOn(g: String, p: Int): Int {
        val own = kc.layerGroups[layer]?.get(g)?.get(p) ?: 0
        return if (own != 0) own else kc[g + (if (p == 0) "K" else "L")]
    }

    /** The keys of a group with their own colours (sharing colours = one row), then "Pick keys". */
    private fun singleRows(left: LinearLayout, g: String) {
        for (ids in ownSets(g)) {
            left.addView(singleRow(ids, keyOf(g, ids[0]), legendOf(g, ids[0])), lp(MATCH, dpi(36), top = 4).apply { leftMargin = dpi(18) })
        }
        left.addView(addRow(if (layer == "n") "Pick keys for their own colour" else "Pick keys for their own ${layerName()} colours") {
            adding = g; picked.clear(); clearSel(); render()
        }, lp(MATCH, dpi(34), top = 4).apply { leftMargin = dpi(18) })
    }

    private fun swatch(bg: Int, fg: Int, label: String, w: Int) = text(label, 12f, fg, bold = true).apply {
        gravity = Gravity.CENTER
        background = rounded(bg, 7f, c.line)
        isSingleLine = true
        setPadding(dpi(4), 0, dpi(4), 0)
        minWidth = dpi(w)
        layoutParams = LinearLayout.LayoutParams(WRAP, dpi(28))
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

    private fun singleRow(ids: List<String>, bg: Int, fg: Int): View {
        val names = ids.joinToString(" ") { keyLabel(it) }
        val outer = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(4), 0, dpi(8), 0)
            background = rounded(c.surface, 9f, c.line)
            isClickable = true
            contentDescription = names
            setOnClickListener { selGroup = null; selIds = ids; part = 0; tapped = null; render() }
        }
        outer.addView(row, LinearLayout.LayoutParams(0, MATCH, 1f))
        row.addView(swatch(bg, fg, keyLabel(ids[0]) + (if (ids.size > 1) "…" else ""), 40))
        row.addView(text(if (ids.size == 1 && layer == "n") KeyColours.nameOf(ids[0]) else names, 12f, c.text, bold = true).apply {
            setPadding(dpi(8), 0, dpi(4), 0); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (ids.size > 1) row.addView(text("${ids.size} keys", 10f, c.muted))
        outer.addView(text("×", 18f, c.muted).apply {
            gravity = Gravity.CENTER
            background = rounded(0, 9f, c.line)
            isClickable = true
            contentDescription = "Put $names back to the group colour"
            setOnClickListener {
                if (layer == "n") { for (id in ids) kc.singles.remove(id) }
                else { for (id in ids) kc.layerSingles[layer]?.remove(id) }
                render()
            }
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

    // ---- picking keys, several at a time ----

    private fun keyPicker(left: LinearLayout) {
        val g = adding ?: return
        left.addView(editorHeader("Pick " + groupTitle(g).lowercase() + (if (layer == "n") "" else " · ${layerName()}"), null) {
            adding = null; picked.clear(); render()
        })
        val ids = KeyColours.keysOf(g)
        val perRow = when (g) { "alpha" -> 7; "mod" -> 3; else -> 5 }
        var line: LinearLayout? = null
        ids.forEachIndexed { i, id ->
            if (i % perRow == 0) {
                val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                line = l
                left.addView(l, lp(MATCH, dpi(36), top = 6))
            }
            val cc = intArrayOf(keyOf(g, id), legendOf(g, id))
            val on = id in picked
            val cell = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    setColor(cc[0]); cornerRadius = dp(8f)
                    setStroke(dpi(if (on) 3 else 1), if (on) c.accent else c.line)
                }
                isClickable = true
                contentDescription = KeyColours.nameOf(id) + (if (on) ", picked" else "")
                setOnClickListener { if (id in picked) picked.remove(id) else picked.add(id); render() }
            }
            val lab = keyLabel(id)
            cell.addView(text(lab, if (lab.length > 4) 10f else 13f, legendOf(g, id), bold = true).apply {
                gravity = Gravity.CENTER; isSingleLine = true
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            if (isOwn(id)) {
                cell.addView(View(activity).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.accent) }
                }, FrameLayout.LayoutParams(dpi(6), dpi(6), Gravity.TOP or Gravity.END).apply { topMargin = dpi(4); rightMargin = dpi(4) })
            }
            line!!.addView(cell, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i % perRow != 0) leftMargin = dpi(5) })
        }
        val rem = ids.size % perRow
        if (rem != 0) repeat(perRow - rem) {
            line!!.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(5) })
        }
        left.addView(text("Tick keys here or in the picture, or use a quick pick, then colour them in one go. " +
            "An orange dot = already has its own colour.", 11f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 8))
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
        words.addView(text(title, 14f, c.text, bold = true).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (sub != null) words.addView(text(sub, 11f, c.muted).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        return head
    }

    // ---- the colour editor ----

    private fun colourEditor(left: LinearLayout) {
        val g = selGroup
        val ids = selIds
        val slot = slots.firstOrNull { it.id == g }
        val title: String
        val sub: String
        if (ids != null) {
            val names = ids.joinToString(" ") { keyLabel(it) }
            title = when {
                ids.size > 1 -> "${ids.size} keys: $names"
                layer == "n" -> KeyColours.nameOf(ids[0])
                else -> "$names legend"
            }
            sub = (if (layer == "n") "Own colours · " else "Own ${layerName()} colours · ") + groupNames.getValue(KeyColours.groupOf(ids[0]))
        } else {
            val gg = g ?: return
            title = if (layer == "n") (slot?.name ?: gg) else groupTitle(gg) + " · ${layerName()}"
            sub = if (layer == "n") (slot?.sub ?: "") else "${layerName()} colours for the whole group"
        }
        left.addView(editorHeader(title, sub) { clearSel(); render() })

        // On Sym / Ctrl a whole group's key or legend colour can simply follow Normal
        var showRgb = true
        var choiceShown = false
        if (layer != "n" && g != null) {
            left.addView(choice(listOf("Key", "Legend"), curPart(), 13f) { i -> part = i; render() }, lp(MATCH, dpi(36), top = 8))
            choiceShown = true
            val p = curPart()
            val same = (kc.layerGroups[layer]?.get(g)?.get(p) ?: 0) == 0
            showRgb = !same
            left.addView(switchRow("Same as Normal", if (p == 0) "Uses the group's normal key colour" else "Uses the group's normal legend colour", same) { on ->
                val arr = kc.layerGroups.getOrPut(layer) { HashMap() }.getOrPut(g) { IntArray(2) }
                arr[p] = if (on) 0 else kc[g + (if (p == 0) "K" else "L")]
                if (arr[0] == 0 && arr[1] == 0) kc.layerGroups[layer]?.remove(g)
                root.post { render() }
            }, lp(MATCH, WRAP, top = 6))
        }
        val two = !choiceShown && (ids != null || slot?.two == true)

        if (showRgb) {
            // Key / Legend (or On / Off), a sample of the colour, and its hex code
            val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            left.addView(top, lp(MATCH, dpi(36), top = 8))
            if (two) {
                val labels = slot?.labels ?: ("Key" to "Legend")
                top.addView(choice(listOf(labels.first, labels.second), curPart(), 13f) { i -> part = i; render() },
                    LinearLayout.LayoutParams(0, MATCH, 1f))
            } else {
                top.addView(text(if (choiceShown) (if (curPart() == 0) "Key colour" else "Legend colour") else "One colour", 12f, c.muted), LinearLayout.LayoutParams(0, WRAP, 1f))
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
        }

        // Contrast check, and Reset (or back to the group colour for keys with their own)
        val foot = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(foot, lp(MATCH, dpi(32), top = 8))
        val contrast = text("", 11f, c.muted)
        foot.addView(contrast, LinearLayout.LayoutParams(0, WRAP, 1f))
        val resetLabel = when {
            ids != null -> if (layer == "n") "Back to group colour" else "Back to group legend"
            layer == "n" -> "Reset"
            else -> ""
        }
        if (resetLabel.isNotEmpty()) foot.addView(smallButton(resetLabel) { resetSel() }, LinearLayout.LayoutParams(WRAP, MATCH))
        liveHooks.add {
            if (g == "outside" || g == "panel") {
                contrast.text = ""
            } else {
                val isCaps = g == "caps" && layer == "n"
                val r = when {
                    isCaps -> KeyColours.contrast(getCol(0), kc.pair("mod", "Caps")[0])
                    else -> KeyColours.contrast(getCol(0), getCol(1))
                }
                val good = if (isCaps) 3.0 else 4.5
                val fair = if (isCaps) 2.0 else 3.0
                contrast.text = (if (isCaps) "On vs Caps key " else "Contrast ") + String.format("%.1f:1", r) +
                    when { r >= good -> " · clear"; r >= fair -> " · fair"; else -> " · hard to see" }
                contrast.setTextColor(if (r < fair) 0xFFF85149.toInt() else c.muted)
            }
        }
        refreshLive()
    }

    private fun choice(options: List<String>, current: Int, sp: Float, onPick: (Int) -> Unit): View {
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
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
        return bar
    }

    private fun smallButton(label: String, accent: Boolean = false, click: () -> Unit) = text(label, 12f, c.text, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dpi(10), 0, dpi(10), 0)
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        background = rounded(if (accent) c.raised else 0, 9f, if (accent) c.accent else c.line)
        isClickable = true
        setOnClickListener { click() }
    }

    /**
     * The whole screen as a fully working keyboard in the colours being edited, starting on Normal:
     * modifiers, Caps, the Cursor screen, key repeat and vibration all work (using the settings as they
     * are now, saved or not), but nothing is sent, and Ctrl + Del does not open Settings.
     */
    private fun showFullPreview() {
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val box = FrameLayout(activity)
        val kv = KeyboardView(activity).apply {
            theme = if (editDark) Theme.DARK else Theme.LIGHT
            colours = kc
            statusDot = 1
            haptics = draft.vibrate
            hapticStrength = draft.intensity
            repeatDelayMs = draft.repeatDelay.toLong()
            repeatRate = draft.repeatRate
            onSend = null                // typing goes nowhere
            onOpenSettings = null        // so Ctrl + Del does nothing here
            canRepeat = { true }
        }
        box.addView(kv, FrameLayout.LayoutParams(MATCH, MATCH))
        val what = (if (editDark) "Dark" else "Light") + " keyboard"
        val pill = text("Preview · $what · not typing · tap here or Back to close",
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
