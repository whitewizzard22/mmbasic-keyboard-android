package com.mmbasic.keyboard

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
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
    val dark: Boolean,                 // Android is in dark mode
    val profiles: List<Profile>,       // the keyboards: the two built-in ones first, then the user's own
    val liveLight: String,             // id of the keyboard used while Android is light
    val liveDark: String,              // and while it is dark
    val layout: String = "QWERTY",     // letter layout for every keyboard: QWERTY, QWERTZ or AZERTY (3.17)
    val feel: Feel = Feel(),           // Look & Feel, for every keyboard (3.20)
    val bt: Boolean = false,           // link to the dongle: false Wi-Fi, true Bluetooth (3.29, options only so far)
    val pairCode: String = "",         // the dongle's Bluetooth pair code (3.29)
) {
    /** The keyboard in use now. */
    fun live(): Profile = profiles.firstOrNull { it.id == (if (dark) liveDark else liveLight) }
        ?: if (dark) ProfileStore.defaultDark() else ProfileStore.defaultLight()
}

/** What the Wi-Fi tab's status panel shows; read again every few hundred ms. */
class LinkStatus(val state: Int, val reason: String, val waiting: Int, val lastSent: String)

/**
 * Settings (3.20). A narrow list of sections down the left; the picked section fills the rest, with Undo, Try it and
 * Done at the top right. Sections: Colours · LOOK & FEEL: Vibrate, Delay / Repeat, Letter layout, Legends,
 * Modifier keys, Ctrl keys · DONGLE: Connection.
 * Every change is saved straight away (no Cancel / Save); Undo steps back through the changes.
 * Colours: a Light list and a Dark list side by side; tap one to pick it, then the bar of buttons underneath acts on
 * it (Make live, Edit colours, Copy, Rename, To Light / To Dark, Delete). Edit colours opens the colour editor
 * (full screen, with a colour-square box). A keyboard is just its colours; Look & Feel is for every keyboard.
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
    private val tabPrefs = activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    // 0 the sections, 2 the colour editor of one keyboard
    private var page = 0
    /** The section showing (Settings opens on the one last used). */
    private var sec = tabPrefs.getString("settingsSection", "colours")?.takeIf { it in SECTIONS } ?: "colours"
    /** Look & Feel, for every keyboard (3.20). */
    private var feel = start.feel
    private var hideBarsFn: ((Dialog) -> Unit)? = null
    private val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    private val root = FrameLayout(activity)
    private val ticker = Handler(Looper.getMainLooper())

    // live status views (only while the Wi-Fi tab is showing)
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
    private val RED = 0xFFF85149.toInt()

    private val delays = listOf(250, 400, 500, 750, 1000)
    private val rates = listOf(10, 15, 20, 30, 40)

    /** A full-screen box covers everything, the camera cut-out edge included, so nothing behind shows (3.23). */
    private fun coverScreen(d: Dialog) {
        val w = d.window ?: return
        w.setLayout(MATCH, MATCH)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val a = w.attributes
            a.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            w.attributes = a
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false)
    }

    /**
     * Android switched between light and dark while Settings is open (3.30): follow it here too. The lists
     * show the new mode's keyboard in use, and the pick moves to it, except in the colour editor, which
     * keeps the keyboard being edited. Open boxes (Try it, typing, colours) take the new mode when closed.
     */
    fun systemDarkChanged(dark: Boolean) {
        if (dark == draft.dark) return
        draft = draft.copy(dark = dark)
        if (page != 2) selId = liveId(dark)
        render()
    }

    fun show(hideBars: (Dialog) -> Unit) {
        hideBarsFn = hideBars
        dialog.setContentView(root)
        // When the on-screen keyboard opens, slide the screen up rather than shrinking it
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        // Re-fit whenever the screen size changes (e.g. rotation)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) fitToScreen()
        }
        dialog.setOnDismissListener {
            applyAddress()
            ticker.removeCallbacksAndMessages(null)
            onSave(current())                    // make sure the last change is saved
            onClosed()
        }
        dialog.setOnShowListener { hideBars(dialog) }
        coverScreen(dialog)
        // Back in the editor goes back to the list of keyboards; elsewhere it closes Settings
        dialog.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_BACK && page == 2) {
                if (ev.action == KeyEvent.ACTION_UP) backToList()
                true
            } else false
        }
        render()
        dialog.show()
        tick()
    }

    // ---------------- saving and undo ----------------

    private var appliedHost = start.host
    private var appliedPort = start.port

    private fun current() = draft.copy(host = appliedHost, port = appliedPort,
        profiles = profs.map { it.copy() }, liveLight = liveLight, liveDark = liveDark, feel = feel)

    private val saver = Runnable { onSave(current()) }

    /** Save soon (changes come in quick bursts while a slider is dragged). */
    private fun commit() {
        ticker.removeCallbacks(saver)
        ticker.postDelayed(saver, 350)
    }

    /** The Dongle IP and Port take effect when typing is finished (Done, leaving the field, or closing). */
    private fun applyAddress() {
        appliedHost = draft.host.trim().ifEmpty { "192.168.4.1" }
        appliedPort = draft.port.takeIf { it in 1..65535 } ?: 5000
        commit()
    }

    private class Snap(val profs: List<Profile>, val liveLight: String, val liveDark: String, val feel: Feel, val layout: String)
    private val undoStack = ArrayList<Snap>()
    private var cpKey: String? = null
    private var cpTime = 0L

    /**
     * Remember how things are, before a change, so Undo can go back to it. Changes with the same key made close
     * together (dragging a slider) count as one.
     */
    private fun checkpoint(key: String? = null) {
        val now = SystemClock.uptimeMillis()
        if (key != null && key == cpKey && now - cpTime < 2000) { cpTime = now; return }
        cpKey = key; cpTime = now
        undoStack.add(Snap(profs.map { it.copy() }, liveLight, liveDark, feel, draft.layout))
        if (undoStack.size > 60) undoStack.removeAt(0)
        for (v in undoViews) styleUndo(v)
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        val s = undoStack.removeAt(undoStack.size - 1)
        profs.clear(); profs.addAll(s.profs)
        liveLight = s.liveLight; liveDark = s.liveDark
        feel = s.feel
        draft = draft.copy(layout = s.layout)
        LetterLayout.current = s.layout
        cpKey = null
        hideSnack()
        if (profs.none { it.id == selId }) selId = liveId()
        if (page == 2 && (profs.none { it.id == editId } || profileById(editId).builtIn)) { page = 0; editId = selId }
        adding = null; picked.clear()
        if (selIds?.any { !isOwn(it) } == true) clearSel()
        render()
    }

    // ---------------- building the screen ----------------

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.resources.displayMetrics)
    private fun dpi(v: Int) = dp(v.toFloat()).toInt()

    private fun rounded(color: Int, radius: Float, strokeColor: Int? = null, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius)
        if (strokeColor != null) setStroke(dpi(strokeDp), strokeColor)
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
        undoViews.clear()
        root.removeAllViews()
        root.setBackgroundColor(c.bg)

        // The screen is laid out at least at the keyboard's design size (844 x 390) and then enlarged evenly to fit.
        // On a screen of another shape the layout takes the extra width or height, so it always fills the screen.
        val box = FrameLayout(activity)
        root.addView(box, FrameLayout.LayoutParams(dpi(DESIGN_W), dpi(DESIGN_H), Gravity.CENTER))
        frame = box
        if (page == 2) {
            // the colour editor of one keyboard: the whole width
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dpi(24), dpi(14), dpi(24), dpi(14))
            }
            box.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
            col.addView(editorBar(), lp(MATCH, dpi(44)))
            val area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(area, lp(MATCH, 0, 1f, top = 12))
            coloursTab(area)
        } else {
            // the list of sections down the left, the section on the right
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            box.addView(row, FrameLayout.LayoutParams(MATCH, MATCH))
            row.addView(sideList(), LinearLayout.LayoutParams(dpi(NAV_W), MATCH))
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dpi(18), dpi(12), dpi(20), dpi(12))
            }
            row.addView(col, LinearLayout.LayoutParams(0, MATCH, 1f))
            col.addView(topBar(), lp(MATCH, dpi(44)))
            val area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(area, lp(MATCH, 0, 1f, top = 10))
            when (sec) {
                "colours" -> keyboardsPage(area)
                "vibrate" -> vibratePage(area)
                "repeat" -> repeatPage(area)
                "layout" -> typingPage(area)
                "legends" -> legendsPage(area)
                "mods" -> modsPage(area)
                "ctrl" -> ctrlPage(area)
                else -> wifiPage(area)
            }
        }
        val msg = snackText
        if (msg != null && page == 0 && (sec == "colours" || sec == "layout")) {
            box.addView(snackView(msg, withUndo = sec == "colours"), FrameLayout.LayoutParams(WRAP, dpi(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dpi(if (sec == "colours") 82 else 60)
                leftMargin = dpi(NAV_W)
            })
        }
        fitToScreen()
        commit()
    }

    private val DESIGN_W = 844
    private val DESIGN_H = 390
    private val NAV_W = 150
    private var frame: View? = null

    private fun fitToScreen() {
        val f = frame ?: return
        if (root.width == 0 || root.height == 0) { root.post { fitToScreen() }; return }
        val s = minOf(root.width / dp(DESIGN_W.toFloat()), root.height / dp(DESIGN_H.toFloat()))
        // Fill the screen: the layout gets whatever width or height is left over at this scale
        val w = (root.width / s).toInt()
        val h = (root.height / s).toInt()
        val p = f.layoutParams
        if (p != null && (p.width != w || p.height != h)) {
            p.width = w; p.height = h
            f.layoutParams = p
        }
        f.scaleX = s
        f.scaleY = s
    }

    // ---------------- the list of sections ----------------

    private class Nav(val id: String, val label: String, val head: Boolean = false)

    private val navItems = listOf(
        Nav("colours", "Colours"),
        Nav("", "LOOK & FEEL", head = true),
        Nav("vibrate", "Vibrate"),
        Nav("repeat", "Delay / Repeat"),
        Nav("layout", "Letter layout"),
        Nav("legends", "Legends"),
        Nav("mods", "Modifier keys"),
        Nav("ctrl", "Ctrl keys"),
        Nav("", "DONGLE", head = true),
        Nav("conn", "Connection"),
    )

    private fun sideList(): View {
        val scroll = ScrollView(activity).apply {
            setBackgroundColor(if (draft.dark) 0xFF0A0D11.toInt() else 0xFFC4C9D0.toInt())
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(8), dpi(10), dpi(6), dpi(10))
        }
        scroll.addView(list, FrameLayout.LayoutParams(MATCH, WRAP))
        // 3.31: the app's version after the title, smaller and muted
        val ver = try { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "" } catch (t: Throwable) { "" }
        val title = android.text.SpannableString(if (ver.isEmpty()) "Settings" else "Settings  v$ver")
        if (ver.isNotEmpty()) {
            val from = "Settings".length
            title.setSpan(android.text.style.RelativeSizeSpan(0.62f), from, title.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            title.setSpan(android.text.style.ForegroundColorSpan(c.muted), from, title.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            title.setSpan(android.text.style.StyleSpan(Typeface.NORMAL), from, title.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        list.addView(text("", 18f, c.text, bold = true).apply {
            text = title
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(8), 0, 0, 0)
            contentDescription = if (ver.isEmpty()) "Settings" else "Settings, version $ver"
        }, lp(MATCH, dpi(34)))
        for (n in navItems) {
            if (n.head) {
                // between the groups: just a thin line, no words (3.27)
                list.addView(View(activity).apply { setBackgroundColor(c.line) }, lp(MATCH, dpi(1), top = 7).apply { bottomMargin = dpi(4) })
                continue
            }
            val on = n.id == sec
            // a section: a button with its own box; the one showing is filled orange
            list.addView(text(n.label, 13f, if (on) c.accentText else c.text, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dpi(10), 0, dpi(6), 0)
                background = if (on) rounded(c.accent, 8f) else rounded(c.surface, 8f, c.line)
                isClickable = true
                contentDescription = n.label + if (on) ", showing" else ""
                setOnClickListener {
                    if (sec != n.id) {
                        sec = n.id
                        tabPrefs.edit().putString("settingsSection", sec).apply()
                        hideSnack(); render()
                    }
                }
            }, lp(MATCH, dpi(32), top = 3))
        }
        return scroll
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

    /** A rounded panel for a group of controls. */
    private fun card() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(c.surface, 14f, c.line)
        setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
    }

    private val undoViews = ArrayList<TextView>()

    private fun undoButton(): View {
        val v = text("Undo", 14f, c.text, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dpi(16), 0, dpi(16), 0)
            setOnClickListener { undo() }
        }
        undoViews.add(v)
        styleUndo(v)
        return v
    }

    /** Undo is greyed out when there is nothing to undo. */
    private fun styleUndo(v: TextView) {
        val on = undoStack.isNotEmpty()
        v.setTextColor(if (on) c.text else c.trackOff)
        v.background = rounded(0, 10f, if (on) c.line else c.trackOff)
        v.isClickable = on
        v.isEnabled = on
        v.contentDescription = if (on) "Undo the last change" else "Nothing to undo"
    }

    private val SECTION_TITLES = mapOf(
        "colours" to ("Colours" to "Your Light and Dark keyboards. Android light or dark picks which one is live."),
        "vibrate" to ("Vibrate" to "For every keyboard"),
        "repeat" to ("Delay / Repeat" to "For every keyboard"),
        "layout" to ("Letter layout" to "For every keyboard"),
        "legends" to ("Legends" to "For every keyboard · where the Sym symbol shows"),
        "mods" to ("Modifier keys" to "For every keyboard · how Shift, Sym, Ctrl and Cursor work"),
        "ctrl" to ("Ctrl keys" to "For every keyboard · what the keys show while Ctrl is on"),
        "conn" to ("Connection" to "Wi-Fi link to the dongle"),
    )

    /** The section's title, Undo, Try it and Done. */
    private fun topBar(): View {
        val bar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val t = SECTION_TITLES[sec] ?: ("Settings" to "")
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        bar.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(t.first, 19f, c.text, bold = true).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        words.addView(text(t.second, 12f, c.muted).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        bar.addView(undoButton(), LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(8) })
        // Try it: on Colours the picked keyboard, elsewhere the live one, with these settings
        val tryP = if (sec == "colours") profileById(selId) else profileById(liveId())
        bar.addView(tryButton(tryP), LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(8) })
        bar.addView(button("Done", filled = true) { dialog.dismiss() }, LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(8) })
        return bar
    }

    private fun tryButton(p: Profile) = text("▶  Try it", 14f, c.text, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dpi(14), 0, dpi(14), 0)
        background = rounded(0, 10f, c.line)
        isClickable = true
        contentDescription = "Try ${p.name} full size"
        setOnClickListener { showFullPreview(p) }
    }

    /** The keyboard's name, Undo, Try it and Done (back to the lists). */
    private fun editorBar(): View {
        val p = ed
        val bar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val who = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(who, LinearLayout.LayoutParams(0, WRAP, 1f))
        who.addView(miniKeys(p), LinearLayout.LayoutParams(WRAP, dpi(28)))
        who.addView(text(p.name, 18f, c.text, bold = true).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dpi(8); rightMargin = dpi(6) })
        who.addView(tag(p.typeName()))
        if (isLive(p)) who.addView(liveBadge(), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dpi(6) })
        who.addView(text("· Colours", 13f, c.muted), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dpi(8) })
        bar.addView(undoButton(), LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(10) })
        bar.addView(tryButton(p), LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(8) })
        // Done, in the same place as on the Keyboards page: back to the lists (changes are already saved)
        bar.addView(button("Done", filled = true) { backToList() }, LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(10) })
        return bar
    }

    private fun backToList() {
        page = 0; sec = "colours"; selId = editId
        adding = null; picked.clear(); clearSel(); layer = "n"
        render()
    }

    private fun tag(s: String) = text(s, 11f, c.segText, bold = true).apply {
        background = rounded(c.segBg, 6f, c.line)
        setPadding(dpi(7), dpi(2), dpi(7), dpi(2))
    }

    private fun liveBadge() = text("LIVE", 11f, c.accentText, bold = true).apply {
        background = rounded(c.accent, 6f)
        setPadding(dpi(8), dpi(2), dpi(8), dpi(2))
        letterSpacing = 0.05f
    }

    // ---------------- Wi-Fi Settings ----------------

    private fun wifiPage(area: LinearLayout) {
        // 3.29: first, how the keyboard reaches the dongle; the options for that link are below it.
        // Bluetooth isn't built yet: it can be picked and set up, but nothing is sent while it is picked.
        val linkRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        area.addView(linkRow, lp(MATCH, dpi(42)))
        linkRow.addView(label("Link to the dongle"), LinearLayout.LayoutParams(WRAP, WRAP))
        linkRow.addView(choice(listOf("Wi-Fi", "Bluetooth"), if (draft.bt) 1 else 0, 14f) { i ->
            if ((i == 1) != draft.bt) {
                draft = draft.copy(bt = i == 1)
                commit()
                render()
            }
        }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(12) })

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(row, lp(MATCH, 0, 1f, top = 10))
        if (draft.bt) { bluetoothPanels(row); return }

        // live status panel
        val left = card()
        row.addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))
        section(left, "Status")
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.raised, 12f, c.line)
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
        }
        left.addView(panel, lp(MATCH, WRAP, top = 10))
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
        left.addView(text("Join the PicoKeyboard Wi-Fi in Android settings first. If Android says it has no internet, choose to stay connected.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))

        // Dongle IP and Port: tap to type them with the app's own keyboard
        val right = card()
        row.addView(right, LinearLayout.LayoutParams(0, MATCH, 0.8f).apply { leftMargin = dpi(16) })
        section(right, "Dongle address")
        right.addView(tapField("Dongle IP", appliedHost) {
            typeBox("Dongle IP", "Digits and dots, e.g. 192.168.4.1", "Done", appliedHost, 15,
                allow = { it.isDigit() || it == '.' }, check = { ipProblem(it) }) { v ->
                draft = draft.copy(host = v)
                applyAddress()
            }
        }, lp(MATCH, WRAP, top = 10))
        right.addView(tapField("Port", appliedPort.toString()) {
            typeBox("Port", "A number from 1 to 65535 (usually 5000)", "Done", appliedPort.toString(), 5,
                allow = { it.isDigit() },
                check = { if ((it.toIntOrNull() ?: 0) in 1..65535) null else "The port is a number from 1 to 65535" }) { v ->
                draft = draft.copy(port = v.toInt())
                applyAddress()
            }
        }, lp(dpi(150), WRAP, top = 10))
    }

    /** Why this isn't a dongle address (four numbers 0-255 with dots), or null if it is one. */
    private fun ipProblem(v: String): String? {
        val parts = v.split(".")
        val ok = parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && (p.toIntOrNull() ?: 999) <= 255 }
        return if (ok) null else "Type four numbers from 0 to 255 with dots between, e.g. 192.168.4.1"
    }

    /** A value shown in a box; tapping it opens the app's own keyboard (3.29), never Android's. */
    private fun tapField(name: String, value: String, edit: () -> Unit): View {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label(name))
        box.addView(text(value.ifEmpty { "—" }, 16f, if (value.isEmpty()) c.muted else c.text).apply {
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.field, 9f, c.line)
            setPadding(dpi(12), 0, dpi(12), 0)
            isClickable = true
            contentDescription = "$name, $value, tap to change"
            setOnClickListener { edit() }
        }, lp(MATCH, dpi(44), top = 4))
        return box
    }

    /**
     * Bluetooth (3.29): the options only. The app can't reach a dongle by Bluetooth yet, so Search finds
     * nothing and the status corner shows Bluetooth with no dongle; nothing is sent while Bluetooth is picked.
     */
    private fun bluetoothPanels(row: LinearLayout) {
        val left = card()
        row.addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))
        section(left, "Status")
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.raised, 12f, c.line)
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
        }
        left.addView(panel, lp(MATCH, WRAP, top = 10))
        panel.addView(View(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(RED) }
        }, LinearLayout.LayoutParams(dpi(14), dpi(14)))
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(12), 0, dpi(8), 0) }
        panel.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text("Not connected", 15f, c.text, bold = true))
        words.addView(text("No dongle chosen. Search, then pick one to pair with it.", 12f, c.muted))
        left.addView(text("Pair once and it reconnects by itself. The phone stays on its normal Wi-Fi, with internet. " +
            "Keys are not sent while Bluetooth is picked: Bluetooth on the dongle comes in a later version.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))

        val right = card()
        row.addView(right, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(16) })
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        right.addView(head, lp(MATCH, dpi(34)))
        head.addView(text("DONGLES NEARBY", 11f, c.accent, bold = true).apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val found = text("Tap Search to look for dongles.", 12f, c.muted).apply {
            gravity = Gravity.CENTER
            background = rounded(c.field, 10f, c.line)
            setPadding(dpi(10), 0, dpi(10), 0)
        }
        head.addView(smallButton("Search") {
            found.text = "Searching…"
            found.postDelayed({ found.text = "No dongles found." }, 2000)
        }, LinearLayout.LayoutParams(WRAP, MATCH))
        right.addView(found, lp(MATCH, dpi(48), top = 8))
        right.addView(tapField("Pair code", draft.pairCode) {
            typeBox("Pair code", "The 6-digit code set on the dongle", "Done", draft.pairCode, 6,
                allow = { it.isDigit() },
                check = { if (it.isEmpty() || it.length == 6) null else "The pair code is 6 digits" }) { v ->
                draft = draft.copy(pairCode = v)
                commit()
            }
        }, lp(dpi(170), WRAP, top = 8))
        right.addView(View(activity), lp(MATCH, 0, 1f))
        right.addView(text("Forget this dongle", 13f, RED, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(0, 9f, c.line)
            alpha = if (draft.pairCode.isEmpty()) 0.45f else 1f
            isClickable = true
            setOnClickListener {
                if (draft.pairCode.isNotEmpty()) { draft = draft.copy(pairCode = ""); commit(); render() }
            }
        }, lp(MATCH, dpi(36), top = 8))
    }

    private fun updateStatus() {
        val dot = statusDot ?: return
        val s = status()
        val addr = "$appliedHost:$appliedPort"
        val (color, title, detail) = when (s.state) {
            1 -> if (s.waiting > 0) Triple(0xFFF2A93B.toInt(), "Connected", "Dongle at $addr · ${s.waiting} waiting")
                 else Triple(0xFF3FB950.toInt(), "Connected", "Dongle at $addr")
            2 -> Triple(RED, "Not connected", s.reason)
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

    // ---------------- Look & Feel (3.20): for every keyboard ----------------

    /** Change Look & Feel: one Undo step (changes with the same key close together count as one), then redraw. */
    private fun setFeel(key: String? = null, redraw: Boolean = true, f: (Feel) -> Feel) {
        checkpoint(key)
        feel = f(feel)
        if (redraw) render() else commit()
    }

    private fun vibratePage(area: LinearLayout) {
        val vib = card()
        area.addView(vib, lp(MATCH, WRAP))
        vib.addView(switchRow("Vibrate", "A short buzz on each key press. Ctrl + Del (opening Settings) always pulses, even with Vibrate off.", feel.vibrate) { on ->
            setFeel(redraw = false) { it.copy(vibrate = on) }
            root.post { render() }
        }, lp(MATCH, WRAP))
        if (feel.vibrate) area.addView(intensityBox(), lp(MATCH, WRAP, top = 12))
        else area.addView(text("Intensity appears when Vibrate is on.", 12f, c.muted), lp(MATCH, WRAP, top = 12))
        area.addView(text("Buzzes under about 60 ms are hard to feel on some tablets. Use Try it to feel the setting.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP, top = 12))
    }

    private fun repeatPage(area: LinearLayout) {
        area.addView(segmented("Delay before repeating", "milliseconds", delays, feel.repeatDelay) { v ->
            setFeel { it.copy(repeatDelay = v) }
        }, lp(MATCH, WRAP))
        area.addView(segmented("Repeat rate", "repeats a second", rates, feel.repeatRate) { v ->
            setFeel { it.copy(repeatRate = v) }
        }, lp(MATCH, WRAP, top = 14))
        val secs = if (feel.repeatDelay % 1000 == 0) (feel.repeatDelay / 1000).toString() else (feel.repeatDelay / 1000.0).toString()
        area.addView(text("Hold a key: after $secs s it repeats ${feel.repeatRate} times a second.", 14f, c.text).apply {
            background = rounded(c.surface, 10f, c.line)
            setPadding(dpi(12), dpi(10), dpi(12), dpi(10))
        }, lp(MATCH, WRAP, top = 14))
        area.addView(text("Like a PC keyboard. Modifier keys and Caps don't repeat.", 12f, c.muted), lp(MATCH, WRAP, top = 10))
    }

    /** Three boxes: Single legend, Symbol top-left, Symbol top-right, each with two sample keys. */
    private fun legendsPage(area: LinearLayout) {
        // Three boxes, like Letter layout: each shows two keys of the live keyboard ("1" and the top-left letter)
        // with that legend layout, big enough to see clearly (3.25)
        val cards = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(cards, lp(MATCH, 0, 1f))
        val names = listOf("Single legend" to "Just the letter or number, as before",
            "Symbol top-left" to "The Sym symbol small, in the top-left corner",
            "Symbol top-right" to "The Sym symbol small, in the top-right corner")
        val k = profileById(liveId()).colours
        names.forEachIndexed { i, (name, sub) ->
            val on = feel.legend == i
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = rounded(if (on) c.raised else c.surface, 12f, if (on) c.accent else c.line, if (on) 2 else 1)
                setPadding(dpi(12), dpi(10), dpi(12), dpi(10))
                isClickable = true
                contentDescription = name + if (on) ", in use" else ""
                setOnClickListener { if (feel.legend != i) setFeel { it.copy(legend = i) } }
            }
            cards.addView(card, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i > 0) leftMargin = dpi(10) })
            val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            card.addView(head, lp(MATCH, WRAP))
            head.addView(text(name, 16f, c.text, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
            if (on) head.addView(text("IN USE", 10f, c.accentText, bold = true).apply {
                background = rounded(c.accent, 5f)
                setPadding(dpi(6), dpi(2), dpi(6), dpi(2))
            })
            // the two keys, on the keyboard's own panel colour
            val panel = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = rounded(k["panel"], 10f)
            }
            card.addView(panel, lp(MATCH, 0, 1f, top = 10))
            for ((j, id) in listOf("d1", "lq").withIndex()) {
                val pc = k.pair(KeyColours.groupOf(id), id)
                val cell = FrameLayout(activity).apply { background = rounded(pc[0], 9f) }
                val main = if (id[0] == 'l') LetterLayout.letter(id[1]).uppercaseChar().toString() else id.substring(1)
                cell.addView(text(main, 26f, pc[1], bold = true).apply {
                    gravity = Gravity.CENTER
                    if (i != 0) setPadding(0, dpi(10), 0, 0)
                }, FrameLayout.LayoutParams(MATCH, MATCH))
                if (i != 0) cell.addView(text(k.symOf(id), 16f, pc[1], bold = true),
                    FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or (if (i == 1) Gravity.START else Gravity.END)).apply {
                        leftMargin = dpi(10); rightMargin = dpi(10); topMargin = dpi(5)
                    })
                panel.addView(cell, LinearLayout.LayoutParams(dpi(68), dpi(62)).apply { if (j > 0) leftMargin = dpi(8) })
            }
            card.addView(text(sub, 12f, c.muted).apply { maxLines = 2 }, lp(MATCH, WRAP, top = 8))
        }
        area.addView(text("Letter and number keys only. The small symbol is the one Sym gives that key (it follows moved symbols), in the key's legend colour.", 11f, c.muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP, top = 8))
    }

    /** Two fingers / One finger for Shift, Sym, Ctrl and Cursor (keyboard order); and what the lock lights mean. */
    private fun modsPage(area: LinearLayout) {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(row, lp(MATCH, 0, 1f))
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))
        // Two ways (3.23): Two fingers = hold the modifier while tapping the key (mode 0);
        // One finger = tap it once for the next key, twice to lock it on (mode 2)
        val opts = listOf("Two fingers", "One finger")
        val modeAt = listOf(0, 2)
        // in the order they sit on the keyboard (3.26: no All row)
        val mods = listOf(Triple(Mod.SHIFT, "Shift", "both ⇧ keys"), Triple(Mod.SYM, "Sym", "symbol layer"),
            Triple(Mod.CTRL, "Ctrl", "both Ctrl keys"), Triple(Mod.CURSOR, "Cursor", "arrow screen"))
        fun modRow(name: String, sub: String, current: Int, picked: (Int) -> Unit): View {
            val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            line.addView(words, LinearLayout.LayoutParams(dpi(84), WRAP))
            words.addView(text(name, 14f, c.text, bold = true))
            words.addView(text(sub, 11f, c.muted).apply { isSingleLine = true })
            line.addView(choice(opts, current, 14f) { i -> picked(i) }, LinearLayout.LayoutParams(0, dpi(40), 1f))
            return line
        }
        for ((n, t) in mods.withIndex()) {
            val (m, name, sub) = t
            left.addView(modRow(name, sub, if (feel.modeOf(m) == 0) 0 else 1) { i ->
                if (feel.modeOf(m) != modeAt[i]) setFeel { it.withMode(m, modeAt[i]) }
            }, lp(MATCH, dpi(46), top = if (n > 0) 8 else 0))
        }
        left.addView(text("Two fingers: hold it with one finger while tapping the key with another. " +
            "One finger: tap it once for the next key only, twice to lock it on; tap again to unlock.", 11f, c.muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP, top = 6))

        val right = card()
        row.addView(right, LinearLayout.LayoutParams(dpi(200), MATCH).apply { leftMargin = dpi(12) })
        section(right, "Lock light")
        val k = profileById(liveId()).colours
        val lc = k.lightOf("Ctrl")
        val keyBg = k.pair("mod", "Ctrl")[0]
        val keyFg = k.pair("mod", "Ctrl")[1]
        for ((n, title, sub) in listOf(Triple(0, "Off", "Not in use"), Triple(1, "Next key", "One light: on for the next key"),
            Triple(2, "Locked", "Two lights: on until tapped again"))) {
            val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            right.addView(line, lp(MATCH, WRAP, top = 8))
            val keyV = FrameLayout(activity).apply { background = rounded(if (n > 0) k["hiK"] else keyBg, 7f) }
            keyV.addView(text("Ctrl", 12f, if (n > 0) k["hiL"] else keyFg, bold = true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(MATCH, MATCH))
            for (d in 0..1) {
                keyV.addView(View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if ((d == 0 && n >= 1) || (d == 1 && n >= 2)) lc[0] else lc[1])
                    }
                }, FrameLayout.LayoutParams(dpi(6), dpi(6), Gravity.TOP or Gravity.END).apply {
                    topMargin = dpi(4); rightMargin = dpi(if (d == 0) 5 else 14)
                })
            }
            line.addView(keyV, LinearLayout.LayoutParams(dpi(54), dpi(36)))
            val w = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(8), 0, 0, 0) }
            line.addView(w, LinearLayout.LayoutParams(0, WRAP, 1f))
            w.addView(text(title, 13f, c.text, bold = true))
            w.addView(text(sub, 11f, c.muted))
        }
        right.addView(text("Only on keys set to One finger. Each keyboard has its own light colours: Colours › Edit colours › Lock lights.", 11f, c.muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP, top = 10))
    }

    /** Three boxes (Letter, Number, Function keys), each with its ^ switch and a sample key; then Show upper case (3.28). */
    private fun ctrlPage(area: LinearLayout) {
        section(area, "Add ^ to the legend while Ctrl is on")
        val boxes = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(boxes, lp(MATCH, 0, 1f, top = 6))
        val k = profileById(liveId()).colours
        val letter = if (feel.caretUpper) "A" else "a"
        val items = listOf(
            listOf("Letter keys", if (feel.caretLetters) "^$letter" else letter,
                if (feel.caretLetters) (if (feel.caretUpper) "^A … ^Z" else "^a … ^z") else "Just the letter", "alpha", "lq"),
            listOf("Number keys", if (feel.caretDigits) "^1" else "1", if (feel.caretDigits) "^1 … ^0" else "Just the number", "num", "d1"),
            listOf("Function keys", if (feel.caretF) "^F1" else "F1", if (feel.caretF) "^F1 … ^F12" else "Just F1 … F12", "fkey", "F1"))
        val ons = listOf(feel.caretLetters, feel.caretDigits, feel.caretF)
        items.forEachIndexed { i, item ->
            val (name, sample, line, group, id) = item
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(c.surface, 12f, c.line)
                setPadding(dpi(12), dpi(4), dpi(10), dpi(10))
            }
            boxes.addView(card, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i > 0) leftMargin = dpi(10) })
            card.addView(switchRow(name, "", ons[i]) { v ->
                setFeel(redraw = false) { f ->
                    when (i) { 0 -> f.copy(caretLetters = v); 1 -> f.copy(caretDigits = v); else -> f.copy(caretF = v) }
                }
                root.post { render() }
            })
            // the sample key, in the live keyboard's own Ctrl-layer colours, on its panel colour
            val pc = k.pair(group, id)
            val keyBg = k.keyOn("ctrl", group, id, pc[0])
            val keyFg = k.legendOn("ctrl", group, id, pc[1])
            val stage = FrameLayout(activity).apply { background = rounded(k["panel"], 10f) }
            card.addView(stage, lp(MATCH, 0, 1f, top = 4))
            stage.addView(text(sample, 24f, keyFg, bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(keyBg, 10f)
                contentDescription = "$name sample: $sample"
            }, FrameLayout.LayoutParams(dpi(84), dpi(64), Gravity.CENTER))
            card.addView(text(line, 12f, c.muted).apply { isSingleLine = true }, lp(MATCH, WRAP, top = 6))
        }
        val up = card()
        area.addView(up, lp(MATCH, WRAP, top = 10))
        up.addView(switchRow("Show upper case", "On: letters always show as ^A … ^Z. Off: they follow Shift and Caps Lock.", feel.caretUpper) { v ->
            setFeel(redraw = false) { it.copy(caretUpper = v) }
            root.post { render() }
        })
        area.addView(text("Only the legends change, not the codes sent. Ctrl + Del (the cog) still opens Settings.", 11f, c.muted),
            lp(MATCH, WRAP, top = 6))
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
        if (sub.isNotEmpty()) words.addView(text(sub, 12f, c.muted))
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
        val pct = text("${feel.intensity}%", 13f, c.text, bold = true)
        head.addView(pct)
        val bar = SeekBar(activity).apply {
            max = 18                                     // 10..100 in steps of 5
            progress = ((feel.intensity - 10) / 5).coerceIn(0, 18)
            progressTintList = ColorStateList.valueOf(c.accent)
            thumbTintList = ColorStateList.valueOf(c.accent)
            progressBackgroundTintList = ColorStateList.valueOf(c.trackOff)
            contentDescription = "Intensity"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    setFeel("intensity", redraw = false) { it.copy(intensity = 10 + p * 5) }
                    pct.text = "${feel.intensity}%"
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
        Slot("lock", "Lock lights", "On Shift, Sym, Ctrl, Cursor set to One finger", labels = "On" to "Off"),
    )

    /** The status corner's colours (3.27): one colour each, automatic until set by hand. */
    private val statusSlots = listOf(
        Slot("stOk", "Connected", "Connection symbol when connected", two = false),
        Slot("stTry", "Connecting", "While connecting, or while keys wait", two = false),
        Slot("stNone", "No dongle", "Crossed-out symbol and words", two = false),
        Slot("stText", "Text and battery", "The percentage and battery outline", two = false),
        Slot("stLow", "Battery low", "20% or less", two = false),
        Slot("stChg", "Charging", "Bolt and battery fill", two = false),
    )

    private fun isStatus(g: String?) = g != null && g in KeyColours.STATUS_KEYS

    /** One modifier's own lock light colours (3.20); "same as Lock lights" until changed. */
    private val lockSlots = KeyColours.LIGHT_KEYS.map {
        Slot("lock$it", "$it lock light", "Its own colours, or the same as Lock lights", labels = "On" to "Off")
    }

    private fun isLockSingle(g: String?) = g != null && g.startsWith("lock") && g != "lock"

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

    private val editDark: Boolean get() = ed.dark   // the profile being edited is a Light or a Dark keyboard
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
    private val kc: KeyColours get() = ed.colours

    private val swatchColours = listOf(
        0xFFFFFFFF.toInt(), 0xFFD1D5DB.toInt(), 0xFF6B7280.toInt(), 0xFF2B323D.toInt(), 0xFF000000.toInt(),
        0xFFD93A3F.toInt(), 0xFFF2A93B.toInt(), 0xFF2EA043.toInt(), 0xFF2563EB.toInt(), 0xFF8B5CF6.toInt())

    private fun lname(): String? = if (layer == "n") null else layer
    private fun keyLabel(id: String) = kc.label(id, lname())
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
        selGroup == "outside" || selGroup == "panel" || isStatus(selGroup) -> 0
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
            if (isLockSingle(g)) return kc.lightOf(g.removePrefix("lock"))[p]
            if (isStatus(g)) return kc.statusOf(g)
            return if (g == "outside" || g == "panel") kc[g] else kc[g + (if (p == 0) "K" else "L")]
        }
        if (ids != null) return kc.pair(KeyColours.groupOf(ids[0]), ids[0])[p]
        return 0
    }

    private fun setCol(v: Int) {
        if (!inBox) checkpoint("col:$editId:$layer:$selGroup:${selIds?.joinToString(",")}:${curPart()}")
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
        checkpoint()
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
        checkpoint()
        val g = selGroup
        val ids = selIds
        if (layer != "n") {
            if (g != null) {
                kc.layerGroups[layer]?.remove(g)
            } else if (ids != null) {
                for (id in ids) kc.layerSingles[layer]?.remove(id)
                selIds = null; selGroup = KeyColours.groupOf(ids[0])
            }
        } else if (g != null && isStatus(g)) {
            kc.base[g + "K"] = 0                                  // back to automatic
        } else if (g != null && isLockSingle(g)) {
            kc.base[g + "K"] = 0; kc.base[g + "L"] = 0          // back to the Lock lights' colours
            selGroup = "lock"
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
        commit()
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
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(row, lp(MATCH, 0, 1f))

        // ---- left: which layer, then the list, the key picker, or the colour editor ----
        val leftCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(leftCol, LinearLayout.LayoutParams(dpi(300), MATCH))
        leftCol.addView(choice(listOf("Normal", "Sym", "Ctrl"), listOf("n", "sym", "ctrl").indexOf(layer), 12f) { i ->
            layer = listOf("n", "sym", "ctrl")[i]; adding = null; picked.clear(); clearSel(); render()
        }, lp(MATCH, dpi(34)))
        val leftScroll = ScrollView(activity)
        leftCol.addView(leftScroll, lp(MATCH, 0, 1f, top = 6))
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(left, FrameLayout.LayoutParams(MATCH, WRAP))
        when {
            adding != null -> keyPicker(left)
            hasSel() -> colourEditor(left)
            else -> colourList(left)
        }

        // ---- right: live preview and shortcuts ----
        val side = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(side, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(16) })
        // a wider outer border while the status corner is being coloured, so it can be seen
        val pv = makePreview(if (layer == "n" && isStatus(selGroup)) 18f else 6f)
        pv.onPreviewTap = { g, s -> pickFromPreview(g, s) }
        pv.previewOutline = { g, s -> outlined(g, s) }
        pv.previewTicked = { _, s -> adding != null && s != null && s in picked }
        pv.setPreviewState(
            shift = layer == "n" && selGroup == "hi",
            capsOn = layer == "n" && selGroup == "caps" && part == 0,
            ctrl = layer == "ctrl",
            sym = layer == "sym",
            cursor = onCursorScreen())
        // the lock lights show on all four modifiers while they are being coloured (lit for On, unlit for Off)
        if (layer == "n" && (selGroup == "lock" || isLockSingle(selGroup))) pv.previewLock = if (part == 0) 2 else 0
        // the status corner shows the state being coloured
        if (layer == "n" && isStatus(selGroup)) {
            when (selGroup) {
                "stTry" -> pv.statusDot = 0
                "stNone" -> pv.statusDot = 2
                "stLow" -> { pv.batteryOverride = 14; pv.chargingOverride = false }
                "stChg" -> { pv.batteryOverride = 64; pv.chargingOverride = true }
            }
        }
        pv.background = rounded(0, 8f)
        pv.clipToOutline = true
        preview = pv
        side.addView(pv, lp(MATCH, dpi(if (adding != null) 150 else 200)))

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
                    hasSel() -> "Dashed outline = the keys this colour changes. Tap the colour square for the colour box."
                    layer == "n" -> "Tap a group, or a key in the picture. Keys that share their own colour are listed together; × puts them back."
                    else -> "Colours while ${layerName()} is held. Tap a key in the picture to pick it."
                }, 11f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 8))
            if (layer == "sym" && !hasSel()) {
                // Move the Sym symbols to other keys (3.17)
                val moved = kc.symMoved()
                val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                side.addView(line, lp(MATCH, dpi(40), top = 8))
                line.addView(smallButton("Move symbols…", accent = true) { moveBox() }, LinearLayout.LayoutParams(0, MATCH, 1f))
                line.addView(smallButton(if (moved == 0) "Symbols in original places" else "Reset symbol places ($moved moved)") {
                    if (moved > 0) { checkpoint(); kc.placeSyms(KeyColours.DEFAULT_SYM.toCharArray()); render() }
                }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(8) })
            }
            if (layer == "n" && !hasSel()) {
                side.addView(smallButton("Reset to the original ${ed.typeName().lowercase()} colours") {
                    checkpoint(); ed.colours = KeyColours.defaults(editDark); clearSel(); render()
                }, lp(WRAP, dpi(34), top = 8))
            }
        }
    }

    /** A keyboard drawn in the colours being edited; touches pick colours instead of typing. */
    private fun makePreview(border: Float, p: Profile = ed) = KeyboardView(activity).apply {
        borderDp = border
        previewMode = true
        statusDot = 1
        linkType = if (draft.bt) 1 else 0      // 3.29: Wi-Fi or Bluetooth symbol
        theme = if (p.dark) Theme.DARK else Theme.LIGHT
        colours = p.colours
        applyFeel(feel)                 // legends, Ctrl legends and lock lights as set in Look & Feel
        haptics = false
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
            "lock" -> own in KeyColours.LIGHT_KEYS
            "lockShift", "lockCtrl", "lockSym", "lockCursor" -> own == g.removePrefix("lock")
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
                    slot.id == "lock" -> { bg = kc.pair("mod", "Ctrl")[0]; fg = kc["lockK"]; sample = "●●" }
                    !slot.two -> { bg = kc[slot.id]; fg = bg; sample = "" }
                    else -> { bg = kc[slot.id + "K"]; fg = kc[slot.id + "L"]; sample = "Aa" }
                }
                left.addView(listRow(slot.name, slot.sub, bg, fg, sample) {
                    selGroup = slot.id; selIds = null; part = 0; tapped = null; render()
                }, lp(MATCH, WRAP, top = topGap()))
                if (slot.singles) singleRows(left, slot.id)
                if (slot.id == "lock") {
                    // each modifier's own lock light, under the group
                    for (ls in lockSlots) {
                        val m = ls.id.removePrefix("lock")
                        val own = kc.lightOwn(m)
                        left.addView(listRow(ls.name, if (own) "Own colours" else "Same as Lock lights", kc.pair("mod", m)[0],
                            kc.lightOf(m)[0], "●●") {
                            selGroup = ls.id; selIds = null; part = 0; tapped = null; render()
                        }, lp(MATCH, WRAP, top = 4).apply { leftMargin = dpi(18) })
                    }
                    // the status corner (3.27): connection and battery in the outer border
                    val auto = KeyColours.STATUS_KEYS.none { kc.statusOwn(it) }
                    left.addView(listRow("Status corner", if (auto) "Connection and battery · Automatic" else "Connection and battery · some set by hand",
                        kc["outside"], kc.statusOf("stOk"), "●") {
                        selGroup = "stOk"; selIds = null; part = 0; tapped = null; render()
                    }, lp(MATCH, WRAP, top = 6))
                    for (ss in statusSlots) {
                        left.addView(listRow(ss.name, if (kc.statusOwn(ss.id)) "Set by hand" else "Automatic", kc["outside"],
                            kc.statusOf(ss.id), "●") {
                            selGroup = ss.id; selIds = null; part = 0; tapped = null; render()
                        }, lp(MATCH, WRAP, top = 4).apply { leftMargin = dpi(18) })
                    }
                    val patchNames = listOf("Automatic", "Always", "Never")
                    left.addView(text("Backing patch: ${patchNames[kc.statusPatch]}  ›", 12f, c.accent, bold = true).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dpi(10), 0, dpi(10), 0)
                        background = rounded(0, 9f, c.line)
                        isClickable = true
                        contentDescription = "Backing patch behind the status corner: ${patchNames[kc.statusPatch]}. Tap to change."
                        setOnClickListener {
                            checkpoint()
                            kc.base["stPatchK"] = (kc.statusPatch + 1) % 3
                            render()
                        }
                    }, lp(MATCH, dpi(34), top = 4).apply { leftMargin = dpi(18) })
                }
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
                    setOnClickListener { checkpoint(); kc.applyTypes(editDark); render() }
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
                checkpoint()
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
        val slot = (slots + lockSlots + statusSlots).firstOrNull { it.id == g }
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
                checkpoint()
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
            left.addView(top, lp(MATCH, dpi(40), top = 8))
            if (two) {
                val labels = slot?.labels ?: ("Key" to "Legend")
                top.addView(choice(listOf(labels.first, labels.second), curPart(), 13f) { i -> part = i; render() },
                    LinearLayout.LayoutParams(0, MATCH, 1f))
            } else {
                top.addView(text(if (choiceShown) (if (curPart() == 0) "Key colour" else "Legend colour") else "One colour", 12f, c.muted), LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            // The colour square: tap it for the colour box (square + brightness slider)
            val chipBox = FrameLayout(activity).apply {
                isClickable = true
                contentDescription = "Open the colour box"
                setOnClickListener { colourBox(title) }
            }
            top.addView(chipBox, LinearLayout.LayoutParams(dpi(40), dpi(40)).apply { leftMargin = dpi(8) })
            val chip = View(activity)
            chipBox.addView(chip, FrameLayout.LayoutParams(dpi(34), dpi(34)))
            chipBox.addView(text("✎", 9f, c.text, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.raised); setStroke(dpi(1), c.line) }
            }, FrameLayout.LayoutParams(dpi(16), dpi(16), Gravity.BOTTOM or Gravity.END))
            // 3.29: tap the code to type it with the app's own keyboard
            val hex = text("", 14f, c.text).apply {
                typeface = Typeface.MONOSPACE
                isSingleLine = true
                gravity = Gravity.CENTER
                background = rounded(c.field, 9f, c.line)
                setPadding(dpi(4), 0, dpi(4), 0)
                isClickable = true
                contentDescription = "Hex colour, tap to type it"
                setOnClickListener {
                    hexBox(String.format("%06X", getCol(curPart()) and 0xFFFFFF)) { setCol(it) }
                }
            }
            top.addView(hex, LinearLayout.LayoutParams(dpi(92), MATCH).apply { leftMargin = dpi(8) })
            liveHooks.add {
                val v = getCol(curPart())
                chip.background = rounded(v, 8f, c.text, 2)
                hex.text = String.format("#%06X", v and 0xFFFFFF)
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
                val num = text("", 13f, c.text).apply {
                    typeface = Typeface.MONOSPACE
                    isSingleLine = true
                    gravity = Gravity.CENTER
                    background = rounded(c.field, 8f, c.line)
                    setPadding(0, 0, 0, 0)
                    isClickable = true
                    contentDescription = names[ch] + " value, tap to type it"
                    setOnClickListener {
                        typeBox(names[ch], "A number from 0 to 255", "Done", channel(getCol(curPart()), ch).toString(), 3,
                            allow = { it.isDigit() },
                            check = { if ((it.toIntOrNull() ?: -1) in 0..255) null else "Type a number from 0 to 255" }) { v ->
                            setCol(withChannel(getCol(curPart()), ch, v.toInt()))
                        }
                    }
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
                liveHooks.add {
                    val v = getCol(curPart())
                    val value = channel(v, ch)
                    track.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(withChannel(v, ch, 0), withChannel(v, ch, 255))).apply {
                        cornerRadius = dp(13f); setStroke(dpi(1), c.line)
                    }
                    bar.progress = value
                    num.text = value.toString()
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
            isLockSingle(g) -> if (kc.lightOwn(g!!.removePrefix("lock"))) "Back to group colour" else ""
            isStatus(g) -> if (kc.statusOwn(g!!)) "Back to automatic" else ""
            layer == "n" -> "Reset"
            else -> ""
        }
        if (resetLabel.isNotEmpty()) foot.addView(smallButton(resetLabel) { resetSel() }, LinearLayout.LayoutParams(WRAP, MATCH))
        liveHooks.add {
            if (g == "outside" || g == "panel") {
                contrast.text = ""
            } else {
                val isStat = isStatus(g) && layer == "n"
                val isLock = (g == "lock" || isLockSingle(g)) && layer == "n"
                val isCaps = (g == "caps" && layer == "n") || isLock
                val r = when {
                    isStat -> KeyColours.contrast(getCol(0), kc["outside"])    // against the outer border
                    isLock -> KeyColours.contrast(getCol(0), getCol(1))       // lit against unlit: tells them apart
                    isCaps -> KeyColours.contrast(getCol(0), kc.pair("mod", "Caps")[0])
                    else -> KeyColours.contrast(getCol(0), getCol(1))
                }
                val good = if (isCaps) 3.0 else 4.5
                val fair = if (isCaps) 2.0 else 3.0
                contrast.text = (if (isStat) "Vs outer border " else if (isLock) "On vs off " else if (isCaps) "On vs Caps key " else "Contrast ") + String.format("%.1f:1", r) +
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
    private fun showFullPreview(p: Profile = ed) {
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val box = FrameLayout(activity)
        val kv = KeyboardView(activity).apply {
            theme = if (p.dark) Theme.DARK else Theme.LIGHT
            colours = p.colours
            statusDot = 1
            linkType = if (draft.bt) 1 else 0
            applyFeel(feel)              // Look & Feel as set now (vibration, repeat, legends, modifiers)
            onSend = null                // typing goes nowhere
            onOpenSettings = null        // so Ctrl + Del does nothing here
            canRepeat = { true }
        }
        box.addView(kv, FrameLayout.LayoutParams(MATCH, MATCH))
        val what = p.name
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
        coverScreen(d)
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

    // ---------------- Keyboards ----------------
    // A Light list and a Dark list. Each list has one LIVE keyboard; Android's dark mode picks which list is used.
    // Tap a keyboard to pick it (orange outline); the bar underneath acts on the picked one.

    private val profs = ArrayList<Profile>().apply { for (p in start.profiles) add(p.copy()) }
    private var liveLight = start.liveLight
    private var liveDark = start.liveDark
    private var selId = if (start.dark) start.liveDark else start.liveLight   // the keyboard picked in the lists
    private var editId = selId                                                 // the keyboard the editor changes
    private val ed: Profile get() = profileById(editId)

    private fun profileById(id: String): Profile = profs.firstOrNull { it.id == id } ?: profs[0]
    private fun isLive(p: Profile) = p.id == liveLight || p.id == liveDark
    private fun setLive(p: Profile) { if (p.dark) liveDark = p.id else liveLight = p.id }
    private fun liveId(dark: Boolean = draft.dark) = if (dark) liveDark else liveLight

    private fun rowNote(p: Profile): String {
        val n = p.colours.symMoved()
        return "Your own colours" + if (n > 0) " · $n Sym ${if (n == 1) "symbol" else "symbols"} moved" else ""
    }

    /** A tiny sample of a keyboard: a letter key, Shift and Enter on its panel. */
    private fun miniKeys(p: Profile): View {
        val k = p.colours
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpi(4), dpi(4), dpi(4), dpi(4))
            background = rounded(k["panel"], 7f, k["outside"])
        }
        val keys = listOf(k.pair("alpha", "la") to "a", k.pair("mod", "Shift") to "⇧", k.pair("enter", null) to "↵")
        keys.forEachIndexed { i, (cc, s) ->
            box.addView(text(s, 10f, cc[1], bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(cc[0], 4f)
            }, LinearLayout.LayoutParams(dpi(15), MATCH).apply { if (i > 0) leftMargin = dpi(3) })
        }
        return box
    }

    private fun openEditor(id: String) {
        editId = id; selId = id
        page = 2; layer = "n"
        adding = null; picked.clear(); clearSel()
        hideSnack()
        render()
    }

    private fun keyboardsPage(area: LinearLayout) {
        val lists = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(lists, lp(MATCH, 0, 1f))
        val firstTime = profs.all { it.builtIn }
        for (dark in listOf(false, true)) {
            lists.addView(keyboardList(dark, firstTime), LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (dark) leftMargin = dpi(16) })
        }
        area.addView(actionBar(), lp(MATCH, dpi(56), top = 12))
    }

    /** Where each list (0 light, 1 dark) was scrolled to, so it stays put when the screen is redrawn. */
    private val listScrollY = IntArray(2)

    private fun keyboardList(dark: Boolean, firstTime: Boolean): View {
        val idx = if (dark) 1 else 0
        val mine = profs.filter { it.dark == dark }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(c.surface, 14f, c.line)
            setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        panel.addView(head)
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        head.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text((if (dark) "DARK KEYBOARDS" else "LIGHT KEYBOARDS") + " (${mine.size})", 11f, c.accent, bold = true).apply { letterSpacing = 0.08f })
        words.addView(text(if (dark) "When Android is in dark mode" else "When Android is in light mode", 11f, c.muted))
        if (dark == draft.dark) head.addView(text("IN USE NOW", 10f, c.accent, bold = true).apply {
            background = rounded(0, 6f, c.accent)
            setPadding(dpi(6), dpi(2), dpi(6), dpi(2))
            letterSpacing = 0.05f
        })
        val scroll = ScrollView(activity)
        panel.addView(scroll, lp(MATCH, 0, 1f, top = 6))
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, FrameLayout.LayoutParams(MATCH, WRAP))
        var pickedRow: View? = null
        mine.forEachIndexed { i, p ->
            val r = keyboardRow(p)
            if (p.id == selId) pickedRow = r
            list.addView(r, lp(MATCH, dpi(42), top = if (i == 0) 0 else 6))
        }
        // Keep the list where it was, then make sure the picked keyboard is on screen. This is done just before the
        // list is first drawn (not after), so it never shows at the top for a moment and then jumps: no flicker.
        val target = pickedRow
        scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                scroll.scrollTo(0, listScrollY[idx])
                if (target != null) {
                    val y = scroll.scrollY
                    val h = scroll.height
                    val gap = dpi(6)
                    if (target.top - gap < y) scroll.scrollTo(0, maxOf(0, target.top - gap))
                    else if (target.bottom + gap > y + h) scroll.scrollTo(0, target.bottom + gap - h)
                }
                listScrollY[idx] = scroll.scrollY
                scroll.setOnScrollChangeListener { _, _, sy, _, _ -> listScrollY[idx] = sy }
                return true
            }
        })
        if (firstTime) panel.addView(text("Tap a keyboard to pick it, then use the buttons below. Changes save straight away.", 11f, c.muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP, top = 6))
        panel.addView(text("+  New ${if (dark) "dark" else "light"} keyboard", 13f, c.accent, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(12), 0, dpi(12), 0)
            background = GradientDrawable().apply {
                setColor(0); cornerRadius = dp(10f); setStroke(dpi(1), c.trackOff, dp(5f), dp(4f))
            }
            isClickable = true
            setOnClickListener { newBox(dark) }
        }, lp(MATCH, dpi(40), top = 6))
        return panel
    }

    private fun keyboardRow(p: Profile): View {
        val on = p.id == selId
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(10), 0, dpi(10), 0)
            background = rounded(if (on) c.raised else c.bg, 10f, if (on) c.accent else c.line, if (on) 2 else 1)
            isClickable = true
            contentDescription = p.name + (if (isLive(p)) ", live" else "") + (if (on) ", picked" else "")
            setOnClickListener { selId = p.id; hideSnack(); render() }
        }
        row.addView(miniKeys(p), LinearLayout.LayoutParams(WRAP, dpi(28)))
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(10), 0, dpi(6), 0) }
        row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(p.name, 14f, c.text, bold = true).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        words.addView(text(if (p.builtIn) "Built in · original colours" else rowNote(p), 11f, c.muted).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (isLive(p)) row.addView(liveBadge())
        return row
    }

    /** The big buttons for the picked keyboard. */
    private fun actionBar(): View {
        val p = profileById(selId)
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.raised, 12f, c.line)
            setPadding(dpi(6), 0, dpi(6), 0)
        }
        fun add(v: View, weight: Float = 1f) {
            bar.addView(v, LinearLayout.LayoutParams(0, dpi(44), weight).apply { if (bar.childCount > 0) leftMargin = dpi(6) })
        }
        add(if (isLive(p)) barButton("✓ Live now", 3) {}
            else barButton("Make live", 1) { checkpoint(); setLive(p); hideSnack(); render() })
        if (p.builtIn) {
            add(barButton("Copy", 0) { copyBox(p) })
            add(text("${p.name} is built in and stays ${p.typeName()}. Copy it to make your own.", 12f, c.muted).apply {
                gravity = Gravity.CENTER_VERTICAL
                setLineSpacing(0f, 1.1f)
            }, 3f)
        } else {
            add(barButton("Edit colours", 0) { openEditor(p.id) }, 1.3f)
            add(barButton("Copy", 0) { copyBox(p) })
            add(barButton("Rename", 0) { renameBox(p) })
            add(barButton(if (p.dark) "To Light" else "To Dark", 0) { move(p) })
            add(barButton("Delete", 2) { deleteBox(p) })
        }
        return bar
    }

    /** kind: 0 outline, 1 filled, 2 red (Delete), 3 done (no action). */
    private fun barButton(label: String, kind: Int, click: () -> Unit) = text(label, 12f, when (kind) {
        1 -> c.accentText; 2 -> RED; 3 -> c.accent; else -> c.text }, bold = true).apply {
        gravity = Gravity.CENTER
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dpi(4), 0, dpi(4), 0)
        background = when (kind) {
            1 -> rounded(c.accent, 10f)
            3 -> rounded(0, 10f, c.accent)
            else -> rounded(0, 10f, c.line)
        }
        contentDescription = label
        if (kind != 3) { isClickable = true; setOnClickListener { click() } }
    }

    private fun move(p: Profile) {
        checkpoint()
        if (liveLight == p.id) liveLight = ProfileStore.LIGHT_ID
        if (liveDark == p.id) liveDark = ProfileStore.DARK_ID
        p.dark = !p.dark
        selId = p.id
        render()      // 3.29: no message bar
    }

    // ---- the Undo bar after Move and Delete ----

    private var snackText: String? = null
    private val snackHide = Runnable { snackText = null; if (page == 0) render() }

    private fun snack(msg: String) {
        snackText = msg
        ticker.removeCallbacks(snackHide)
        ticker.postDelayed(snackHide, 5000)
        render()
    }

    private fun hideSnack() { snackText = null; ticker.removeCallbacks(snackHide) }

    private fun snackView(msg: String, withUndo: Boolean = true): View {
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xFF2B323D.toInt(), 10f)
            setPadding(dpi(16), 0, dpi(4), 0)
            elevation = dp(6f)
        }
        bar.addView(text(msg, 13f, 0xFFE6EDF3.toInt()).apply { isSingleLine = true })
        if (!withUndo) { bar.setPadding(dpi(16), 0, dpi(16), 0); return bar }
        bar.addView(text("UNDO", 13f, 0xFFF2A93B.toInt(), bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dpi(14), 0, dpi(14), 0)
            letterSpacing = 0.04f
            isClickable = true
            contentDescription = "Undo"
            setOnClickListener { undo() }
        }, LinearLayout.LayoutParams(WRAP, dpi(40)).apply { leftMargin = dpi(10) })
        return bar
    }

    // ---- New / Copy / Rename / Delete boxes ----

    /** A small box near the top of the screen (so the on-screen keyboard doesn't cover it). */
    private fun popup(content: View, typing: Boolean, widthDp: Int = 480): Dialog {
        val d = Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
        d.setContentView(content)
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            w.attributes = w.attributes.apply { y = dpi(10) }
            if (typing) w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        }
        if (!typing) d.setOnShowListener { hideBarsFn?.invoke(d) }
        d.show()
        d.window?.setLayout(dpi(widthDp), WRAP)
        return d
    }

    private fun popupBox(title: String, sub: String?): LinearLayout {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(c.surface, 14f, c.line)
            setPadding(dpi(18), dpi(14), dpi(18), dpi(14))
        }
        box.addView(text(title, 16f, c.text, bold = true))
        if (sub != null) box.addView(text(sub, 12f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 2))
        return box
    }

    private fun boxButtons(box: LinearLayout, cancel: () -> Unit, okLabel: String, red: Boolean = false, ok: () -> Unit) {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        box.addView(row, lp(MATCH, WRAP, top = 12))
        row.addView(button("Cancel", filled = false) { cancel() })
        row.addView(button(okLabel, filled = true) { ok() }.apply {
            if (red) { background = rounded(0xFFD93A3F.toInt(), 10f); setTextColor(0xFFFFFFFF.toInt()) }
        }, LinearLayout.LayoutParams(WRAP, dpi(44)).apply { leftMargin = dpi(10) })
    }

    /** A name that no keyboard has yet: base, base 2, base 3... */
    private fun uniqueName(base: String): String {
        fun taken(n: String) = profs.any { it.name.equals(n, ignoreCase = true) }
        if (!taken(base)) return base
        var i = 2
        while (taken("$base $i")) i++
        return "$base $i"
    }

    /** + New light / dark keyboard: starts from the picked keyboard if it is in that list, else that list's live one. */
    private fun newBox(dark: Boolean) {
        val sel = profileById(selId)
        val from = if (sel.dark == dark) sel else profileById(liveId(dark))
        makeBox("New ${if (dark) "dark" else "light"} keyboard", "Name it and pick what to start from. A ${if (dark) "light" else "dark"} keyboard works too.",
            uniqueName(if (dark) "My Dark" else "My Light"), dark, from, "Create and edit")
    }

    /** Copy (3.28): name it with the app's own keyboard; the copy goes in the same list and is picked. */
    private fun copyBox(p: Profile) {
        val start = uniqueName((if (p.builtIn) "My ${p.typeName()}" else "${p.name} copy").take(24))
        nameKeyboard("Copy keyboard", "Name for the copy of “${p.name}”. Enter saves.", "Done", start, null, p) { name ->
            checkpoint()
            val np = p.copyAs(name, p.dark)
            profs.add(np)
            selId = np.id
        }
    }

    /** Why a keyboard name can't be used, or null if it can. */
    private fun nameProblem(name: String, selfId: String?): String? = when {
        name.isEmpty() -> "Type a name for it"
        profs.any { it.id != selfId && it.name.equals(name, ignoreCase = true) } -> "There's already a keyboard called $name"
        else -> null
    }

    private fun tidyName(s: String) = s.trim().replace(Regex("\\s+"), " ")

    /** Copy / Rename / + New: a keyboard name typed with the app's own keyboard. */
    private fun nameKeyboard(heading: String, hint: String, okLabel: String, start: String, selfId: String?, kb: Profile, done: (String) -> Unit) {
        typeBox(heading, hint, okLabel, start, 24, kb, check = { nameProblem(tidyName(it), selfId) }) { done(tidyName(it)) }
    }

    /**
     * Typing in Settings (3.29), never with Android's keyboard: a full-screen box with a prompt and the
     * value at the top and, below, the keyboard picked in the Colours list in its own colours, without its
     * Esc / F1-F12 / Del row. The keyboard keeps its shape: its height is what is left under the prompt,
     * and that sets its width (unless the screen is too narrow). Typing goes into the value only, never
     * to the dongle. Enter = OK, Esc (Cancel) closes, Backspace deletes, the cursor keys move.
     *   allow  - which characters can be typed (others are ignored); upper = typed letters become capitals
     *   check  - why the value can't be used (shown in red), or null if it is fine
     */
    private fun typeBox(heading: String, hint: String, okLabel: String, start: String, maxLen: Int,
                        kb: Profile = profileById(selId), allow: (Char) -> Boolean = { true }, upper: Boolean = false,
                        check: (String) -> String? = { null }, done: (String) -> Unit) {
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val sb = StringBuilder(start.take(maxLen))
        var cur = sb.length
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(c.bg)
            setPadding(0, dpi(8), 0, 0)
        }
        // prompt line, then the value with Cancel and OK; as wide as the keyboard less 24 dp each side
        val strip = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(strip, LinearLayout.LayoutParams(MATCH, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val promptLine = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        strip.addView(promptLine, LinearLayout.LayoutParams(MATCH, dpi(22)))
        promptLine.addView(text(heading, 15f, c.text, bold = true).apply { isSingleLine = true }, LinearLayout.LayoutParams(WRAP, WRAP))
        val hintView = text(hint, 12f, c.muted).apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dpi(10), 0, 0, 0)
        }
        promptLine.addView(hintView, LinearLayout.LayoutParams(0, WRAP, 1f))
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        strip.addView(row, LinearLayout.LayoutParams(MATCH, dpi(40)).apply { topMargin = dpi(6) })
        val fieldRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.field, 10f, c.accent, 2)
            setPadding(dpi(12), 0, dpi(12), 0)
            contentDescription = heading
        }
        row.addView(fieldRow, LinearLayout.LayoutParams(0, MATCH, 1f))
        val before = text("", 18f, c.text).apply { isSingleLine = true }
        val caret = View(activity).apply { setBackgroundColor(c.accent) }
        val after = text("", 18f, c.text).apply { isSingleLine = true }
        val count = text("", 12f, c.muted)
        fieldRow.addView(before, LinearLayout.LayoutParams(WRAP, WRAP))
        fieldRow.addView(caret, LinearLayout.LayoutParams(dpi(2), dpi(22)).apply { leftMargin = dpi(1); rightMargin = dpi(1) })
        fieldRow.addView(after, LinearLayout.LayoutParams(WRAP, WRAP))
        fieldRow.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        fieldRow.addView(count)
        fun show() {
            before.text = sb.substring(0, cur)
            after.text = sb.substring(cur)
            count.text = "${sb.length} / $maxLen"
        }
        show()
        fun showHint() { hintView.text = hint; hintView.setTextColor(c.muted) }
        val blink = object : Runnable {
            override fun run() {
                caret.visibility = if (caret.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
                caret.postDelayed(this, 530)
            }
        }
        caret.postDelayed(blink, 530)
        fun ok() {
            val v = sb.toString()
            val msg = check(v)
            if (msg != null) { hintView.text = msg; hintView.setTextColor(RED); return }
            done(v)
            d.dismiss()               // redraws Settings with the change
        }
        row.addView(button("Cancel", filled = false) { d.dismiss() }, LinearLayout.LayoutParams(WRAP, MATCH).apply { leftMargin = dpi(8) })
        row.addView(button(okLabel, filled = true) { ok() }, LinearLayout.LayoutParams(WRAP, MATCH).apply { leftMargin = dpi(8) })

        // the picked keyboard, without its top row
        val area = FrameLayout(activity)
        root.addView(area, LinearLayout.LayoutParams(MATCH, 0, 1f))
        val kv = KeyboardView(activity).apply {
            theme = if (kb.dark) Theme.DARK else Theme.LIGHT
            colours = kb.colours
            borderDp = 8f
            showTopRow = false
            applyFeel(feel)
            showStatus = false
            onOpenSettings = null
            onSend = { bytes ->
                var edited = false        // 3.30: Enter's warning stays until the value is changed
                for (b in bytes) {
                    val code = b.toInt() and 0xFF
                    if (code != 13 && code != 27) edited = true
                    when {
                        code == 13 -> ok()
                        code == 27 -> d.dismiss()
                        code == 8 -> if (cur > 0) { sb.deleteCharAt(cur - 1); cur-- }
                        code == 127 -> if (cur < sb.length) sb.deleteCharAt(cur)
                        code == 130 -> if (cur > 0) cur--
                        code == 131 -> if (cur < sb.length) cur++
                        code == 134 -> cur = 0
                        code == 135 -> cur = sb.length
                        code in 32..126 -> {
                            val ch = if (upper) code.toChar().uppercaseChar() else code.toChar()
                            if (sb.length < maxLen && allow(ch)) { sb.insert(cur, ch); cur++ }
                        }
                    }
                }
                if (edited) showHint()
                caret.visibility = View.VISIBLE
                show()
            }
        }
        area.addView(kv, FrameLayout.LayoutParams(1, 1, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM))
        // Size the keyboard from the height left; its shape (the panel without the top row, plus the
        // border) sets the width. Too wide for the screen: the width decides instead.
        area.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if (r - l == orr - ol && b - t == ob - ot) return@addOnLayoutChangeListener
            val m = dp(8f)
            val pw = KeyboardView.MINI_PANEL.width()
            val ph = KeyboardView.MINI_PANEL.height()
            val availW = (r - l).toFloat()
            val availH = (b - t).toFloat() - dpi(8)
            var s = (availH - 2 * m) / ph
            if (pw * s + 2 * m > availW) s = (availW - 2 * m) / pw
            val kw = (pw * s + 2 * m).toInt()
            val kh = (ph * s + 2 * m).toInt()
            area.post {
                kv.layoutParams = FrameLayout.LayoutParams(kw, kh, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dpi(8) }
                strip.layoutParams = (strip.layoutParams as LinearLayout.LayoutParams).apply { width = maxOf(dpi(240), kw - dpi(48)) }
            }
        }
        d.setContentView(root)
        d.setOnShowListener { hideBarsFn?.invoke(d) }
        d.setOnDismissListener { caret.removeCallbacks(blink); render() }
        coverScreen(d)
        d.show()
    }

    private fun makeBox(title: String, sub: String, startName: String, startDark: Boolean, startFrom: Profile, okLabel: String) {
        var dlg: Dialog? = null
        var darkPick = startDark
        var from = startFrom
        val box = popupBox(title, sub)
        val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        box.addView(line, lp(MATCH, dpi(44), top = 12))
        // 3.29: the name is typed with the app's own keyboard (tap the box), never Android's
        var name = startName
        val edit = text(name, 16f, c.text).apply {
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.field, 9f, c.line)
            setPadding(dpi(12), 0, dpi(12), 0)
            contentDescription = "Keyboard name, tap to change"
        }
        line.addView(edit, LinearLayout.LayoutParams(0, MATCH, 1f))
        val typeBox = FrameLayout(activity)
        line.addView(typeBox, LinearLayout.LayoutParams(dpi(150), dpi(42)).apply { leftMargin = dpi(10) })
        fun drawType() {
            typeBox.removeAllViews()
            typeBox.addView(choice(listOf("Light", "Dark"), if (darkPick) 1 else 0, 13f) { i -> darkPick = i == 1; drawType() },
                FrameLayout.LayoutParams(MATCH, MATCH))
        }
        drawType()
        box.addView(label("Start from"), lp(WRAP, WRAP, top = 10))
        val rows = (profs.size + 2) / 3
        val gridScroll = ScrollView(activity)
        box.addView(gridScroll, lp(MATCH, dpi(minOf(rows, 2) * 46 - 6), top = 4))
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        gridScroll.addView(grid, FrameLayout.LayoutParams(MATCH, WRAP))
        fun drawGrid() {
            grid.removeAllViews()
            var r: LinearLayout? = null
            profs.forEachIndexed { i, p ->
                if (i % 3 == 0) {
                    val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    r = l
                    grid.addView(l, lp(MATCH, dpi(40), top = if (i == 0) 0 else 6))
                }
                r!!.addView(startChip(p, p.id == from.id) { from = p; drawGrid() },
                    LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i % 3 != 0) leftMargin = dpi(6) })
            }
            val rem = profs.size % 3
            if (rem != 0) repeat(3 - rem) { r!!.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(6) }) }
        }
        drawGrid()
        val err = text("", 12f, RED).apply { visibility = View.GONE }
        box.addView(err, lp(MATCH, WRAP, top = 6))
        fun ok() {
            val msg = nameProblem(tidyName(name), null)
            if (msg != null) { err.text = msg; err.visibility = View.VISIBLE; return }
            dlg?.dismiss()
            checkpoint()
            val p = from.copyAs(tidyName(name), darkPick)
            profs.add(p)
            openEditor(p.id)
        }
        edit.isClickable = true
        edit.setOnClickListener {
            typeBox("Keyboard name", "Name for the new keyboard. Enter saves.", "Done", name, 24, from) { v ->
                name = tidyName(v)
                edit.text = name
                err.visibility = View.GONE
            }
        }
        boxButtons(box, { dlg?.dismiss() }, okLabel) { ok() }
        dlg = popup(box, typing = false, widthDp = 560)
    }

    private fun startChip(p: Profile, on: Boolean, click: () -> Unit): View {
        val chip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(6), 0, dpi(8), 0)
            background = rounded(if (on) c.raised else c.bg, 9f, if (on) c.accent else c.line, if (on) 2 else 1)
            isClickable = true
            contentDescription = "Start from ${p.name}" + if (on) ", chosen" else ""
            setOnClickListener { click() }
        }
        chip.addView(miniKeys(p), LinearLayout.LayoutParams(WRAP, dpi(28)))
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(8), 0, 0, 0) }
        chip.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text(p.name, 12f, c.text, bold = true).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        words.addView(text(p.typeName(), 10f, c.muted))
        return chip
    }

    /** Rename (3.28): with the app's own keyboard. */
    private fun renameBox(p: Profile) {
        nameKeyboard("Rename keyboard", "New name for “${p.name}”. Enter saves.", "Done", p.name, p.id, p) { name ->
            if (name != p.name) { checkpoint(); p.name = name }
        }
    }

    private fun deleteBox(p: Profile) {
        if (p.builtIn) return
        var dlg: Dialog? = null
        val box = popupBox("Delete ${p.name}?", "Are you sure? Its colours go with it. You can still Undo straight afterwards.")
        boxButtons(box, { dlg?.dismiss() }, "Delete", red = true) {
            dlg?.dismiss()
            checkpoint()
            profs.remove(p)
            if (liveLight == p.id) liveLight = ProfileStore.LIGHT_ID
            if (liveDark == p.id) liveDark = ProfileStore.DARK_ID
            selId = liveId(p.dark)
            render()      // 3.29: no message bar
        }
        dlg = popup(box, typing = false, widthDp = 480)
    }

    // ---------------- The colour box ----------------
    // Tap the colour square in the colour editor: a colour square (colour left to right, paler downwards) and a
    // brightness slider, a before / after sample, the hex code, quick colours and the contrast check.

    private var inBox = false                  // the colour box is open (its changes are one Undo step)

    /** Type a colour's hex code with the app's own keyboard (3.29): six of 0-9 / A-F. */
    private fun hexBox(start: String, done: (Int) -> Unit) {
        typeBox("Hex colour", "Six of 0-9 and A-F, e.g. 2F6FDB", "Done", start, 6,
            allow = { it in '0'..'9' || it in 'A'..'F' }, upper = true,
            check = { if (it.length == 6) null else "A colour code is 6 characters" }) { v ->
            v.toLongOrNull(16)?.let { done((0xFF000000L or it).toInt()) }
        }
    }

    private fun colourBox(title: String) {
        val p = curPart()
        val original = getCol(p)
        val other = if (selGroup == "outside" || selGroup == "panel") null else getCol(1 - p)
        checkpoint()
        inBox = true
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(original, hsv)
        var dlg: Dialog? = null
        val box = popupBox(title, null)
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(row, lp(MATCH, WRAP, top = 10))
        val square = ColourSquare(activity, ColourSquare.SQUARE)
        val bar = ColourSquare(activity, ColourSquare.BRIGHTNESS)
        row.addView(square, LinearLayout.LayoutParams(dpi(200), dpi(200)))
        row.addView(bar, LinearLayout.LayoutParams(dpi(36), dpi(200)).apply { leftMargin = dpi(14) })
        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dpi(16) })

        info.addView(label("Before · after"))
        val samples = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        info.addView(samples, lp(MATCH, dpi(44), top = 3))
        fun sample(col: Int, isLeft: Boolean) = text(if (other == null) "" else "Aa", 18f, 0, bold = true).apply {
            gravity = Gravity.CENTER
            val r = dp(9f)
            background = GradientDrawable().apply {
                cornerRadii = if (isLeft) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                setColor(col)
            }
        }
        fun paint(v: TextView, col: Int) {
            val bg = if (other == null || p == 0) col else other
            val fg = if (other == null) col else if (p == 0) other else col
            (v.background as GradientDrawable).setColor(bg)
            v.setTextColor(fg)
        }
        val before = sample(original, true); paint(before, original)
        val after = sample(original, false)
        samples.addView(before, LinearLayout.LayoutParams(0, MATCH, 1f))
        samples.addView(after, LinearLayout.LayoutParams(0, MATCH, 1f))

        val hexLine = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        info.addView(hexLine, lp(MATCH, dpi(38), top = 8))
        val hex = text("", 15f, c.text).apply {
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            gravity = Gravity.CENTER
            background = rounded(c.field, 9f, c.line)
            setPadding(dpi(4), 0, dpi(4), 0)
            isClickable = true
            contentDescription = "Hex colour, tap to type it"
        }
        hexLine.addView(hex, LinearLayout.LayoutParams(dpi(96), MATCH))
        val rgbText = text("", 12f, c.muted).apply { typeface = Typeface.MONOSPACE; isSingleLine = true }
        hexLine.addView(rgbText, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dpi(8) })

        val sw = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        info.addView(sw, lp(WRAP, WRAP, top = 8))
        val swViews = ArrayList<Pair<View, Int>>()
        val contrast = text("", 12f, c.muted)
        var busy = false
        fun showCol(col: Int, fromHex: Boolean) {
            busy = true
            square.setHsv(hsv[0], hsv[1], hsv[2])
            bar.setHsv(hsv[0], hsv[1], hsv[2])
            paint(after, col)
            if (!fromHex) hex.setText(String.format("#%06X", col and 0xFFFFFF))
            rgbText.text = "R ${(col shr 16) and 255}  G ${(col shr 8) and 255}  B ${col and 255}"
            for ((v, sc) in swViews) v.background = rounded(sc, 6f, if ((sc and 0xFFFFFF) == (col and 0xFFFFFF)) c.text else c.line, 2)
            if (other != null) {
                val r = KeyColours.contrast(col, other)
                contrast.text = "Contrast " + String.format("%.1f:1", r) + when { r >= 4.5 -> " · clear"; r >= 3.0 -> " · fair"; else -> " · hard to see" }
                contrast.setTextColor(if (r < 3.0) RED else c.muted)
            }
            busy = false
        }
        fun pick(col: Int, fromHex: Boolean = false) {
            setCol(col)
            showCol(col, fromHex)
        }
        for (r in 0..1) {
            val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            sw.addView(l, lp(WRAP, dpi(26), top = if (r == 0) 0 else 5))
            for (i in 0..4) {
                val col = swatchColours[r * 5 + i]
                val v = View(activity).apply {
                    isClickable = true
                    contentDescription = String.format("#%06X", col and 0xFFFFFF)
                    setOnClickListener { android.graphics.Color.colorToHSV(col, hsv); pick(col) }
                }
                l.addView(v, LinearLayout.LayoutParams(dpi(26), dpi(26)).apply { if (i > 0) leftMargin = dpi(5) })
                swViews.add(v to col)
            }
        }
        if (other != null) info.addView(contrast, lp(WRAP, WRAP, top = 8))

        square.onPick = { h, s -> hsv[0] = h; hsv[1] = s; pick(android.graphics.Color.HSVToColor(hsv)) }
        bar.onPick = { _, v -> hsv[2] = v; pick(android.graphics.Color.HSVToColor(hsv)) }
        // 3.29: the code is typed with the app's own keyboard
        hex.setOnClickListener {
            hexBox(String.format("%06X", getCol(p) and 0xFFFFFF)) { col ->
                android.graphics.Color.colorToHSV(col, hsv)
                pick(col)
            }
        }
        showCol(original, false)

        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        box.addView(buttons, lp(MATCH, WRAP, top = 12))
        buttons.addView(button("Cancel", filled = false) {
            // back to the colour it had, and forget the Undo step this box made
            setCol(original)
            if (undoStack.isNotEmpty()) undoStack.removeAt(undoStack.size - 1)
            dlg?.dismiss()
        })
        buttons.addView(button("Done", filled = true) { dlg?.dismiss() }, LinearLayout.LayoutParams(WRAP, dpi(44)).apply { leftMargin = dpi(10) })
        val d = popup(box, typing = false, widthDp = 600)
        dlg = d
        d.setOnDismissListener { inBox = false; cpKey = null; render() }
    }

    // ---------------- Typing (3.17) ----------------
    // One letter layout for every keyboard: QWERTY, QWERTZ or AZERTY. Tap a card and it is used straight away.

    private fun typingPage(area: LinearLayout) {
        val cards = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        area.addView(cards, lp(MATCH, 0, 1f))
        LetterLayout.NAMES.forEachIndexed { i, name ->
            cards.addView(layoutCard(name), LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i > 0) leftMargin = dpi(10) })
        }
        area.addView(text("Only the letters move: orange = a different place from QWERTY. Your Sym symbols and colours stay on the same keys.", 12f, c.muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP, top = 8))
    }

    private fun layoutCard(name: String): View {
        val on = name == draft.layout
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (on) c.raised else c.surface, 14f, if (on) c.accent else c.line, if (on) 2 else 1)
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            isClickable = true
            contentDescription = "$name letter layout" + if (on) ", in use" else ""
            setOnClickListener {
                if (draft.layout != name) {
                    checkpoint()
                    draft = draft.copy(layout = name)
                    LetterLayout.current = name
                    render()      // 3.29: no message bar
                }
            }
        }
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        card.addView(top)
        top.addView(text(name, 20f, c.text, bold = true).apply { letterSpacing = 0.04f }, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (on) top.addView(text("IN USE", 11f, c.accentText, bold = true).apply {
            background = rounded(c.accent, 6f)
            setPadding(dpi(8), dpi(2), dpi(8), dpi(2))
            letterSpacing = 0.05f
        })
        card.addView(text(LetterLayout.countries(name), 12f, c.muted).apply {
            setLineSpacing(0f, 1.15f); maxLines = 2
        }, lp(MATCH, WRAP, top = 4))

        // the letter rows, on a dark panel; letters in a different place from QWERTY in orange
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF0E1116.toInt(), 9f, 0xFF2A2F37.toInt())
            setPadding(dpi(6), dpi(6), dpi(6), dpi(6))
        }
        card.addView(panel, lp(MATCH, WRAP, top = 8))
        val qwerty = LetterLayout.rows("QWERTY")
        LetterLayout.rows(name).forEachIndexed { r, row ->
            val line = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dpi(listOf(0, 9, 22)[r]), 0, 0, 0)
            }
            panel.addView(line, lp(MATCH, dpi(22), top = if (r == 0) 0 else 3))
            row.forEachIndexed { i, ch ->
                val moved = ch != qwerty[r][i]
                line.addView(text(ch.uppercaseChar().toString(), 11f, if (moved) 0xFFF2A93B.toInt() else 0xFFE6EDF3.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = rounded(if (moved) 0xFF3A2A10.toInt() else 0xFF222933.toInt(), 4f)
                }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i > 0) leftMargin = dpi(3) })
            }
            // keep the keys the same width on every row
            repeat(10 - row.length) { line.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(3) }) }
        }
        card.addView(text(LetterLayout.note(name), 11f, c.muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP, top = 8))
        return card
    }

    // ---------------- Moving the Sym symbols (3.17) ----------------
    // The keyboard full size on the Sym layer. Drag a symbol onto another number or letter key to swap them;
    // each symbol takes its own key and legend colours with it. Copy places… takes another keyboard's layout.

    private fun moveBox() {
        val p = ed
        checkpoint()                                // the whole session is one step for Settings' Undo
        val startSym = p.colours.sym.clone()
        val steps = ArrayList<KeyColours>()         // Undo inside the box
        val d = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val box = FrameLayout(activity)
        val kv = KeyboardView(activity).apply {
            theme = if (p.dark) Theme.DARK else Theme.LIGHT
            colours = p.colours
            statusDot = 1
            moveMode = true
            haptics = false
            setPreviewState(shift = false, capsOn = false, ctrl = false, sym = true)
        }
        box.addView(kv, FrameLayout.LayoutParams(MATCH, MATCH))

        // the bar across the top
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xF5161B22.toInt(), 12f, 0xFFF2A93B.toInt())
            setPadding(dpi(14), 0, dpi(6), 0)
            elevation = dp(6f)
        }
        box.addView(bar, FrameLayout.LayoutParams(MATCH, dpi(48), Gravity.TOP).apply {
            leftMargin = dpi(28); rightMargin = dpi(28); topMargin = dpi(10)
        })
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        bar.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        words.addView(text("Moving symbols · ${p.name}", 14f, 0xFFE6EDF3.toInt(), bold = true).apply {
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val count = text("", 11f, 0xFF9AA7B7.toInt()).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        words.addView(count)
        fun moveBtn(label: String, filled: Boolean, click: () -> Unit) = text(label, 12f, if (filled) 0xFF1A1205.toInt() else 0xFFE6EDF3.toInt(), bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dpi(12), 0, dpi(12), 0)
            background = if (filled) rounded(0xFFF2A93B.toInt(), 8f) else rounded(0, 8f, 0xFF2C3540.toInt())
            isClickable = true
            contentDescription = label
            setOnClickListener { click() }
        }
        val undoV = moveBtn("Undo", false) {}
        fun refresh() {
            val n = p.colours.symMoved()
            count.text = if (n == 0) "Drag a symbol onto another key to swap them"
                else "$n ${if (n == 1) "key" else "keys"} not in the original place · drag again to keep going"
            undoV.alpha = if (steps.isEmpty()) 0.35f else 1f
            undoV.isEnabled = steps.isNotEmpty()
            kv.invalidate()
        }
        fun change(fn: () -> Unit) {
            steps.add(p.colours.copy())
            fn()
            commit()
            refresh()
        }
        kv.onMoveSwap = { a, b -> change { p.colours.swapSym(a, b) } }
        undoV.setOnClickListener {
            if (steps.isNotEmpty()) {
                val last = steps.removeAt(steps.size - 1)
                p.colours = last
                kv.colours = last
                commit()
                refresh()
            }
        }
        bar.addView(moveBtn("Copy places…", false) {
            copyPlacesBox(p) { src ->
                change { p.colours.placeSyms(src.colours.sym) }
            }
        }, LinearLayout.LayoutParams(WRAP, dpi(34)).apply { leftMargin = dpi(8) })
        bar.addView(moveBtn("Reset", false) {
            if (p.colours.symMoved() > 0) change { p.colours.placeSyms(KeyColours.DEFAULT_SYM.toCharArray()) }
        }, LinearLayout.LayoutParams(WRAP, dpi(34)).apply { leftMargin = dpi(8) })
        bar.addView(undoV, LinearLayout.LayoutParams(WRAP, dpi(34)).apply { leftMargin = dpi(8) })
        bar.addView(moveBtn("Done moving", true) { d.dismiss() }, LinearLayout.LayoutParams(WRAP, dpi(36)).apply { leftMargin = dpi(8) })
        refresh()

        d.setContentView(box)
        d.setOnShowListener { hideBarsFn?.invoke(d) }
        d.setOnDismissListener {
            // nothing changed: forget the Undo step this box made
            if (p.colours.sym.contentEquals(startSym) && steps.isEmpty() && undoStack.isNotEmpty()) undoStack.removeAt(undoStack.size - 1)
            render()
        }
        coverScreen(d)
        d.show()
    }

    /** Pick another keyboard whose symbol places to copy. */
    private fun copyPlacesBox(target: Profile, done: (Profile) -> Unit) {
        val others = profs.filter { it.id != target.id }
        if (others.isEmpty()) return
        var dlg: Dialog? = null
        var pick: Profile? = null
        val box = popupBox("Copy symbol places from…",
            "Only where the symbols sit is copied. Every symbol keeps its key and legend colours from ${target.name}.")
        val gridScroll = ScrollView(activity)
        val rows = (others.size + 1) / 2
        box.addView(gridScroll, lp(MATCH, dpi(minOf(rows, 3) * 52 - 6), top = 10))
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        gridScroll.addView(grid, FrameLayout.LayoutParams(MATCH, WRAP))
        val okBtn = button("Copy places", filled = true) {}
        fun draw() {
            grid.removeAllViews()
            var line: LinearLayout? = null
            others.forEachIndexed { i, o ->
                if (i % 2 == 0) {
                    val l = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    line = l
                    grid.addView(l, lp(MATCH, dpi(46), top = if (i == 0) 0 else 6))
                }
                val on = pick?.id == o.id
                val n = o.colours.symMoved()
                val chip = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpi(8), 0, dpi(8), 0)
                    background = rounded(if (on) c.raised else c.bg, 9f, if (on) c.accent else c.line, if (on) 2 else 1)
                    isClickable = true
                    contentDescription = "Copy from ${o.name}" + if (on) ", chosen" else ""
                    setOnClickListener { pick = o; draw() }
                }
                chip.addView(miniKeys(o), LinearLayout.LayoutParams(WRAP, dpi(28)))
                val w = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(8), 0, 0, 0) }
                chip.addView(w, LinearLayout.LayoutParams(0, WRAP, 1f))
                w.addView(text(o.name, 13f, c.text, bold = true).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
                w.addView(text(o.typeName() + " · " + (if (n == 0) "original places" else "$n keys moved"), 11f, c.muted))
                line!!.addView(chip, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (i % 2 == 1) leftMargin = dpi(6) })
            }
            if (others.size % 2 == 1) line!!.addView(View(activity), LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dpi(6) })
            okBtn.alpha = if (pick == null) 0.4f else 1f
        }
        draw()
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        box.addView(buttons, lp(MATCH, WRAP, top = 12))
        buttons.addView(button("Cancel", filled = false) { dlg?.dismiss() })
        okBtn.setOnClickListener {
            val src = pick ?: return@setOnClickListener
            dlg?.dismiss()
            done(src)
        }
        buttons.addView(okBtn, LinearLayout.LayoutParams(WRAP, dpi(44)).apply { leftMargin = dpi(10) })
        dlg = popup(box, typing = false, widthDp = 560)
    }

    companion object {
        /** The sections of the list down the left. */
        private val SECTIONS = listOf("colours", "vibrate", "repeat", "layout", "legends", "mods", "ctrl", "conn")
    }
}
