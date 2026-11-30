package com.mmbasic.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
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
    val panelRect = RectF(37f, 27f, 807f, 377f)
    const val PANEL_RADIUS = 18f
    val gearRect = RectF(37f, 2f, 79f, 24f)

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
        val py = 80f
        val lx = 47f
        val rx = 553f
        keys += listOf(
            pk("home", 134, "Home", lx, py + 43),
            pk("pgup", 136, "Pg Up", lx + 86, py),
            pk("pgdn", 137, "Pg Dn", lx + 86, py + 86),
            pk("end", 135, "End", lx + 172, py + 43),
            pk("tab", 9, "Tab ⇥", 362f, 94f, 120f, 54f),
            pk("stab", 159, "⇤ ⇧ Tab", 362f, 170f, 120f, 54f),
            pk("left", 130, "←", rx, py + 43),
            pk("up", 128, "↑", rx + 86, py),
            pk("down", 129, "↓", rx + 86, py + 86),
            pk("right", 131, "→", rx + 172, py + 43),
        )
        return keys
    }
}

// ---------------- The keyboard view: state, behaviour, drawing, touch ----------------

@SuppressLint("ViewConstructor")
class KeyboardView(context: Context) : View(context) {

    enum class Layer { NORMAL, SHIFT, SYM, CTRL, CURSOR }
    private class Hold(val pointer: Int, val side: Side)

    var theme: Theme = Theme.DARK
        set(v) { field = v; invalidate() }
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
    var busy = false    // keys waiting for the Pico's confirmation
        set(v) { if (field != v) { field = v; invalidate() } }

    private val holds = HashMap<Mod, Hold>()
    private var caps = false
    private val pressed = HashSet<String>()
    private val pointerKeys = HashMap<Int, String>()
    /** The last code sent, for the settings screen's status panel. */
    var lastSent = "Nothing sent yet"
        private set

    // Sym layer: one symbol per key, covering every printable ASCII symbol
    private val symLetters = mapOf(
        'q' to '`', 'w' to '~', 'e' to '|', 'r' to '\\', 't' to '[', 'y' to ']', 'u' to '{', 'i' to '}', 'o' to '<', 'p' to '>',
        'a' to ';', 's' to ':', 'd' to '\'', 'f' to '"', 'g' to '=', 'h' to '+', 'j' to '-', 'k' to '_', 'l' to '?',
        'z' to ',', 'x' to '.', 'c' to '/', 'v' to '%', 'b' to '&', 'n' to '*', 'm' to '@',
    )
    private val symDigits = mapOf(
        '1' to '!', '2' to '@', '3' to '#', '4' to '$', '5' to '%', '6' to '^', '7' to '&', '8' to '*', '9' to '(', '0' to ')',
    )

    private fun isOn(m: Mod) = holds.containsKey(m)

    private val layer: Layer
        get() = when {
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        scale = min(w / Layout.W, h / Layout.H)
        ox = (w - Layout.W * scale) / 2f
        oy = (h - Layout.H * scale) / 2f
        // Ask Android not to treat swipes near the side edges as "back" (Android 10+)
        if (Build.VERSION.SDK_INT >= 29) {
            val edge = (48 * resources.displayMetrics.density).roundToInt()
            val top = (h * 0.2f).roundToInt()
            systemGestureExclusionRects = listOf(Rect(0, top, edge, h), Rect(w - edge, top, w, h))
        }
    }

    // ---------------- Touch ----------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                touchDown(e.getPointerId(i), (e.getX(i) - ox) / scale, (e.getY(i) - oy) / scale)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> touchUp(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> { stopRepeat(); holds.clear(); pressed.clear(); pointerKeys.clear() }
        }
        invalidate()
        return true
    }

    private fun touchDown(pointer: Int, x: Float, y: Float) {
        // The gear (and the space around it above the panel) opens the settings
        if (layer == Layer.NORMAL && y < Layout.panelRect.top && x < Layout.gearRect.right + 40f) {
            stopRepeat()
            onOpenSettings?.invoke()
            return
        }
        val key = hitTest(x, y) ?: return
        val kl = look(key) ?: return
        if (!kl.enabled) return
        when (val k = key.kind) {
            is Kind.ModKey -> {
                if (holds.containsKey(k.mod)) return            // the first finger stays in charge
                holds[k.mod] = Hold(pointer, k.side)
                tick()
            }
            is Kind.Caps -> {
                caps = !caps
                press(key, pointer)
            }
            else -> {
                val code = codeFor(key) ?: return
                press(key, pointer)
                sendCode(key, code)
                startRepeat(key, pointer)
            }
        }
    }

    /** Only the finger that pressed a modifier releases it, wherever it lifts. */
    private fun touchUp(pointer: Int) {
        if (pointer == repeatPointer) stopRepeat()
        holds.entries.removeAll { it.value.pointer == pointer }
        pointerKeys.remove(pointer)?.let { pressed.remove(it) }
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
        repeatKey = null
        repeatPointer = -1
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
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

    private fun tick() {
        if (!haptics) return
        val v = vibrator
        if (v != null && v.hasVibrator()) {
            // Label the buzz as touch feedback, so Android applies the touch-vibration
            // setting rather than the media one (often turned down to zero on tablets).
            // Intensity sets the motor strength; where the motor has no strength
            // control, it sets the length of the buzz instead.
            val pct = hapticStrength.coerceIn(10, 100)
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createOneShot(60, (255 * pct / 100).coerceIn(1, 255))
            } else {
                VibrationEffect.createOneShot((15 + 55 * pct / 100).toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
            }
        } else {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
                val up = k.c.uppercaseChar()
                when (l) {
                    Layer.SYM -> symLetters[k.c]?.code
                    Layer.CTRL -> up.code - 64
                    else -> (if (shifted) up else k.c).code
                }
            }
            is Kind.Digit -> if (l == Layer.SYM) symDigits[k.c]?.code else k.c.code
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
        is Kind.Letter -> if (layer == Layer.CTRL) "Ctrl-" + k.c.uppercaseChar() else "'" + code.toChar() + "'"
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
        val t = theme
        val l = layer
        val cursorScreen = l == Layer.CURSOR
        val kind = key.kind

        if (kind is Kind.Panel) {
            if (!cursorScreen) return null
            val isArrow = kind.label in listOf("←", "↑", "↓", "→")
            val size = if (isArrow) 26f else if (key.id.contains("tab")) 17f else 15f
            return Look(key.cell, kind.label, size, !isArrow,
                if (pressed.contains(key.id)) t.pressed else t.key, t.keyText, 1f,
                r(12f, 12f, 12f, 12f), true, null, true)
        }
        if (cursorScreen) {
            if (kind !is Kind.ModKey || kind.mod != Mod.CURSOR || kind.side != holds[Mod.CURSOR]?.side) return null
        }

        var frame = key.cell
        var bg = t.key
        var fg = t.keyText
        var label = ""
        var size = 21f
        var dim = false
        var enabled = true
        var dot: Int? = null
        var radii = r(9f, 9f, 9f, 9f)
        var shadow = true
        val isEnter = kind is Kind.Enter
        val down = if (isEnter) pressed.contains("enterTop") || pressed.contains("enterBottom") else pressed.contains(key.id)

        fun shrinkToModHeight() {
            val h = (key.cell.height() * (if (cursorScreen) 0.65f else Layout.MOD_SCALE)).roundToInt().toFloat()
            val cy = key.cell.centerY()
            frame = RectF(key.cell.left, cy - h / 2, key.cell.right, cy + h / 2)
        }

        when (kind) {
            is Kind.Letter -> {
                val up = kind.c.uppercaseChar()
                label = when (l) {
                    Layer.SYM -> (symLetters[kind.c] ?: ' ').toString()
                    Layer.CTRL -> { if (up == 'C') fg = t.warn; "^$up" }
                    else -> (if (shifted) up else kind.c).toString()
                }
            }
            is Kind.Digit -> label = when (l) {
                Layer.SYM -> (symDigits[kind.c] ?: ' ').toString()
                Layer.CTRL -> "^${kind.c}"
                else -> kind.c.toString()
            }
            is Kind.FKey -> {
                bg = t.fn; size = 13f
                label = (if (l == Layer.CTRL) "^F" else "F") + kind.n
            }
            is Kind.Code -> {
                bg = if (kind.code == 32) t.key else t.fn
                size = 14f; label = kind.label
                if (kind.code == 8) shrinkToModHeight()
                if (l == Layer.CTRL) { dim = true; enabled = false }
            }
            is Kind.Enter -> {
                bg = if (down) t.enterPressed else t.enter
                fg = 0xFFFFFFFF.toInt(); size = 14f
                // Enter is drawn (and touched) as ONE tall key spanning the ASD and ZXC rows.
                // Two halves each had a shadow, which showed through the lower half when the
                // key was dimmed on the Ctrl screen and made it a darker blue.
                if (!kind.top) return null
                label = "Enter"
                frame = RectF(key.cell.left, key.cell.top, key.cell.right, key.cell.top + Layout.ROW_H * 2 + Layout.GAP)
                if (l == Layer.CTRL) { dim = true; enabled = false }
            }
            is Kind.Caps -> {
                bg = t.mod; fg = t.modText; size = 14f; label = "Caps"
                dot = if (caps) t.ok else t.dotOff
                shrinkToModHeight()
                if (l != Layer.NORMAL) { dim = true; enabled = false }      // inactive while a modifier is held
            }
            is Kind.ModKey -> {
                bg = t.mod; fg = t.modText; size = 14f
                label = when (kind.mod) {
                    Mod.SHIFT -> "Shift"
                    Mod.SYM -> "Sym"
                    Mod.CTRL -> "Ctrl"
                    Mod.CURSOR -> "Cursor"
                }
                shrinkToModHeight()
                val h = holds[kind.mod]
                if (h != null) {
                    bg = t.accent; fg = t.accentText
                    if (h.side != kind.side) { dim = true; enabled = false }  // the other one: dimmed orange
                } else if (l != Layer.NORMAL && l != Layer.CURSOR) {
                    dim = true; enabled = false                              // other modifiers locked out
                }
            }
            is Kind.Panel -> return null
        }

        if (down && !isEnter && bg != t.accent) bg = t.pressed
        return Look(frame, label, size, false, bg, fg, if (dim) 0.35f else 1f, radii, shadow, dot, enabled)
    }

    // ---------------- Drawing ----------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val boldFace = Typeface.create("sans-serif", Typeface.BOLD)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val t = theme
        canvas.drawColor(t.outside)
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)

        // The keyboard's own rounded panel, in its background colour
        fill.color = t.bg
        val p = Layout.panelRect
        canvas.drawRoundRect(p, Layout.PANEL_RADIUS, Layout.PANEL_RADIUS, fill)
        drawGear(canvas, t)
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
            c.drawText(k.label, k.frame.centerX(), k.frame.centerY() - (fm.ascent + fm.descent) / 2f, text)
        }
        k.capsDot?.let { dot ->
            fill.color = alpha(dot, k.opacity)
            c.drawCircle(k.frame.right - 11f, k.frame.top + 10f, 4f, fill)
        }
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }

    /** Gear button with the connection dot, just above the panel's top-left corner. */
    private fun drawGear(c: Canvas, t: Theme) {
        val g = Layout.gearRect
        fill.color = t.gearBg
        c.drawRoundRect(g, 7f, 7f, fill)

        // gear: a ring with eight teeth
        val cx = g.left + 13f
        val cy = g.centerY()
        stroke.color = t.gearFg
        stroke.strokeWidth = 1.8f
        c.drawCircle(cx, cy, 4.2f, stroke)
        stroke.strokeWidth = 2.4f
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val ca = Math.cos(a).toFloat()
            val sa = Math.sin(a).toFloat()
            c.drawLine(cx + ca * 5.6f, cy + sa * 5.6f, cx + ca * 7.6f, cy + sa * 7.6f, stroke)
        }

        // connection dot: green connected, amber connecting or keys waiting, red offline
        fill.color = when (statusDot) {
            1 -> if (busy) t.accent else t.ok
            2 -> 0xFFF85149.toInt()
            else -> t.accent
        }
        c.drawCircle(g.right - 11f, cy, 4.5f, fill)
    }
}
