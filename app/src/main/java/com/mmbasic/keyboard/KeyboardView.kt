package com.mmbasic.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.media.AudioAttributes
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------- Key definitions ----------------

enum class Mod { SHIFT, SYM, CTRL, CURSOR }
enum class Side { LEFT, RIGHT }

sealed class Kind {
    data class Letter(val c: Char) : Kind()               // lower-case
    data class Digit(val c: Char) : Kind()
    data class Code(val code: Int, val label: String) : Kind()   // Esc, Del, Bksp, Space
    data class FKey(val n: Int) : Kind()
    data class Enter(val top: Boolean) : Kind()
    data class ModKey(val mod: Mod, val side: Side) : Kind()
    object Caps : Kind()
    data class Panel(val code: Int, val label: String) : Kind()  // Cursor-screen keys
}

class KeyDef(val id: String, val kind: Kind, val cell: RectF)

/** How a key looks right now (null = hidden). */
class Look(
    val frame: RectF,
    val label: String,
    val fontSize: Float,
    val bold: Boolean,
    val bg: Int,
    val fg: Int,
    val opacity: Float,
    val radii: FloatArray,            // TL, TR, BR, BL
    val shadow: Boolean,
    val capsDot: Int?,
    val enabled: Boolean,
    val shiftIcon: Boolean = false,      // draw the Shift arrow instead of a label
    val iconFilled: Boolean = false,     // solid symbol while Shift is held / Backspace is pressed
    val bkspIcon: Boolean = false,       // draw the Backspace symbol instead of a label
    val tabIcon: Int = 0,                // 1 = Tab (Tab ->|), 2 = Shift-Tab (|<- shift Tab)
    val arrowDeg: Int = -1,              // cursor arrow: 0 right, 90 down, 180 left, 270 up (-1 none)
    val gearIcon: Boolean = false,       // Del while Ctrl is held: the settings gear
    val outline: Boolean = false,        // settings preview: dashed outline on the keys being coloured
    val ticked: Boolean = false,         // settings preview: solid ring on keys picked to colour together
    val corner: String = "",             // move mode: the key's own letter or digit, small, top-left
    val cornerColor: Int = 0,
    val cornerRight: Boolean = false,    // Legends (3.20): the Sym symbol in the top-right corner instead
    val cornerSize: Float = 10f,
    val labelDy: Float = 0f,             // move the main legend down a little to make room for the corner
    val lights: Int = -1,                // lock lights (3.20): -1 none, else how many of the two are lit
    val lightOn: Int = 0,
    val lightOff: Int = 0,
)

class Theme(
    val bg: Int, val key: Int, val keyText: Int, val fn: Int, val mod: Int, val modText: Int,
    val accent: Int, val accentText: Int, val enter: Int, val enterPressed: Int, val warn: Int,
    val status: Int, val ok: Int, val dotOff: Int, val pressed: Int,
    // Around the keyboard panel, and the gear button that sits there
    val outside: Int, val gearBg: Int, val gearFg: Int,
) {
    companion object {
        val DARK = Theme(
            0xFF0E1116.toInt(), 0xFF222933.toInt(), 0xFFE6EDF3.toInt(), 0xFF2B323D.toInt(),
            0xFF36404D.toInt(), 0xFFE6EDF3.toInt(), 0xFFF2A93B.toInt(), 0xFF1A1205.toInt(),
            0xFF2F6FDB.toInt(), 0xFF4A84E6.toInt(), 0xFFFF8A80.toInt(), 0xFF9AA7B7.toInt(),
            0xFF3FB950.toInt(), 0xFF55606E.toInt(), 0xFF465264.toInt(),
            0xFF2A2F37.toInt(), 0xFF3A414B.toInt(), 0xFFC9D3DE.toInt())
        val LIGHT = Theme(
            0xFFD1D5DB.toInt(), 0xFFFFFFFF.toInt(), 0xFF111418.toInt(), 0xFFE9ECF0.toInt(),
            0xFFAAB3BF.toInt(), 0xFF111418.toInt(), 0xFFE39A2D.toInt(), 0xFF1A1205.toInt(),
            0xFF2563EB.toInt(), 0xFF3B74F0.toInt(), 0xFFB42318.toInt(), 0xFF3E4651.toInt(),
            0xFF1A7F37.toInt(), 0xFF7F8894.toInt(), 0xFFC3CBD6.toInt(),
            0xFF000000.toInt(), 0xFF1F242B.toInt(), 0xFFE6EDF3.toInt())
    }
}

// ---------------- Layout (same geometry as the canvas design) ----------------

object Layout {
    const val W = 844f
    const val H = 390f
    const val GAP = 6f
    private const val LEFT = 47f
    private const val PITCH = (750f + 6f) / 11.5f
    const val ROW_H = 52f
    private const val TOP_ROW_H = 33f
    const val MOD_SCALE = 0.8f
    // Rounded panel behind the keys, and the gear button just above its top-left corner
    // (deeper at the top, to hold the connection dot in its top-right corner)
    val panelRect = RectF(37f, 17f, 807f, 377f)
    const val PANEL_RADIUS = 18f
    // Border around the panel, in dp: the same on all four sides where the screen allows
    const val BORDER_DP = 24f

    private const val Y_TOP = 36f
    private const val Y_NUM = 83f
    private const val Y_Q = 141f
    private const val Y_A = 199f
    private const val Y_Z = 257f
    private const val Y_BOTTOM = 315f

    private sealed class Item {
        class Space(val w: Float) : Item()
        class K(val id: String, val kind: Kind, val w: Float, val h: Float? = null) : Item()
    }

    private fun row(items: List<Item>, y: Float, h: Float): List<KeyDef> {
        var u = 0f
        val out = ArrayList<KeyDef>()
        for (item in items) {
            when (item) {
                is Item.Space -> u += item.w
                is Item.K -> {
                    val x = LEFT + u * PITCH
                    out.add(KeyDef(item.id, item.kind, RectF(x, y, x + item.w * PITCH - GAP, y + (item.h ?: h))))
                    u += item.w
                }
            }
        }
        return out
    }

    val allKeys: List<KeyDef> = build()

    private fun build(): List<KeyDef> {
        val keys = ArrayList<KeyDef>()
        val wg = 0.12f

        // Top row: Esc, F1-F12 in three groups of four, Del
        val ew = (50f + GAP) / PITCH
        val fw = (11.5f - 0.5f - 2 * ew - 4 * wg) / 12f
        val top = arrayListOf<Item>(Item.Space(0.25f), Item.K("esc", Kind.Code(27, "Esc"), ew), Item.Space(wg))
        for (n in 1..12) {
            if (n == 5 || n == 9) top.add(Item.Space(wg))
            top.add(Item.K("f$n", Kind.FKey(n), fw))
        }
        top += listOf(Item.Space(wg), Item.K("del", Kind.Code(127, "Del"), ew), Item.Space(0.25f))
        keys += row(top, Y_TOP, TOP_ROW_H)

        // Number row
        val num = arrayListOf<Item>(Item.Space(0.25f))
        for (c in "1234567890") num.add(Item.K("d$c", Kind.Digit(c), 1f))
        num += listOf(Item.K("bksp", Kind.Code(8, "Bksp"), 1f), Item.Space(0.25f))
        keys += row(num, Y_NUM, ROW_H)

        // QWERTY row
        val q = arrayListOf<Item>(Item.Space(0.75f))
        for (c in "qwertyuiop") q.add(Item.K("l$c", Kind.Letter(c), 1f))
        q += listOf(Item.Space(0.75f))
        keys += row(q, Y_Q, ROW_H)

        // ASD row with Caps Lock and the upper half of Enter (reaching down through the gap)
        val a = arrayListOf<Item>(Item.Space(0.25f), Item.K("caps", Kind.Caps, 0.88f), Item.Space(wg))
        for (c in "asdfghjkl") a.add(Item.K("l$c", Kind.Letter(c), 1f))
        a += listOf(Item.Space(wg), Item.K("enterTop", Kind.Enter(true), 0.88f, ROW_H + GAP), Item.Space(0.25f))
        keys += row(a, Y_A, ROW_H)

        // ZXC row: both Shift keys (the right one ends under L) and the lower half of Enter
        val z = arrayListOf<Item>(Item.Space(0.25f), Item.K("shiftL", Kind.ModKey(Mod.SHIFT, Side.LEFT), 1.38f), Item.Space(wg))
        for (c in "zxcvbnm") z.add(Item.K("l$c", Kind.Letter(c), 1f))
        z += listOf(Item.Space(wg), Item.K("shiftR", Kind.ModKey(Mod.SHIFT, Side.RIGHT), 1.38f), Item.Space(wg),
            Item.K("enterBottom", Kind.Enter(false), 0.88f), Item.Space(0.25f))
        keys += row(z, Y_Z, ROW_H)

        // Bottom row: Sym Ctrl Cursor | Space (C to N) | Cursor Ctrl Sym
        val rw = (3f - 0.36f) / 3f
        val sw = 3.75f - 0.25f - 0.36f - 2 * rw
        val bottom = listOf(
            Item.Space(0.25f), Item.K("symL", Kind.ModKey(Mod.SYM, Side.LEFT), sw), Item.Space(wg),
            Item.K("ctrlL", Kind.ModKey(Mod.CTRL, Side.LEFT), rw), Item.Space(wg),
            Item.K("cursorL", Kind.ModKey(Mod.CURSOR, Side.LEFT), rw), Item.Space(wg),
            Item.K("space", Kind.Code(32, "Space"), 4f), Item.Space(wg),
            Item.K("cursorR", Kind.ModKey(Mod.CURSOR, Side.RIGHT), rw), Item.Space(wg),
            Item.K("ctrlR", Kind.ModKey(Mod.CTRL, Side.RIGHT), rw), Item.Space(wg),
            Item.K("symR", Kind.ModKey(Mod.SYM, Side.RIGHT), sw), Item.Space(0.25f),
        )
        keys += row(bottom, Y_BOTTOM, ROW_H)

        // Cursor screen: Home/End/PgUp/PgDn diamond, Tab pair, arrow diamond
        fun pk(id: String, code: Int, label: String, x: Float, y: Float, w: Float = 72f, h: Float = 72f) =
            KeyDef(id, Kind.Panel(code, label), RectF(x, y, x + w, y + h))
        // Two diamonds of four keys, a little larger than a letter key (about 60 x 52).
        // Their centres are where they always were; the Up/Down gap lines up with the
        // gap between Tab and Shift-Tab (y = 159).
        val kw = 64f          // key width
        val kh = 56f          // key height
        val g = 10f           // gap to the side keys
        val gv = 22f          // gap between Up and Down (and Pg Up / Pg Dn): same as Tab / Shift-Tab
        val cy = 159f
        fun diamond(cx: Float, ids: List<Triple<String, Int, String>>): List<KeyDef> {
            val (l, u, d) = Triple(ids[0], ids[1], ids[2]); val r = ids[3]
            return listOf(
                pk(l.first, l.second, l.third, cx - kw / 2 - g - kw, cy - kh / 2, kw, kh),
                pk(u.first, u.second, u.third, cx - kw / 2, cy - gv / 2 - kh, kw, kh),
                pk(d.first, d.second, d.third, cx - kw / 2, cy + gv / 2, kw, kh),
                pk(r.first, r.second, r.third, cx + kw / 2 + g, cy - kh / 2, kw, kh),
            )
        }
        keys += diamond(169f, listOf(Triple("home", 134, "Home"), Triple("pgup", 136, "Pg Up"),
            Triple("pgdn", 137, "Pg Dn"), Triple("end", 135, "End")))
        keys += listOf(
            pk("tab", 9, "Tab ⇥", 362f, 94f, 120f, 54f),
            pk("stab", 159, "⇤ ⇧ Tab", 362f, 170f, 120f, 54f),
        )
        keys += diamond(675f, listOf(Triple("left", 130, "←"), Triple("up", 128, "↑"),
            Triple("down", 129, "↓"), Triple("right", 131, "→")))
        return keys
    }
}

// ---------------- The keyboard view: state, behaviour, drawing, touch ----------------

@SuppressLint("ViewConstructor")
/** The tablet's or phone's battery (3.27), kept up to date by MainActivity; every keyboard view reads it. */
object Battery {
    @Volatile var pct = -1          // -1 = not known yet (nothing shown)
    @Volatile var charging = false
}

class KeyboardView(context: Context) : View(context) {

    enum class Layer { NORMAL, SHIFT, SYM, CTRL, CURSOR }
    private class Hold(val pointer: Int, val side: Side)

    var theme: Theme = Theme.DARK
        set(v) { field = v; invalidate() }
    /** The key colours for the current style (Settings > Colours). */
    var colours: KeyColours = KeyColours.defaults(true)
        set(v) { field = v; invalidate() }
    /** Border around the panel, in dp (smaller in the settings preview). */
    var borderDp = Layout.BORDER_DP

    // ---- preview mode (Settings > Colours): a touch picks a colour instead of typing ----
    var previewMode = false
    /** Full-size preview: tapping Shift, Ctrl or Caps shows their held / lit colours. */
    var previewToggles = false
    /** Called with the tapped key's colour group and, if it can have its own colours, its name. */
    var onPreviewTap: ((String, String?) -> Unit)? = null
    /** Return true for the keys to outline (group, own name). Also asked for "panel" and "outside". */
    var previewOutline: ((String, String?) -> Boolean)? = null
    /** Return true for keys ticked to be coloured together (solid ring). */
    var previewTicked: ((String, String?) -> Boolean)? = null

    /** Show Shift, Ctrl, Sym or Cursor held, or Caps Lock on, without anyone touching the keys. */
    fun setPreviewState(shift: Boolean, capsOn: Boolean, ctrl: Boolean, sym: Boolean = false, cursor: Boolean = false) {
        holds.clear()
        if (cursor) {
            holds[Mod.CURSOR] = Hold(-1, Side.LEFT)       // the Cursor screen
        } else {
            if (shift) holds[Mod.SHIFT] = Hold(-1, Side.LEFT)
            if (ctrl) holds[Mod.CTRL] = Hold(-1, Side.LEFT)
            if (sym) holds[Mod.SYM] = Hold(-1, Side.LEFT)
        }
        caps = capsOn
        invalidate()
    }
    // ---- Settings › Look & Feel (3.20), for every keyboard ----
    /** 0 single legend, 1 the Sym symbol small in the top-left corner of letter and number keys, 2 top-right. */
    var legendMode = 0
        set(v) { field = v; invalidate() }
    /** How each modifier works: 0 Hold, 1 Tap (next key only), 2 Tap ×2 (twice locks). Index = Mod.ordinal. */
    val modModes = IntArray(4)
    /** While Ctrl is on: show ^ on letter, number and function keys; letters always upper case or following Shift / Caps. */
    var caretLetters = true
    var caretDigits = true
    var caretF = true
    var caretUpper = true
    /** Settings preview of the lock lights: -1 as normal, 0 show them off, 2 show them lit, on all four modifiers. */
    var previewLock = -1
        set(v) { field = v; invalidate() }

    /** Take everything from Settings › Look & Feel. */
    fun applyFeel(f: Feel) {
        haptics = f.vibrate
        hapticStrength = f.intensity
        repeatDelayMs = f.repeatDelay.toLong()
        repeatRate = f.repeatRate
        for (m in Mod.values()) modModes[m.ordinal] = f.modeOf(m)
        latched.keys.removeAll { modModes[it.ordinal] == 0 }      // a modifier set back to Hold can't stay tapped on
        caretLetters = f.caretLetters
        caretDigits = f.caretDigits
        caretF = f.caretF
        caretUpper = f.caretUpper
        legendMode = f.legend
        invalidate()
    }

    var haptics = true
    var hapticStrength = 70          // 10..100 %
    var repeatDelayMs = 500L         // hold this long before a key starts repeating
    var repeatRate = 20              // repeats per second after that
    var onSend: ((ByteArray) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    /** Return false to pause repeats while the link is backed up. */
    var canRepeat: (() -> Boolean)? = null
    var statusDot = 0   // 0 = connecting, 1 = connected, 2 = offline
        set(v) { field = v; invalidate() }
    var busy = false    // keys waiting for the Pico's confirmation (3.31: redraws when it changes)
        set(v) { if (field != v) { field = v; invalidate() } }
    /** How the dongle is reached: 0 Wi-Fi, 1 Bluetooth (3.27; Bluetooth to come). Sets the symbol in the status corner. */
    var linkType = 0
        set(v) { field = v; invalidate() }
    /** Settings previews: show this battery level instead of the real one (-2 = the real one). */
    var batteryOverride = -2
    var chargingOverride = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val holds = HashMap<Mod, Hold>()
    /** Modifiers switched on by a tap (3.20): 1 = for the next key only, 2 = locked on. */
    private val latched = HashMap<Mod, Int>()
    /** Pointers that typed something: when they lift, one-key modifiers switch off. */
    private val typers = HashSet<Int>()
    /** Fingers on a Cursor key (Hold mode): either key keeps the Cursor screen until the last finger lifts. */
    private val cursorFingers = LinkedHashMap<Int, Side>()
    private var caps = false
    private val pressed = HashSet<String>()
    private val pointerKeys = HashMap<Int, String>()
    /** The last code sent, for the settings screen's status panel. */
    var lastSent = "Nothing sent yet"
        private set

    // Sym layer: one symbol per number / letter key; each keyboard keeps its own (KeyColours.sym, 3.17)
    private fun symCode(id: String): Int? = colours.symOf(id).firstOrNull()?.code

    // ---- move mode (Settings › Move symbols, 3.17): drag a Sym symbol from one key to another ----
    /** The Sym layer full size; dragging swaps symbols instead of typing. */
    var moveMode = false
    /** Called when a drag ends on another key: swap the symbols of these two keys. */
    var onMoveSwap: ((String, String) -> Unit)? = null
    private var moveFrom: String? = null
    private var moveOver: String? = null

    /** In move mode, which key's symbol a key shows while a drag is under way. */
    private fun shownSlot(id: String): String {
        val f = moveFrom ?: return id
        val o = moveOver ?: return id
        return when (id) { f -> o; o -> f; else -> id }
    }

    private fun isOn(m: Mod) = holds.containsKey(m) || latched.containsKey(m)

    private fun modeOf(m: Mod) = modModes[m.ordinal]

    /** Switch off every modifier that was on for one key only. */
    private fun releaseOneKey() {
        latched.entries.removeAll { it.value == 1 }
    }

    /** Switch off all tapped modifiers (Settings has closed, etc.), and stop showing the Ctrl layer held for it. */
    fun clearLatches() {
        latched.clear()
        frozenLayer = null
        invalidate()
    }

    /** While Settings opens, the keyboard keeps showing the Ctrl layer (no flash of the normal keys) (3.24). */
    private var frozenLayer: Layer? = null

    private val layer: Layer
        get() = frozenLayer ?: when {
            isOn(Mod.CURSOR) -> Layer.CURSOR
            isOn(Mod.CTRL) -> Layer.CTRL
            isOn(Mod.SYM) -> Layer.SYM
            isOn(Mod.SHIFT) -> Layer.SHIFT
            else -> Layer.NORMAL
        }

    private val shifted get() = caps != isOn(Mod.SHIFT)

    // ---- scaling between the 844 x 390 design and the real screen ----
    private var scale = 1f
    private var ox = 0f
    private var oy = 0f

    // The panel's left and right edges in design units. On a phone they stretch a little
    // past the keys, so the border is the same width on all four sides.
    private var panelLeft = Layout.panelRect.left
    private var panelRight = Layout.panelRect.right
    private var borderU = 10f      // the border's width in design units

    /**
     * 3.29: false drops the top row (Esc, F1-F12, Del) and the panel starts just above
     * the number row: the small keyboard Settings uses for typing names and values.
     * Set it before the view is laid out.
     */
    var showTopRow = true
        set(v) { field = v; requestLayout(); invalidate() }

    /** The panel in design units: the full one, or without the top row. */
    private val pr: RectF get() = if (showTopRow) Layout.panelRect else MINI_PANEL

    companion object {
        /** The panel without the top row, in design units (same margin above the number row). */
        val MINI_PANEL = RectF(37f, 64f, 807f, 377f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val m = borderDp * resources.displayMetrics.density
        val p = pr
        val byHeight = (h - 2 * m) / p.height()
        val byWidth = (w - 2 * m) / p.width()
        if (byHeight <= byWidth) {
            // Phone: the height decides the size. Even border all round; the panel
            // widens to meet it and the keys stay centred inside.
            scale = byHeight
            ox = (w - Layout.W * scale) / 2f
            oy = m - p.top * scale
            panelLeft = (m - ox) / scale
            panelRight = (w - m - ox) / scale
        } else {
            // Tablet: the width decides. Same border at the sides; bands above and below.
            scale = byWidth
            ox = m - p.left * scale
            oy = h / 2f - p.centerY() * scale
            panelLeft = p.left
            panelRight = p.right
        }
        borderU = m / scale
        widenEdgeKeys((panelRight - panelLeft) - p.width())
        // Ask Android not to treat swipes near the side edges as "back" (Android 10+)
        if (Build.VERSION.SDK_INT >= 29 && !previewMode) {
            val edge = (48 * resources.displayMetrics.density).roundToInt()
            val top = (h * 0.2f).roundToInt()
            systemGestureExclusionRects = listOf(Rect(0, top, edge, h), Rect(w - edge, top, w, h))
        }
    }

    /**
     * Spare width (a phone wider than the design) goes to the keys at the ends of the
     * rows, half to each end, so letters, numbers, Space, Ctrl, Cursor and the right
     * Shift keep their size and stay centred. On the Cursor screen the two diamonds
     * move outward by the same amount. On a tablet there is no spare width.
     */
    private var cells: Map<String, RectF> = emptyMap()

    private fun widenEdgeKeys(spare: Float) {
        val h = (spare / 2f).coerceAtLeast(0f)
        val out = HashMap<String, RectF>()
        if (h > 0f) for (key in Layout.allKeys) {
            val c = key.cell
            out[key.id] = when (key.id) {
                "esc", "caps", "shiftL", "symL" -> RectF(c.left - h, c.top, c.right, c.bottom)
                "del", "bksp", "enterTop", "enterBottom", "symR" -> RectF(c.left, c.top, c.right + h, c.bottom)
                "home", "pgup", "pgdn", "end" -> RectF(c.left - h, c.top, c.right - h, c.bottom)
                "left", "up", "down", "right" -> RectF(c.left + h, c.top, c.right + h, c.bottom)
                else -> continue
            }
        }
        cells = out
    }

    // ---------------- Touch ----------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (moveMode) { moveTouch(e); return true }
        if (previewMode) { previewTouch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                touchDown(e.getPointerId(i), (e.getX(i) - ox) / scale, (e.getY(i) - oy) / scale)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> touchUp(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    touchMove(e.getPointerId(i), (e.getX(i) - ox) / scale, (e.getY(i) - oy) / scale)
                }
            }
            MotionEvent.ACTION_CANCEL -> { stopRepeat(); cancelGearHold(); deadPointers.clear(); holds.clear(); pressed.clear(); pointerKeys.clear(); typers.clear(); cursorFingers.clear() }
        }
        invalidate()
        return true
    }

    /**
     * Move mode: press a number or letter key and drag. The key under the finger swaps with the one being carried;
     * sliding on puts that one back and swaps the next. Lifting on a key keeps that swap; lifting anywhere else
     * changes nothing.
     */
    private fun moveTouch(e: MotionEvent) {
        val x = (e.x - ox) / scale
        val y = (e.y - oy) / scale
        fun slotAt(): String? = hitTest(x, y)?.id?.takeIf { it in KeyColours.SLOTS }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val id = slotAt()
                if (id != null) {
                    moveFrom = id; moveOver = id
                    parent?.requestDisallowInterceptTouchEvent(true)
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            }
            MotionEvent.ACTION_MOVE -> if (moveFrom != null) {
                val o = slotAt()
                if (o != moveOver) {
                    moveOver = o
                    if (o != null && o != moveFrom) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            MotionEvent.ACTION_UP -> {
                val f = moveFrom
                val o = moveOver
                moveFrom = null; moveOver = null
                if (f != null && o != null && o != f) onMoveSwap?.invoke(f, o)
            }
            MotionEvent.ACTION_CANCEL -> { moveFrom = null; moveOver = null }
        }
        invalidate()
    }

    /** Preview mode: report what was tapped, so Settings can open its colours. */
    private fun previewTouch(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_DOWN) return
        val x = (e.x - ox) / scale
        val y = (e.y - oy) / scale
        val key = hitTest(x, y)
        if (key == null) {
            val p = pr
            val inPanel = x >= panelLeft && x <= panelRight && y >= p.top && y <= p.bottom
            onPreviewTap?.invoke(if (inPanel) "panel" else "outside", null)
        } else {
            if (previewToggles) {
                val k = key.kind
                when {
                    k is Kind.ModKey && k.mod == Mod.SHIFT -> toggleHold(Mod.SHIFT)
                    k is Kind.ModKey && k.mod == Mod.CTRL -> toggleHold(Mod.CTRL)
                    k is Kind.Caps -> caps = !caps
                }
            }
            val target = targetOf(key)
            onPreviewTap?.invoke(target.first, target.second)
        }
        invalidate()
    }

    private fun toggleHold(m: Mod) {
        if (holds.remove(m) == null) holds[m] = Hold(-1, Side.LEFT)
    }

    /** Which colours a key takes: its group, and its own name if it can have colours of its own. */
    fun targetOf(key: KeyDef): Pair<String, String?> = when (val k = key.kind) {
        is Kind.Letter -> "alpha" to "l${k.c}"
        is Kind.Digit -> "num" to "d${k.c}"
        is Kind.FKey -> "fkey" to "F${k.n}"
        is Kind.Code -> when (k.code) {
            32 -> "space" to null
            27 -> "mod" to "Esc"
            8 -> "mod" to "Bksp"
            127 -> "mod" to "Del"            // with Ctrl held this is the settings cog (Ctrl layer colours)
            else -> "mod" to null
        }
        is Kind.Enter -> "enter" to null
        Kind.Caps -> "mod" to "Caps"
        is Kind.ModKey -> "mod" to when (k.mod) {
            Mod.SHIFT -> "Shift"
            Mod.SYM -> "Sym"
            Mod.CTRL -> "Ctrl"
            Mod.CURSOR -> "Cursor"
        }
        is Kind.Panel -> "cur" to (PANEL_IDS[key.id] ?: key.id)
    }

    private val PANEL_IDS = mapOf("home" to "Home", "end" to "End", "pgup" to "PgUp", "pgdn" to "PgDn", "tab" to "Tab",
        "stab" to "STab", "left" to "Left", "up" to "Up", "down" to "Down", "right" to "Right")

    /** A pressed key: its colour moved a little towards its legend's. */
    private fun pressedOf(bg: Int, fg: Int) = KeyColours.mix(bg, fg, 0.22f)

    private fun touchDown(pointer: Int, x: Float, y: Float) {
        val key = hitTest(x, y) ?: return
        val kl = look(key) ?: return
        if (!kl.enabled) return
        if (kl.gearIcon) {                 // Ctrl + Del (shown as a gear): hold to open the settings
            if (onOpenSettings == null) return  // the full-size preview inside Settings: nothing to open
            stopRepeat()
            pointerKeys[pointer] = key.id  // highlight (no single buzz: the pulsing starts now)
            pressed.add(key.id)
            gearPointer = pointer
            removeCallbacks(gearHold)
            // a key buzz now, then every 500 ms. These pulses come even with Vibrate off (so it's clear when
            // Settings is about to open); with Vibrate off there is just no buzz at the first touch.
            startPulse(onFraction = 1f, period = 500L, force = true, skipFirst = !haptics)
            // With Vibrate off there is no buzz at the touch, so wait one pulse longer: the same two short buzzes
            // and one long, just half a second later (3.28)
            postDelayed(gearHold, if (haptics) GEAR_HOLD_MS else GEAR_HOLD_MS + 500L)
            return
        }
        when (val k = key.kind) {
            is Kind.ModKey -> {
                val mode = modeOf(k.mod)
                if (mode == 0 && k.mod == Mod.CURSOR) {
                    // Cursor: every finger on either Cursor key counts; the screen stays until the last one lifts
                    cursorFingers[pointer] = k.side
                    if (!holds.containsKey(Mod.CURSOR)) holds[Mod.CURSOR] = Hold(pointer, k.side)
                } else if (mode == 0) {
                    if (holds.containsKey(k.mod)) return            // the first finger stays in charge
                    holds[k.mod] = Hold(pointer, k.side)
                } else {
                    // Tap: on for the next key; tap again to switch off. Tap ×2: the second tap locks it on.
                    val now = latched[k.mod]
                    when {
                        now == null -> latched[k.mod] = 1
                        now == 1 && mode == 2 -> latched[k.mod] = 2
                        else -> latched.remove(k.mod)
                    }
                    pointerKeys[pointer] = key.id
                    pressed.add(key.id)
                }
                tick()
            }
            is Kind.Caps -> {
                caps = !caps
                press(key, pointer)
            }
            else -> {
                val code = codeFor(key) ?: return
                stopRepeat()                   // end any other key's repeat (and its buzz) first
                press(key, pointer)
                sendCode(key, code)
                typers.add(pointer)            // one-key modifiers switch off when this finger lifts
                startRepeat(key, pointer)
            }
        }
    }

    /** Only the finger that pressed a modifier releases it, wherever it lifts. */
    // ---- sliding off a key ----
    // A finger that slides off the key it pressed releases that key straight away (and
    // stops its repeat). That finger then does nothing more until it is lifted, even if
    // it slides back. Modifiers are not affected: they stay held until their finger lifts.

    private val deadPointers = HashSet<Int>()
    private val keysById: Map<String, KeyDef> by lazy { Layout.allKeys.associateBy { it.id } }

    private fun touchMove(pointer: Int, x: Float, y: Float) {
        val id = pointerKeys[pointer] ?: return
        val f = keysById[id]?.let { look(it) }?.frame
        val m = Layout.GAP / 2
        val inside = f != null && x >= f.left - m && x <= f.right + m && y >= f.top - m && y <= f.bottom + m
        if (inside) return
        pointerKeys.remove(pointer)
        pressed.remove(id)
        deadPointers.add(pointer)
        if (pointer == repeatPointer) stopRepeat()
        if (pointer == gearPointer) cancelGearHold()
    }

    private fun touchUp(pointer: Int) {
        deadPointers.remove(pointer)
        if (pointer == gearPointer) cancelGearHold()          // lifted too soon: nothing happens
        if (pointer == repeatPointer) stopRepeat()
        if (cursorFingers.remove(pointer) != null && holds[Mod.CURSOR]?.pointer == pointer) {
            // the finger holding the Cursor screen lifted: another finger on a Cursor key takes over
            val next = cursorFingers.entries.firstOrNull()
            if (next != null) holds[Mod.CURSOR] = Hold(next.key, next.value)
        }
        holds.entries.removeAll { it.value.pointer == pointer }
        pointerKeys.remove(pointer)?.let { pressed.remove(it) }
        if (typers.remove(pointer)) releaseOneKey()
    }

    private fun sendCode(key: KeyDef, code: Int) {
        onSend?.invoke(byteArrayOf(code.toByte()))
        lastSent = String.format("0x%02X  ", code) + describe(key, code)
    }

    // ---------------- Key repeat ----------------
    // Like a PC keyboard: hold a key and, after the delay, it repeats at the rate.
    // Only the most recently pressed key repeats; modifiers and Caps never do.
    // The code is worked out again for each repeat, so it follows the modifiers held now.

    private var repeatKey: KeyDef? = null
    private var repeatPointer = -1

    private val repeatTick = object : Runnable {
        override fun run() {
            val key = repeatKey ?: return
            // The delay is over: pulse until the key is released. This runs whatever the
            // link is doing, so it is felt even while repeats are held back.
            if (!pulsing) startPulse()
            if (canRepeat?.invoke() != false) {           // skip a beat while the link catches up
                val code = codeFor(key)
                if (code == null) { stopRepeat(); return }
                sendCode(key, code)
                invalidate()
            }
            postDelayed(this, (1000L / repeatRate.coerceIn(1, 100)).coerceAtLeast(10L))
        }
    }

    private fun startRepeat(key: KeyDef, pointer: Int) {
        stopRepeat()
        repeatKey = key
        repeatPointer = pointer
        postDelayed(repeatTick, repeatDelayMs.coerceAtLeast(50L))
    }

    private fun stopRepeat() {
        removeCallbacks(repeatTick)
        stopPulse()
        repeatKey = null
        repeatPointer = -1
    }

    // ---------------- Settings gear (Ctrl + Del) ----------------
    // Press and hold: a buzz now and at 0.5 s; at 1 s (the third pulse) a long buzz and the settings open.
    // Lifting sooner, or letting go of Ctrl first, does nothing.

    // Just before the third pulse is due, so the pulse is cancelled and the long buzz takes its place
    private val GEAR_HOLD_MS = 960L
    private var gearPointer = -1

    private val gearHold = Runnable {
        val held = gearPointer >= 0
        gearPointer = -1
        if (held && layer == Layer.CTRL) {
            // Stop the pulsing properly first (some devices won't let a new buzz replace a
            // repeating one), play the long buzz a moment later so a late cancel can't swallow
            // it, then open the settings once the long buzz is under way.
            stopPulse()
            frozenLayer = Layer.CTRL      // stay on the Ctrl keys until Settings covers them (cleared when it closes)
            postDelayed({
                buzzLong(force = true)
                postDelayed({ onOpenSettings?.invoke() }, 150L)
            }, 60L)
        } else {
            stopPulse()
        }
    }

    private fun cancelGearHold() {
        removeCallbacks(gearHold)
        if (gearPointer >= 0) stopPulse()
        gearPointer = -1
    }

    override fun onDetachedFromWindow() {
        cancelGearHold()
        stopRepeat()
        stopHaptics()
        super.onDetachedFromWindow()
    }

    private fun press(key: KeyDef, pointer: Int) {
        pointerKeys[pointer] = key.id
        pressed.add(key.id)
        tick()
    }

    // Drive the vibration motor directly, so the tap is felt whatever Android's
    // own touch-feedback setting is.
    @Suppress("DEPRECATION")
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private var lastBuzz = 0L

    private fun tick(maxMs: Long = 60L) {
        if (!haptics) return
        lastBuzz = android.os.SystemClock.uptimeMillis()
        val v = vibrator
        if (v != null && v.hasVibrator()) {
            // Label the buzz as touch feedback, so Android applies the touch-vibration
            // setting rather than the media one (often turned down to zero on tablets).
            // Intensity sets the motor strength; where the motor has no strength
            // control, it sets the length of the buzz instead.
            val pct = hapticStrength.coerceIn(10, 100)
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createOneShot(minOf(60L, maxMs).coerceAtLeast(8L), (255 * pct / 100).coerceIn(1, 255))
            } else {
                VibrationEffect.createOneShot(minOf((15 + 55 * pct / 100).toLong(), maxMs).coerceAtLeast(8L), VibrationEffect.DEFAULT_AMPLITUDE)
            }
            play(v, effect)
        } else {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    /**
     * Pulsing while a key repeats (short pulses, rapid) or the settings gear is held
     * (a full key buzz every 500 ms). stopPulse() ends it.
     */
    private var pulsing = false

    /** A key buzz's length, from the Intensity setting where the motor has no strength control. */
    private fun buzzMs(v: Vibrator): Long =
        if (v.hasAmplitudeControl()) 60L else (15 + 55 * hapticStrength.coerceIn(10, 100) / 100).toLong()

    /**
     * Pulsing until stopPulse(). onFraction: each pulse as a share of a key buzz;
     * period: from the start of one pulse to the start of the next, or 0 for a fixed 60 ms gap.
     */
    private fun startPulse(onFraction: Float = 0.5f, period: Long = 0L, force: Boolean = false, skipFirst: Boolean = false) {
        if (!haptics && !force) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val pct = hapticStrength.coerceIn(10, 100)
        val on = (buzzMs(v) * onFraction).toLong().coerceAtLeast(10L)
        val off = if (period > 0L) (period - on).coerceAtLeast(20L) else 60L
        // skipFirst: wait one period before the first pulse (the touch itself gives no buzz)
        val wait = if (skipFirst) (if (period > 0L) period else on + off) else 0L
        val effect = if (v.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(longArrayOf(wait, on, off), intArrayOf(0, (255 * pct / 100).coerceIn(1, 255), 0), 1)
        } else {
            VibrationEffect.createWaveform(longArrayOf(wait, on, off), 1)
        }
        pulsing = true
        lastBuzz = android.os.SystemClock.uptimeMillis()
        play(v, effect)
    }

    private fun stopPulse() {
        if (!pulsing) return
        pulsing = false
        vibrator?.cancel()
    }

    /** Stop every vibration now (settings opening, app going to the background). */
    fun stopHaptics() {
        pulsing = false
        vibrator?.cancel()
    }

    /** One long buzz (five times a key buzz): settings are opening. */
    private fun buzzLong(force: Boolean = false) {
        if (!haptics && !force) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val pct = hapticStrength.coerceIn(10, 100)
        val effect = if (v.hasAmplitudeControl()) {
            VibrationEffect.createOneShot(60L * 5, (255 * pct / 100).coerceIn(1, 255))
        } else {
            VibrationEffect.createOneShot((15 + 55 * pct / 100).toLong() * 5, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        lastBuzz = android.os.SystemClock.uptimeMillis()
        play(v, effect)
    }

    /** Label buzzes as touch feedback, so Android applies the touch-vibration setting. */
    private fun play(v: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
        }
    }

    private fun hitTest(x: Float, y: Float): KeyDef? {
        var best: KeyDef? = null
        var bestD = Float.MAX_VALUE
        for (key in Layout.allKeys) {
            val kl = look(key) ?: continue
            val f = kl.frame
            val area = RectF(f.left - Layout.GAP / 2, f.top - Layout.GAP / 2, f.right + Layout.GAP / 2, f.bottom + Layout.GAP / 2)
            if (!area.contains(x, y)) continue
            val d = hypot(x - f.centerX(), y - f.centerY())
            if (d < bestD) { best = key; bestD = d }
        }
        return best
    }

    // ---------------- Codes ----------------

    private fun codeFor(key: KeyDef): Int? {
        val l = layer
        return when (val k = key.kind) {
            is Kind.Letter -> {
                when (l) {
                    Layer.SYM -> symCode(key.id)
                    Layer.CTRL -> LetterLayout.letter(k.c).uppercaseChar().code - 64
                    else -> LetterLayout.letter(k.c).let { if (shifted) it.uppercaseChar() else it }.code
                }
            }
            is Kind.Digit -> if (l == Layer.SYM) symCode(key.id) else k.c.code
            is Kind.Code -> when {
                l == Layer.CTRL -> null
                k.code == 127 && isOn(Mod.SHIFT) -> 160                 // MMBasic Shift-Del
                else -> k.code
            }
            is Kind.FKey -> 144 + k.n + (if (isOn(Mod.SHIFT)) 32 else 0) // Shift-F adds 0x20
            is Kind.Enter -> if (l == Layer.CTRL) null else 13
            is Kind.Panel -> if (k.code == 9 && isOn(Mod.SHIFT)) 159 else k.code
            is Kind.ModKey -> null
            Kind.Caps -> null
        }
    }

    private fun describe(key: KeyDef, code: Int): String = when (val k = key.kind) {
        is Kind.Letter -> if (layer == Layer.CTRL) "Ctrl-" + LetterLayout.letter(k.c).uppercaseChar() else "'" + code.toChar() + "'"
        is Kind.Digit -> "'" + code.toChar() + "'"
        is Kind.FKey -> (if (isOn(Mod.SHIFT)) "Shift-F${k.n}" else "F${k.n}") + " ($code)"
        is Kind.Code -> if (code == 160) "Shift-Del (160)" else k.label
        is Kind.Enter -> "CR"
        is Kind.Panel -> k.label + " ($code)"
        else -> ""
    }

    private val modifierSummary: String
        get() {
            val names = listOf(Mod.CTRL to "CTRL", Mod.SHIFT to "SHIFT", Mod.SYM to "SYM", Mod.CURSOR to "CURSOR")
            val on = names.filter { isOn(it.first) }.map { it.second }
            return if (on.isEmpty()) (if (caps) "ABC" else "abc") else on.joinToString(" + ")
        }

    // ---------------- Appearance ----------------

    private fun r(tl: Float, tr: Float, br: Float, bl: Float) = floatArrayOf(tl, tr, br, bl)

    private fun look(key: KeyDef): Look? {
        val cell = cells[key.id] ?: key.cell      // widened to fit the screen, see onSizeChanged
        val t = theme
        val l = layer
        val cursorScreen = l == Layer.CURSOR
        val kind = key.kind
        if (!showTopRow && kind !is Kind.Panel && key.cell.top < MINI_PANEL.top) return null   // no Esc, F-keys, Del

        if (kind is Kind.Panel) {
            if (!cursorScreen) return null
            val isArrow = kind.label in listOf("←", "↑", "↓", "→")
            val size = if (isArrow) 26f else if (key.id.contains("tab")) 17f else 15f
            val tab = when (key.id) { "tab" -> 1; "stab" -> 2; else -> 0 }
            // The four arrows are drawn as one shape, rotated, so they are identical in size
            val deg = when (key.id) { "right" -> 0; "down" -> 90; "left" -> 180; "up" -> 270; else -> -1 }
            val pc = colours.pair("cur", PANEL_IDS[key.id])
            val pTarget = targetOf(key)
            return Look(cell, if (tab != 0 || deg >= 0) "" else kind.label, size, !isArrow,
                if (pressed.contains(key.id)) pressedOf(pc[0], pc[1]) else pc[0], pc[1], 1f,
                r(12f, 12f, 12f, 12f), true, null, true, tabIcon = tab, arrowDeg = deg,
                outline = previewOutline?.invoke(pTarget.first, pTarget.second) ?: false,
                ticked = previewTicked?.invoke(pTarget.first, pTarget.second) ?: false)
        }
        if (cursorScreen) {
            // only the two Cursor keys stay, both lit: a finger on either keeps the Cursor screen, so fingers can swap
            if (kind !is Kind.ModKey || kind.mod != Mod.CURSOR) return null
        }

        var frame = cell
        val target = targetOf(key)
        val pair = colours.pair(target.first, target.second)
        // While Sym or Ctrl is held, keys and legends can have colours of their own (Settings > Look)
        val layerName = when (l) { Layer.SYM -> "sym"; Layer.CTRL -> "ctrl"; else -> null }
        var bg = colours.keyOn(layerName, target.first, target.second, pair[0])
        var fg = colours.legendOn(layerName, target.first, target.second, pair[1])
        var held = false
        var label = ""
        var size = 21f
        var dim = false
        var enabled = true
        var dot: Int? = null
        var shiftIcon = false
        var iconFilled = false
        var bkspIcon = false
        var gearIcon = false
        var radii = r(9f, 9f, 9f, 9f)
        var shadow = true
        var lights = -1
        var lightOn = 0
        var lightOff = 0
        val isEnter = kind is Kind.Enter
        val down = if (isEnter) pressed.contains("enterTop") || pressed.contains("enterBottom") else pressed.contains(key.id)

        fun shrinkToModHeight() {
            // the same height on the Cursor screen as everywhere else, so the Cursor key doesn't shrink when held
            val h = (cell.height() * Layout.MOD_SCALE).roundToInt().toFloat()
            val cy = cell.centerY()
            frame = RectF(cell.left, cy - h / 2, cell.right, cy + h / 2)
        }

        when (kind) {
            is Kind.Letter -> {
                val ch = LetterLayout.letter(kind.c)        // QWERTY, QWERTZ or AZERTY
                val up = ch.uppercaseChar()
                label = when (l) {
                    Layer.SYM -> colours.symOf(key.id)
                    Layer.CTRL -> (if (caretLetters) "^" else "") + (if (caretUpper || shifted) up else ch)
                    else -> (if (shifted) up else ch).toString()
                }
            }
            is Kind.Digit -> label = when (l) {
                Layer.SYM -> colours.symOf(key.id)
                Layer.CTRL -> (if (caretDigits) "^" else "") + kind.c
                else -> kind.c.toString()
            }
            is Kind.FKey -> {
                size = 13f
                label = (if (l == Layer.CTRL && caretF) "^F" else "F") + kind.n
            }
            is Kind.Code -> {
                size = 14f; label = kind.label
                if (kind.code == 8) { shrinkToModHeight(); label = ""; bkspIcon = true; iconFilled = down }
                if (l == Layer.CTRL) {
                    if (kind.code == 127) { label = ""; gearIcon = true }   // Del becomes the settings gear
                    else { dim = true; enabled = false }
                }
            }
            is Kind.Enter -> {
                if (down) bg = KeyColours.mix(bg, 0xFFFFFFFF.toInt(), 0.15f)
                size = 14f
                // Enter is drawn (and touched) as ONE tall key spanning the ASD and ZXC rows.
                // Two halves each had a shadow, which showed through the lower half when the
                // key was dimmed on the Ctrl screen and made it a darker blue.
                if (!kind.top) return null
                label = "Enter"
                frame = RectF(cell.left, cell.top, cell.right, cell.top + Layout.ROW_H * 2 + Layout.GAP)
                if (l == Layer.CTRL) { dim = true; enabled = false }
            }
            is Kind.Caps -> {
                size = 14f; label = "Caps"
                // Caps Lock light: its on and off colours are set in Settings > Colours
                dot = if (caps) colours["capsK"] else colours["capsL"]
                shrinkToModHeight()
                if (l != Layer.NORMAL) { dim = true; enabled = false }      // inactive while a modifier is held
            }
            is Kind.ModKey -> {
                size = 14f
                label = when (kind.mod) {
                    Mod.SHIFT -> ""                 // drawn as an arrow instead
                    Mod.SYM -> "Sym"
                    Mod.CTRL -> "Ctrl"
                    Mod.CURSOR -> "Cursor"
                }
                shrinkToModHeight()
                val h = holds[kind.mod]
                val lt = latched[kind.mod]
                if (kind.mod == Mod.SHIFT) { shiftIcon = true; iconFilled = h != null || lt != null }
                if (h != null) {
                    bg = colours["hiK"]; fg = colours["hiL"]; held = true
                    // the other one: dimmed orange (not Cursor: either Cursor key holds the Cursor screen)
                    if (h.side != kind.side && kind.mod != Mod.CURSOR) { dim = true; enabled = false }
                } else if (lt != null) {
                    bg = colours["hiK"]; fg = colours["hiL"]; held = true    // tapped on: both keys show it, either switches it
                } else if (l != Layer.NORMAL && l != Layer.CURSOR) {
                    dim = true; enabled = false                              // other modifiers locked out
                }
                // Lock lights (3.20): on keys set to Tap or Tap ×2, one light = next key, two = locked
                val lname = when (kind.mod) { Mod.SHIFT -> "Shift"; Mod.CTRL -> "Ctrl"; Mod.SYM -> "Sym"; Mod.CURSOR -> "Cursor" }
                if (previewLock >= 0 || modeOf(kind.mod) != 0) {
                    lights = if (previewLock >= 0) previewLock else (lt ?: 0)
                    val lc = colours.lightOf(lname)
                    lightOn = lc[0]; lightOff = lc[1]
                }
            }
            is Kind.Panel -> return null
        }

        if (moveMode) {
            // Only the number and letter keys move: they show the symbol being carried or swapped;
            // everything else is dimmed right down.
            if (key.id in KeyColours.SLOTS) {
                val src = shownSlot(key.id)
                val sc = colours.symColours(src)
                val i = KeyColours.SLOTS.indexOf(key.id)
                val own = if (kind is Kind.Letter) LetterLayout.letter(kind.c).uppercaseChar().toString() else key.id.substring(1)
                val moved = colours.sym[i] != KeyColours.DEFAULT_SYM[i]
                val carried = moveFrom != null && key.id == (moveOver ?: moveFrom)
                val displaced = moveFrom != null && moveOver != null && moveOver != moveFrom && key.id == moveFrom
                return Look(frame, colours.symOf(src), 24f, false, sc[0], sc[1], 1f, radii, true, null, true,
                    outline = displaced, ticked = carried,
                    corner = own, cornerColor = if (moved) 0xFFF2A93B.toInt() else KeyColours.mix(sc[1], sc[0], 0.55f))
            }
            return Look(frame, label, size, false, bg, fg, 0.28f, radii, shadow, dot, false, shiftIcon, iconFilled, bkspIcon,
                gearIcon = gearIcon)
        }
        if (down && !isEnter && !held) bg = pressedOf(bg, fg)
        val outline = previewOutline?.invoke(target.first, target.second) ?: false
        val ticked = previewTicked?.invoke(target.first, target.second) ?: false
        // Legends (3.20): the key's Sym symbol, small, in a top corner of letter and number keys (not on the Sym or
        // Ctrl layers, which show the symbol or ^ already), in the same colour as the legend
        var corner = ""
        if (legendMode != 0 && (kind is Kind.Letter || kind is Kind.Digit) && (l == Layer.NORMAL || l == Layer.SHIFT)) {
            corner = colours.symOf(key.id)
        }
        return Look(frame, label, size, false, bg, fg, if (dim) 0.35f else 1f, radii, shadow, dot, enabled, shiftIcon, iconFilled, bkspIcon,
            gearIcon = gearIcon, outline = outline, ticked = ticked,
            corner = corner, cornerColor = fg, cornerRight = legendMode == 2, cornerSize = 13f,
            labelDy = if (corner.isNotEmpty()) 5f else 0f,
            lights = lights, lightOn = lightOn, lightOff = lightOff)
    }

    // ---------------- Drawing ----------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val boldFace = Typeface.create("sans-serif", Typeface.BOLD)
    private val path = Path()
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var ringColor = 0xFFFFFFFF.toInt()
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFF2A93B.toInt() }

    /** Dashed outline paint, sized in screen dp whatever the scale. */
    private fun dashPaint(inDesignUnits: Boolean): Paint {
        val d = resources.displayMetrics.density
        val u = if (inDesignUnits) d / scale else d
        dash.strokeWidth = 2f * u
        dash.pathEffect = DashPathEffect(floatArrayOf(5f * u, 3.5f * u), 0f)
        dash.color = ringColor
        return dash
    }

    override fun onDraw(canvas: Canvas) {
        val t = theme
        val panelColour = colours["panel"]
        canvas.drawColor(colours["outside"])
        // Outlines in the settings preview: dark on a light keyboard, white on a dark one
        ringColor = if (KeyColours.luminance(panelColour) > 0.35) 0xFF111418.toInt() else 0xFFFFFFFF.toInt()
        if (previewOutline?.invoke("outside", null) == true) {
            ringColor = if (KeyColours.luminance(colours["outside"]) > 0.35) 0xFF111418.toInt() else 0xFFFFFFFF.toInt()
            val inset = 2f * resources.displayMetrics.density
            canvas.drawRect(inset, inset, width - inset, height - inset, dashPaint(false))
            ringColor = if (KeyColours.luminance(panelColour) > 0.35) 0xFF111418.toInt() else 0xFFFFFFFF.toInt()
        }
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)

        // The keyboard's own rounded panel, in its background colour
        fill.color = panelColour
        val p = pr
        canvas.drawRoundRect(panelLeft, p.top, panelRight, p.bottom, Layout.PANEL_RADIUS, Layout.PANEL_RADIUS, fill)
        if (previewOutline?.invoke("panel", null) == true) {
            val i = 6f * resources.displayMetrics.density / scale
            canvas.drawRoundRect(panelLeft + i, p.top + i, panelRight - i, p.bottom - i, Layout.PANEL_RADIUS, Layout.PANEL_RADIUS, dashPaint(true))
        }
        drawStatus(canvas)
        for (key in Layout.allKeys) {
            val kl = look(key) ?: continue
            drawKey(canvas, kl)
        }
        canvas.restore()
    }

    private fun alpha(color: Int, opacity: Float): Int {
        val a = ((color ushr 24) * opacity).roundToInt()
        return (a shl 24) or (color and 0x00FFFFFF)
    }

    private fun roundPath(f: RectF, radii: FloatArray, dy: Float = 0f): Path {
        path.reset()
        val rr = floatArrayOf(radii[0], radii[0], radii[1], radii[1], radii[2], radii[2], radii[3], radii[3])
        path.addRoundRect(RectF(f.left, f.top + dy, f.right, f.bottom + dy), rr, Path.Direction.CW)
        return path
    }

    private fun drawKey(c: Canvas, k: Look) {
        if (k.shadow) {
            fill.color = alpha(0x73000000, k.opacity)
            c.drawPath(roundPath(k.frame, k.radii, 1f), fill)
        }
        fill.color = alpha(k.bg, k.opacity)
        c.drawPath(roundPath(k.frame, k.radii), fill)

        if (k.label.isNotEmpty()) {
            text.typeface = if (k.bold) boldFace else medium
            text.textSize = k.fontSize
            val maxW = k.frame.width() - 4f
            val w = text.measureText(k.label)
            if (w > maxW && w > 0f) text.textSize = k.fontSize * maxW / w
            text.color = alpha(k.fg, k.opacity)
            val fm = text.fontMetrics
            c.drawText(k.label, k.frame.centerX(), k.frame.centerY() + k.labelDy - (fm.ascent + fm.descent) / 2f, text)
        }
        if (k.corner.isNotEmpty()) {
            text.typeface = if (k.cornerSize > 10f) boldFace else medium
            text.textSize = k.cornerSize
            text.color = alpha(k.cornerColor, k.opacity)
            text.textAlign = if (k.cornerRight) Paint.Align.RIGHT else Paint.Align.LEFT
            // a little in from the key's corner (3.28: 8 in from the side, 6 down; move mode keeps its 5 and 3)
            val inX = if (k.cornerSize > 10f) 8f else 5f
            val inY = if (k.cornerSize > 10f) 6f else 3f
            val x = if (k.cornerRight) k.frame.right - inX else k.frame.left + inX
            c.drawText(k.corner, x, k.frame.top + inY + k.cornerSize * 0.8f, text)
            text.textAlign = Paint.Align.CENTER
        }
        if (k.shiftIcon) drawShiftArrow(c, k)
        if (k.bkspIcon) drawBackspace(c, k)
        if (k.tabIcon != 0) drawTab(c, k)
        if (k.arrowDeg >= 0) drawCursorArrow(c, k)
        if (k.gearIcon) cogAt(c, k.frame.centerX(), k.frame.centerY(), k.frame.height() * 0.36f, alpha(k.fg, k.opacity), k.bg)
        k.capsDot?.let { dot ->
            fill.color = alpha(dot, k.opacity)
            c.drawCircle(k.frame.right - 11f, k.frame.top + 10f, 4f, fill)
        }
        if (k.lights >= 0) {
            // two small lights in the top-right corner: the right one lights for "next key", both for "locked"
            fill.color = alpha(if (k.lights >= 1) k.lightOn else k.lightOff, k.opacity)
            c.drawCircle(k.frame.right - 9f, k.frame.top + 8f, 3.2f, fill)
            fill.color = alpha(if (k.lights >= 2) k.lightOn else k.lightOff, k.opacity)
            c.drawCircle(k.frame.right - 18f, k.frame.top + 8f, 3.2f, fill)
        }
        if (k.outline) {
            val g = 3f * resources.displayMetrics.density / scale
            val f = k.frame
            c.drawRoundRect(f.left - g, f.top - g, f.right + g, f.bottom + g, 11f, 11f, dashPaint(true))
        }
        if (k.ticked) {
            val d = resources.displayMetrics.density / scale
            val f = k.frame
            tickPaint.strokeWidth = 3f * d
            c.drawRoundRect(f.left - 3f * d, f.top - 3f * d, f.right + 3f * d, f.bottom + 3f * d, 11f, 11f, tickPaint)
        }
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }

    private val arrowPath = Path()
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }

    /**
     * The Shift symbol: an upward arrow with a triangular head and a short stem,
     * sized to the key (about half its height). Outlined normally, solid while held.
     */
    private fun drawShiftArrow(c: Canvas, k: Look) =
        shiftArrowAt(c, k.frame.centerX(), k.frame.centerY(), k.frame.height() * 0.52f, alpha(k.fg, k.opacity), k.iconFilled)

    /** Shift arrow centred at (cx, cy), h tall. */
    private fun shiftArrowAt(c: Canvas, cx: Float, cy: Float, h: Float, color: Int, filled: Boolean) {
        val w = h * 0.92f                          // arrow width
        val top = cy - h / 2
        val neck = top + h * 0.50f                 // where the head meets the stem
        val stem = w * 0.23f                       // half the stem width
        arrowPath.reset()
        arrowPath.moveTo(cx, top)
        arrowPath.lineTo(cx + w / 2, neck)
        arrowPath.lineTo(cx + stem, neck)
        arrowPath.lineTo(cx + stem, top + h)
        arrowPath.lineTo(cx - stem, top + h)
        arrowPath.lineTo(cx - stem, neck)
        arrowPath.lineTo(cx - w / 2, neck)
        arrowPath.close()
        arrowPaint.color = color
        arrowPaint.strokeWidth = (h * 0.09f).coerceAtLeast(1.5f)
        arrowPaint.style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        c.drawPath(arrowPath, arrowPaint)
    }

    /** A cursor arrow, pointing right and then rotated, sized to the key. */
    private fun drawCursorArrow(c: Canvas, k: Look) {
        val f = k.frame
        val len = min(f.width(), f.height()) * 0.46f   // tip to tail
        val head = len * 0.40f
        stroke.color = alpha(k.fg, k.opacity)
        stroke.strokeWidth = (len * 0.11f).coerceAtLeast(1.5f)
        stroke.strokeJoin = Paint.Join.ROUND
        c.save()
        c.translate(f.centerX(), f.centerY())
        c.rotate(k.arrowDeg.toFloat())
        val tip = len / 2
        c.drawLine(-len / 2, 0f, tip, 0f, stroke)
        c.drawLine(tip - head, -head, tip, 0f, stroke)
        c.drawLine(tip - head, head, tip, 0f, stroke)
        c.restore()
    }

    /**
     * The two Tab keys, drawn to the key's size:
     *   Tab:       "Tab" then an arrow running right into a bar   (Tab ->|)
     *   Shift-Tab: a bar with an arrow running left, the Shift arrow, then "Tab"  (|<- shift Tab)
     */
    private fun drawTab(c: Canvas, k: Look) {
        val f = k.frame
        val color = alpha(k.fg, k.opacity)
        val cy = f.centerY()
        val ih = f.height() * 0.40f                // symbol height
        val iw = ih * 1.35f                        // symbol width
        val gap = f.height() * 0.14f
        text.typeface = medium
        text.textSize = f.height() * 0.34f
        val tw = text.measureText("Tab")
        val sh = ih * 0.95f                        // shift arrow height
        val sw = sh * 0.92f
        val total = if (k.tabIcon == 1) tw + gap + iw else iw + gap * 0.9f + sw + gap * 0.6f + tw
        var x = f.centerX() - total / 2

        val lw = (ih * 0.11f).coerceAtLeast(1.5f)
        stroke.color = color
        stroke.strokeWidth = lw
        val head = ih * 0.34f                      // arrowhead length
        fun word(at: Float) {
            text.color = color
            text.textAlign = Paint.Align.LEFT
            val fm = text.fontMetrics
            c.drawText("Tab", at, cy - (fm.ascent + fm.descent) / 2f, text)
            text.textAlign = Paint.Align.CENTER
        }
        if (k.tabIcon == 1) {
            word(x); x += tw + gap
            val bar = x + iw
            c.drawLine(x, cy, bar - lw * 1.2f, cy, stroke)                      // shaft
            c.drawLine(bar - lw * 1.2f - head, cy - head, bar - lw * 1.2f, cy, stroke)
            c.drawLine(bar - lw * 1.2f - head, cy + head, bar - lw * 1.2f, cy, stroke)
            c.drawLine(bar, cy - ih / 2, bar, cy + ih / 2, stroke)              // bar
        } else {
            val bar = x
            c.drawLine(bar, cy - ih / 2, bar, cy + ih / 2, stroke)              // bar
            c.drawLine(bar + lw * 1.2f, cy, bar + iw, cy, stroke)                // shaft
            c.drawLine(bar + lw * 1.2f + head, cy - head, bar + lw * 1.2f, cy, stroke)
            c.drawLine(bar + lw * 1.2f + head, cy + head, bar + lw * 1.2f, cy, stroke)
            x += iw + gap * 0.9f
            shiftArrowAt(c, x + sw / 2, cy, sh, color, false)
            x += sw + gap * 0.6f
            word(x)
        }
    }

    /**
     * The Backspace symbol: a key shape pointing left with an x inside, sized to the key.
     * Outlined normally; while pressed it is solid with the x cut out in the key colour.
     */
    private fun drawBackspace(c: Canvas, k: Look) {
        val f = k.frame
        val h = f.height() * 0.46f                 // symbol height
        val w = h * 1.45f                          // symbol width
        val cx = f.centerX()
        val cy = f.centerY()
        val left = cx - w / 2
        val right = cx + w / 2
        val shoulder = left + h * 0.45f            // where the point meets the body
        arrowPath.reset()
        arrowPath.moveTo(left, cy)
        arrowPath.lineTo(shoulder, cy - h / 2)
        arrowPath.lineTo(right, cy - h / 2)
        arrowPath.lineTo(right, cy + h / 2)
        arrowPath.lineTo(shoulder, cy + h / 2)
        arrowPath.close()
        val sw = (h * 0.09f).coerceAtLeast(1.5f)
        arrowPaint.strokeWidth = sw
        arrowPaint.color = alpha(k.fg, k.opacity)
        arrowPaint.style = if (k.iconFilled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        c.drawPath(arrowPath, arrowPaint)

        // the x, centred in the body
        val xc = (shoulder + right) / 2 + h * 0.03f
        val a = h * 0.17f
        arrowPaint.style = Paint.Style.STROKE
        arrowPaint.strokeWidth = sw * 1.05f
        if (k.iconFilled) arrowPaint.color = alpha(k.bg, k.opacity)
        c.drawLine(xc - a, cy - a, xc + a, cy + a, arrowPaint)
        c.drawLine(xc - a, cy + a, xc + a, cy - a, arrowPaint)
    }

    // ---------------- Status corner (3.27) ----------------
    // In the outer border above the panel, its right end in line with the panel's right edge:
    // the connection symbol (Wi-Fi or Bluetooth), then the battery. Colours are worked out against the outer border
    // (or set by hand per keyboard); a small backing patch goes behind it when even the better shade is hard to see.

    private val stPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val stRect = RectF()
    private val stPath = Path()

    /** False hides the status corner (e.g. the keyboard used to type a name in Settings). */
    var showStatus = true

    private fun drawStatus(c: Canvas) {
        val u = borderU                                   // the border's width in design units
        if (u < 8f || !showStatus) return
        val border = colours["outside"]
        // 0 = connected, 1 = connecting (or keys waiting), 2 = no dongle
        val link = when (statusDot) { 1 -> if (busy) 1 else 0; 2 -> 2; else -> 1 }
        val linkId = when (link) { 0 -> "stOk"; 1 -> "stTry"; else -> "stNone" }
        var bg = border
        val patchMode = colours.statusPatch
        val needPatch = patchMode == 1 ||
            (patchMode == 0 && KeyColours.contrast(colours.statusOf(linkId, border), border) < 3.0)
        if (needPatch) bg = if (KeyColours.luminance(colours.statusOf(linkId, border)) > 0.3) 0xFF0E1116.toInt() else 0xFFFFFFFF.toInt()
        val linkCol = colours.statusOf(linkId, bg)
        val textCol = colours.statusOf("stText", bg)
        val dimCol = alpha(textCol, 0.35f)
        val pct = if (batteryOverride >= -1) batteryOverride else Battery.pct
        val charging = if (batteryOverride >= -1) chargingOverride else Battery.charging
        val low = pct in 0..20 && !charging
        val batCol = when { charging -> colours.statusOf("stChg", bg); low -> colours.statusOf("stLow", bg); else -> textCol }

        val cy = pr.top - u / 2f
        val bh = u * 0.44f                                // battery body height
        val bw = bh * 2f
        val nubW = bh * 0.2f
        val nubH = bh * 0.45f
        val textSize = u * 0.46f
        val gap = u * 0.16f
        val bigGap = u * 0.42f
        val sw = u * 0.62f                                // link symbol width
        stPaint.textSize = textSize
        stPaint.typeface = boldFace
        val pctText = if (pct >= 0) "$pct%" else ""
        val pctW = stPaint.measureText(pctText)
        val boltW = bh * 0.62f
        val word = if (link == 2) "No dongle" else ""
        val wordW = if (word.isNotEmpty()) stPaint.measureText(word) else 0f

        // Lay out right to left from the panel's right edge
        // With the backing patch, its right edge is the panel's right edge and the contents sit a little inside (3.28)
        val pad = if (needPatch) u * 0.22f else 0f
        var x = panelRight - pad
        val nubR = x
        val bodyR = x - nubW
        val bodyL = bodyR - bw
        val pctR = bodyL - gap
        val boltR = pctR - pctW - gap * 0.6f
        x = if (pct >= 0) (if (charging) boltR - boltW else pctR - pctW) - bigGap else x
        val symR = x
        val symW = if (linkType == 1) sw * 0.62f else sw
        val symL = symR - symW
        val wordR = symL - gap
        val leftEdge = if (word.isNotEmpty()) wordR - wordW else symL

        if (needPatch) {
            stPaint.style = Paint.Style.FILL
            stPaint.color = alpha(bg, 0.92f)
            stRect.set(leftEdge - pad, cy - u * 0.38f, panelRight, cy + u * 0.38f)
            c.drawRoundRect(stRect, u * 0.25f, u * 0.25f, stPaint)
        }

        // Battery
        if (pct >= 0) {
            stLine.strokeWidth = bh * 0.14f
            stLine.color = if (low) batCol else textCol
            stRect.set(bodyL, cy - bh / 2f, bodyR, cy + bh / 2f)
            c.drawRoundRect(stRect, bh * 0.22f, bh * 0.22f, stLine)
            stPaint.style = Paint.Style.FILL
            stPaint.color = if (low) batCol else textCol
            stRect.set(bodyR + stLine.strokeWidth * 0.2f, cy - nubH / 2f, nubR, cy + nubH / 2f)
            c.drawRoundRect(stRect, nubW * 0.4f, nubW * 0.4f, stPaint)
            val inset = stLine.strokeWidth * 1.4f
            val fullW = (bodyR - bodyL) - inset * 2f
            stPaint.color = batCol
            stRect.set(bodyL + inset, cy - bh / 2f + inset, bodyL + inset + fullW * (pct.coerceIn(0, 100) / 100f).coerceAtLeast(0.06f), cy + bh / 2f - inset)
            c.drawRoundRect(stRect, bh * 0.1f, bh * 0.1f, stPaint)
            // percentage
            stPaint.color = if (low) batCol else textCol
            stPaint.textAlign = Paint.Align.RIGHT
            val fm = stPaint.fontMetrics
            c.drawText(pctText, pctR, cy - (fm.ascent + fm.descent) / 2f, stPaint)
            if (charging) {
                // a bolt
                stPaint.color = batCol
                val bt = cy - bh * 0.62f
                val bb = cy + bh * 0.62f
                val l = boltR - boltW
                stPath.reset()
                stPath.moveTo(l + boltW * 0.62f, bt)
                stPath.lineTo(l, cy + bh * 0.08f)
                stPath.lineTo(l + boltW * 0.42f, cy + bh * 0.08f)
                stPath.lineTo(l + boltW * 0.32f, bb)
                stPath.lineTo(boltR, cy - bh * 0.12f)
                stPath.lineTo(l + boltW * 0.58f, cy - bh * 0.12f)
                stPath.close()
                c.drawPath(stPath, stPaint)
            }
        }

        // Connection symbol
        stLine.strokeWidth = sw * 0.12f
        if (linkType == 1) {
            // Bluetooth rune
            val h = sw * 0.95f
            val top = cy - h / 2f
            val bot = cy + h / 2f
            val mx = (symL + symR) / 2f
            stLine.color = if (link == 2) dimCol else linkCol
            stPath.reset()
            stPath.moveTo(symL, top + h * 0.28f)
            stPath.lineTo(symR, top + h * 0.72f)
            stPath.lineTo(mx, bot)
            stPath.lineTo(mx, top)
            stPath.lineTo(symR, top + h * 0.28f)
            stPath.lineTo(symL, top + h * 0.72f)
            c.drawPath(stPath, stLine)
            if (link == 1) {
                stPaint.style = Paint.Style.FILL
                stPaint.color = linkCol
                c.drawCircle(symL - sw * 0.16f, cy, sw * 0.07f, stPaint)
                c.drawCircle(symR + sw * 0.16f, cy, sw * 0.07f, stPaint)
            }
        } else {
            // Wi-Fi: three curves and a dot; connecting dims the outer curve, no dongle dims them all
            val r3 = sw / 2f
            val cx = (symL + symR) / 2f
            val base = cy + r3 * 0.55f
            val radii = floatArrayOf(r3 * 0.36f, r3 * 0.68f, r3)
            for ((i, r) in radii.withIndex()) {
                stLine.color = when {
                    link == 2 -> dimCol
                    link == 1 && i == 2 -> dimCol
                    else -> linkCol
                }
                stRect.set(cx - r, base - r, cx + r, base + r)
                c.drawArc(stRect, 225f, 90f, false, stLine)
            }
            stPaint.style = Paint.Style.FILL
            stPaint.color = if (link == 2) dimCol else linkCol
            c.drawCircle(cx, base, sw * 0.07f, stPaint)
        }
        if (link == 2) {
            // crossed out, with the words
            stLine.color = linkCol
            c.drawLine(symL, cy - sw * 0.42f, symR, cy + sw * 0.42f, stLine)
            stPaint.color = linkCol
            stPaint.textAlign = Paint.Align.RIGHT
            val fm = stPaint.fontMetrics
            c.drawText(word, wordR, cy - (fm.ascent + fm.descent) / 2f, stPaint)
        }
        stPaint.textAlign = Paint.Align.LEFT
    }

    /** A settings cog: eight square-cut teeth and a hole, `outer` = radius to the tooth tips. */
    private fun cogAt(c: Canvas, cx: Float, cy: Float, outer: Float, color: Int, holeColor: Int) {
        val root = outer * 0.74f                   // between the teeth
        arrowPath.reset()
        for (i in 0 until 8) {
            val mid = i * 45.0
            val pts = listOf(root to mid - 18.0, outer to mid - 10.0, outer to mid + 10.0, root to mid + 18.0)
            for ((j, pt) in pts.withIndex()) {
                val a = Math.toRadians(pt.second)
                val px = cx + pt.first * Math.cos(a).toFloat()
                val py = cy + pt.first * Math.sin(a).toFloat()
                if (i == 0 && j == 0) arrowPath.moveTo(px, py) else arrowPath.lineTo(px, py)
            }
        }
        arrowPath.close()
        arrowPaint.style = Paint.Style.FILL
        arrowPaint.color = color
        c.drawPath(arrowPath, arrowPaint)
        fill.color = holeColor
        c.drawCircle(cx, cy, outer * 0.36f, fill)
    }
}
