package com.mmbasic.keyboard

/**
 * The colours of one keyboard style (Light or Dark), set in Settings > Colours.
 *
 * base: the group colours, by name:
 *   outside, panel                         one colour each
 *   fkey, num, alpha, mod, cur, enter,
 *   space, hi (held key)                   <name>K = key, <name>L = legend
 *   caps (Caps Lock light)                 capsK = on, capsL = off
 *   lock (lock lights, 3.20)               lockK = on, lockL = off: on Shift, Ctrl, Sym and Cursor when they are
 *                                          set to Tap or Tap ×2 (Settings › Modifier keys). Each of them can have
 *                                          its own: lockShiftK / lockShiftL etc.; 0 = the same as lockK / lockL.
 * singles: keys with colours of their own, by key name -> [key colour, legend colour]:
 *   F1..F12; d1..d0 (number keys); la..lz (letter keys); Esc, Bksp, Del, Shift, Caps, Ctrl,
 *   Cursor, Sym; and the
 *   Cursor-screen keys Home, End, PgUp, PgDn, Tab, STab, Left, Up, Down, Right.
 *   Left and right Shift, Ctrl, Sym and Cursor share one entry.
 * layerGroups / layerSingles: colours used while Sym ("sym") or Ctrl ("ctrl") is held, for a whole
 *   group or for single keys, as [key colour, legend colour]. 0 means "same as Normal" for that part;
 *   anything not set uses the normal colours. The settings cog is Del on the Ctrl layer.
 * sym (3.17): the character each of the 36 number and letter keys types on the Sym layer, in SLOTS order
 *   (space = blank). Symbols can be moved between keys; their Sym colours move with them.
 */
class KeyColours(
    val base: HashMap<String, Int>,
    val singles: LinkedHashMap<String, IntArray>,
    val layerGroups: HashMap<String, HashMap<String, IntArray>>,
    val layerSingles: HashMap<String, LinkedHashMap<String, IntArray>>,
) {
    var sym: CharArray = DEFAULT_SYM.toCharArray()

    fun copy(): KeyColours {
        val s = LinkedHashMap<String, IntArray>()
        for ((k, v) in singles) s[k] = v.clone()
        val lg = HashMap<String, HashMap<String, IntArray>>()
        for ((k, v) in layerGroups) { val m = HashMap<String, IntArray>(); for ((a, b) in v) m[a] = b.clone(); lg[k] = m }
        val ls = HashMap<String, LinkedHashMap<String, IntArray>>()
        for ((k, v) in layerSingles) { val m = LinkedHashMap<String, IntArray>(); for ((a, b) in v) m[a] = b.clone(); ls[k] = m }
        return KeyColours(HashMap(base), s, lg, ls).also { it.sym = sym.clone() }
    }

    // ---- the Sym layer's symbols (3.17) ----

    /** The symbol a number or letter key types on the Sym layer ("" if blank or not such a key). */
    fun symOf(id: String): String {
        val i = SLOTS.indexOf(id)
        if (i < 0 || sym[i] == ' ') return ""
        return sym[i].toString()
    }

    /** What a key shows on a layer: like labelOf, but with this keyboard's own Sym symbols. */
    fun label(id: String, layer: String?): String = if (layer == "sym" && id in SLOTS) symOf(id) else labelOf(id, layer)

    /** A key's colours on the Sym layer, as [key, legend]. */
    fun symColours(id: String): IntArray {
        val g = groupOf(id)
        val p = pair(g, id)
        return intArrayOf(keyOn("sym", g, id, p[0]), legendOn("sym", g, id, p[1]))
    }

    /** Give a key these Sym colours, storing only what differs from what it would have anyway. */
    private fun setSymColours(id: String, c: IntArray) {
        val m = layerSingles.getOrPut("sym") { LinkedHashMap() }
        m.remove(id)
        val now = symColours(id)
        if (now[0] == c[0] && now[1] == c[1]) return
        m[id] = intArrayOf(if (now[0] == c[0]) 0 else c[0], if (now[1] == c[1]) 0 else c[1])
    }

    /** Swap the symbols on two keys; each symbol takes its key and legend colours with it. */
    fun swapSym(a: String, b: String) {
        val i = SLOTS.indexOf(a)
        val j = SLOTS.indexOf(b)
        if (i < 0 || j < 0 || i == j) return
        val ca = symColours(a)
        val cb = symColours(b)
        val t = sym[i]; sym[i] = sym[j]; sym[j] = t
        setSymColours(b, ca)
        setSymColours(a, cb)
    }

    /**
     * Put the symbols where places has them (another keyboard's layout, or the original one).
     * Every symbol keeps the colours it has on THIS keyboard.
     */
    fun placeSyms(places: CharArray) {
        if (places.size != SLOTS.size) return
        // this keyboard's colours, by symbol (a symbol may be on more than one key; blanks too)
        val byChar = HashMap<Char, MutableList<IntArray>>()
        for ((i, id) in SLOTS.withIndex()) byChar.getOrPut(sym[i]) { ArrayList() }.add(symColours(id))
        sym = places.clone()
        for ((i, id) in SLOTS.withIndex()) {
            val list = byChar[sym[i]]
            if (list != null && list.isNotEmpty()) setSymColours(id, list.removeAt(0))
            else layerSingles["sym"]?.remove(id)        // a symbol this keyboard didn't have: its group's colours
        }
    }

    /** How many keys have a different symbol from the original layout. */
    fun symMoved(): Int = SLOTS.indices.count { sym[it] != DEFAULT_SYM[it] }

    operator fun get(name: String): Int = base[name] ?: 0xFFFF00FF.toInt()

    /** A modifier's lock light colours, [on, off]; name is "Shift", "Ctrl", "Sym" or "Cursor". */
    fun lightOf(name: String): IntArray {
        val on = base["lock${name}K"] ?: 0
        val off = base["lock${name}L"] ?: 0
        return intArrayOf(if (on != 0) on else get("lockK"), if (off != 0) off else get("lockL"))
    }

    /** A status corner colour (3.27): set by hand, or automatic against bg (normally the outer border). */
    fun statusOf(id: String, bg: Int = get("outside")): Int {
        val own = base["${id}K"] ?: 0
        return if (own != 0) own else autoStatus(id, bg)
    }

    fun statusOwn(id: String): Boolean = (base["${id}K"] ?: 0) != 0

    /** The status corner's backing patch: 0 automatic, 1 always, 2 never. */
    val statusPatch: Int get() = (base["stPatchK"] ?: 0).coerceIn(0, 2)

    /** True if a modifier's lock light has colours of its own. */
    fun lightOwn(name: String): Boolean = (base["lock${name}K"] ?: 0) != 0 || (base["lock${name}L"] ?: 0) != 0

    /** Key and legend colours for a key in [group]; [single] is its own name, if it can have one. */
    fun pair(group: String, single: String?): IntArray {
        if (single != null) singles[single]?.let { return it }
        return intArrayOf(get(group + "K"), get(group + "L"))
    }

    /** The legend colour while a layer is showing ("sym", "ctrl", or null for normal). */
    fun legendOn(layer: String?, group: String, single: String?, normal: Int): Int = onLayer(layer, group, single, 1, normal)

    /** The key colour while a layer is showing ("sym", "ctrl", or null for normal). */
    fun keyOn(layer: String?, group: String, single: String?, normal: Int): Int = onLayer(layer, group, single, 0, normal)

    private fun onLayer(layer: String?, group: String, single: String?, part: Int, normal: Int): Int {
        if (layer == null) return normal
        if (single != null) layerSingles[layer]?.get(single)?.let { if (it[part] != 0) return it[part] }
        layerGroups[layer]?.get(group)?.let { if (it[part] != 0) return it[part] }
        return normal
    }

    /** The colours a key starts with when it is given colours of its own. */
    fun startFor(id: String): IntArray = pair(groupOf(id), id).clone()

    /** Colour the Sym legends by type: brackets, maths, punctuation, other. */
    fun applyTypes(dark: Boolean) {
        val m = layerSingles.getOrPut("sym") { LinkedHashMap() }
        val types = if (dark) TYPES_DARK else TYPES_LIGHT
        for ((chars, colour) in types) {
            for (id in NKEYS + AKEYS) {
                val sym = label(id, "sym")
                if (sym.isNotEmpty() && chars.contains(sym)) m[id] = intArrayOf(m[id]?.get(0) ?: 0, colour)
            }
        }
    }

    /** One line of text, for saving. */
    fun encode(): String {
        val a = base.entries.sortedBy { it.key }.joinToString(",") { it.key + "=" + hex(it.value) }
        val b = singles.entries.joinToString(",") { it.key + "=" + hex(it.value[0]) + "/" + hex(it.value[1]) }
        fun enc(m: Map<String, IntArray>?) = (m ?: emptyMap()).entries.joinToString(",") { it.key + "=" + hex(it.value[0]) + "/" + hex(it.value[1]) }
        // 7th part (3.17): the Sym symbols, as 2 hex digits each (they include the separator characters)
        val g = sym.joinToString("") { String.format("%02X", it.code and 0xFF) }
        return listOf(a, b, enc(layerGroups["sym"]), enc(layerSingles["sym"]), enc(layerGroups["ctrl"]), enc(layerSingles["ctrl"]), g).joinToString("|")
    }

    companion object {
        val FKEYS: List<String> = (1..12).map { "F$it" }
        val NKEYS: List<String> = "1234567890".map { "d$it" }
        val AKEYS: List<String> = "qwertyuiopasdfghjklzxcvbnm".map { "l$it" }
        val MKEYS: List<String> = listOf("Esc", "Bksp", "Del", "Shift", "Caps", "Ctrl", "Cursor", "Sym")
        val CKEYS: List<String> = listOf("Home", "End", "PgUp", "PgDn", "Tab", "STab", "Left", "Up", "Down", "Right")
        /** The modifiers that can have a lock light (3.20). */
        val LIGHT_KEYS: List<String> = listOf("Shift", "Sym", "Ctrl", "Cursor")

        /**
         * The status corner (3.27): connection symbol and battery in the outer border, top right.
         * stOk connected, stTry connecting / keys waiting, stNone no dongle, stText the percentage and battery outline,
         * stLow battery low, stChg charging. Each is automatic (0) unless set by hand.
         */
        val STATUS_KEYS: List<String> = listOf("stOk", "stTry", "stNone", "stText", "stLow", "stChg")

        /** Each status colour's light and dark shade; the one that stands out more against the background is used. */
        private val STATUS_SHADES = mapOf(
            "stOk" to intArrayOf(0xFF56D364.toInt(), 0xFF1A7F37.toInt()),
            "stChg" to intArrayOf(0xFF56D364.toInt(), 0xFF1A7F37.toInt()),
            "stTry" to intArrayOf(0xFFE3B341.toInt(), 0xFF9A6700.toInt()),
            "stNone" to intArrayOf(0xFFFF7B72.toInt(), 0xFFB62324.toInt()),
            "stLow" to intArrayOf(0xFFFF7B72.toInt(), 0xFFB62324.toInt()),
        )

        /** The automatic colour of a status part on background bg. */
        fun autoStatus(id: String, bg: Int): Int {
            if (id == "stText") return if (luminance(bg) < 0.3) 0xFFF0F3F6.toInt() else 0xFF14171C.toInt()
            val s = STATUS_SHADES[id] ?: return 0xFFFFFFFF.toInt()
            return if (contrast(s[0], bg) >= contrast(s[1], bg)) s[0] else s[1]
        }
        private val GROUP_KEYS = mapOf("fkey" to FKEYS, "num" to NKEYS, "alpha" to AKEYS, "mod" to MKEYS, "cur" to CKEYS)

        fun keysOf(group: String): List<String> = GROUP_KEYS[group] ?: emptyList()

        /** The keys whose Sym symbols can be moved: the number keys, then the letter keys (QWERTY positions). */
        val SLOTS: List<String> = NKEYS + AKEYS

        /** Groups that can have their own colours on the Sym and Ctrl layers. */
        private val LAYER_GROUPS = setOf("fkey", "num", "alpha", "mod", "cur", "enter", "space")

        fun groupOf(id: String): String {
            for ((g, ids) in GROUP_KEYS) if (id in ids) return g
            return "mod"
        }

        private val SYM_LETTERS = mapOf(
            'q' to "`", 'w' to "~", 'e' to "|", 'r' to "\\", 't' to "[", 'y' to "]", 'u' to "{", 'i' to "}", 'o' to "<", 'p' to ">",
            'a' to ";", 's' to ":", 'd' to "'", 'f' to "\"", 'g' to "=", 'h' to "+", 'j' to "-", 'k' to "_", 'l' to "?",
            'z' to ",", 'x' to ".", 'c' to "/", 'v' to "%", 'b' to "&", 'n' to "*", 'm' to "@",
        )
        private val SYM_DIGITS = mapOf(
            '1' to "!", '2' to "@", '3' to "#", '4' to "\$", '5' to "%", '6' to "^", '7' to "&", '8' to "*", '9' to "(", '0' to ")",
        )
        /** The original Sym symbols, in SLOTS order. */
        val DEFAULT_SYM: String by lazy {
            SLOTS.joinToString("") { id -> (if (id[0] == 'd') SYM_DIGITS[id[1]] else SYM_LETTERS[id[1]]) ?: " " }
        }

        private val NAMES = mapOf(
            "Bksp" to "Bksp", "PgUp" to "Pg Up", "PgDn" to "Pg Dn", "STab" to "Shift-Tab",
            "Left" to "←", "Up" to "↑", "Down" to "↓", "Right" to "→",
        )

        /** What a key shows on a layer ("sym", "ctrl", or null for normal). */
        fun labelOf(id: String, layer: String?): String {
            if (id.length == 2 && id[0] == 'd' && id[1].isDigit()) {
                val c = id[1]
                return when (layer) { "sym" -> SYM_DIGITS[c] ?: ""; "ctrl" -> "^$c"; else -> c.toString() }
            }
            if (id.length == 2 && id[0] == 'l' && id[1].isLowerCase()) {
                val c = LetterLayout.letter(id[1])           // QWERTY, QWERTZ or AZERTY (Settings › Typing)
                return when (layer) { "sym" -> SYM_LETTERS[c] ?: ""; "ctrl" -> "^" + c.uppercaseChar(); else -> c.toString() }
            }
            if (id in FKEYS) return if (layer == "ctrl") "^$id" else id
            if (id == "Del" && layer == "ctrl") return "Settings"         // Del shows the settings cog
            return NAMES[id] ?: id
        }

        /** A key's name for a heading. */
        fun nameOf(id: String): String = when (id) {
            "Bksp" -> "Backspace"
            "Shift", "Ctrl", "Sym", "Cursor" -> "$id (both)"
            else -> labelOf(id, null)
        }

        private val TYPES_LIGHT = listOf(
            "()[]{}<>" to rgb("0550AE"), "+-*/=%^" to rgb("953800"), ";:'\",.?!" to rgb("116329"), "`~|\\@#\$&_" to rgb("8250DF"))
        private val TYPES_DARK = listOf(
            "()[]{}<>" to rgb("79C0FF"), "+-*/=%^" to rgb("FFA657"), ";:'\",.?!" to rgb("7EE787"), "`~|\\@#\$&_" to rgb("D2A8FF"))

        private fun hex(v: Int) = String.format("%08X", v)
        private fun rgb(s: String): Int = (0xFF000000L or s.toLong(16)).toInt()

        fun defaults(dark: Boolean): KeyColours {
            val b = HashMap<String, Int>()
            val singles = LinkedHashMap<String, IntArray>()
            if (dark) {
                b["outside"] = rgb("2A2F37"); b["panel"] = rgb("0E1116")
                b["fkeyK"] = rgb("2B323D"); b["fkeyL"] = rgb("E6EDF3")
                b["numK"] = rgb("222933"); b["numL"] = rgb("E6EDF3")
                b["alphaK"] = rgb("222933"); b["alphaL"] = rgb("E6EDF3")
                b["modK"] = rgb("36404D"); b["modL"] = rgb("E6EDF3")
                b["curK"] = rgb("222933"); b["curL"] = rgb("E6EDF3")
                b["enterK"] = rgb("2F6FDB"); b["enterL"] = rgb("FFFFFF")
                b["spaceK"] = rgb("222933"); b["spaceL"] = rgb("E6EDF3")
                b["hiK"] = rgb("F2A93B"); b["hiL"] = rgb("1A1205")
                b["capsK"] = rgb("56D364"); b["capsL"] = rgb("55606E")
                b["lockK"] = rgb("56D364"); b["lockL"] = rgb("2A313B")
                // Esc, Backspace and Del start in the lighter grey they have always had
                for (id in listOf("Esc", "Bksp", "Del")) singles[id] = intArrayOf(rgb("2B323D"), rgb("E6EDF3"))
            } else {
                b["outside"] = rgb("000000"); b["panel"] = rgb("D1D5DB")
                b["fkeyK"] = rgb("E9ECF0"); b["fkeyL"] = rgb("111418")
                b["numK"] = rgb("FFFFFF"); b["numL"] = rgb("111418")
                b["alphaK"] = rgb("FFFFFF"); b["alphaL"] = rgb("111418")
                b["modK"] = rgb("AAB3BF"); b["modL"] = rgb("111418")
                b["curK"] = rgb("FFFFFF"); b["curL"] = rgb("111418")
                b["enterK"] = rgb("2563EB"); b["enterL"] = rgb("FFFFFF")
                b["spaceK"] = rgb("FFFFFF"); b["spaceL"] = rgb("111418")
                b["hiK"] = rgb("E39A2D"); b["hiL"] = rgb("1A1205")
                b["capsK"] = rgb("2EA043"); b["capsL"] = rgb("7F8894")
                b["lockK"] = rgb("2EA043"); b["lockL"] = rgb("8A939E")
                for (id in listOf("Esc", "Bksp", "Del")) singles[id] = intArrayOf(rgb("E9ECF0"), rgb("111418"))
            }
            for (m in LIGHT_KEYS) { b["lock${m}K"] = 0; b["lock${m}L"] = 0 }     // 0 = same as the Lock lights
            for (s in STATUS_KEYS) b["${s}K"] = 0                                  // 0 = automatic (3.27)
            b["stPatchK"] = 0                                                      // 0 automatic, 1 always, 2 never
            val lg = HashMap<String, HashMap<String, IntArray>>()
            lg["sym"] = HashMap(); lg["ctrl"] = HashMap()
            val ls = HashMap<String, LinkedHashMap<String, IntArray>>()
            ls["sym"] = LinkedHashMap()
            // ^C (stop the running program) has always been red
            ls["ctrl"] = linkedMapOf("lc" to intArrayOf(0, if (dark) rgb("FF8A80") else rgb("B42318")))
            return KeyColours(b, singles, lg, ls)
        }

        private fun isKey(id: String) = GROUP_KEYS.values.any { id in it }

        /** "id=KEY/LEGEND,..." (3.10), or "id=LEGEND,..." as 3.9 saved it. */
        private fun readMap(s: String, into: MutableMap<String, IntArray>) {
            into.clear()
            for (e in s.split(",")) {
                if (e.isEmpty()) continue
                val kv = e.split("=")
                if (kv.size != 2 || !(isKey(kv[0]) || kv[0] in LAYER_GROUPS)) continue
                val v = kv[1].split("/")
                into[kv[0]] = if (v.size == 2) intArrayOf(v[0].toLong(16).toInt(), v[1].toLong(16).toInt())
                    else intArrayOf(0, v[0].toLong(16).toInt())
            }
        }

        /** Read colours saved by encode(); anything missing or unreadable takes the default. */
        fun decode(s: String?, dark: Boolean): KeyColours {
            val d = defaults(dark)
            if (s.isNullOrEmpty()) return d
            return try {
                val parts = s.split("|")
                for (e in parts[0].split(",")) {
                    val kv = e.split("=")
                    if (kv.size == 2 && d.base.containsKey(kv[0])) d.base[kv[0]] = kv[1].toLong(16).toInt()
                }
                var oldCog: IntArray? = null     // 3.8 / 3.9 kept the settings cog as "Set"
                if (parts.size > 1) {
                    d.singles.clear()
                    for (e in parts[1].split(",")) {
                        if (e.isEmpty()) continue
                        val kv = e.split("=")
                        if (kv.size != 2) continue
                        val v = kv[1].split("/")
                        if (v.size != 2) continue
                        val pair = intArrayOf(v[0].toLong(16).toInt(), v[1].toLong(16).toInt())
                        if (kv[0] == "Set") oldCog = pair else if (isKey(kv[0])) d.singles[kv[0]] = pair
                    }
                }
                if (parts.size >= 6) {
                    readMap(parts[2], d.layerGroups.getValue("sym"))
                    readMap(parts[3], d.layerSingles.getValue("sym"))
                    readMap(parts[4], d.layerGroups.getValue("ctrl"))
                    readMap(parts[5], d.layerSingles.getValue("ctrl"))
                }
                oldCog?.let { cog -> d.layerSingles.getValue("ctrl").getOrPut("Del") { cog } }
                if (parts.size >= 7 && parts[6].length == SLOTS.size * 2) {
                    d.sym = CharArray(SLOTS.size) { parts[6].substring(it * 2, it * 2 + 2).toInt(16).toChar() }
                }
                d
            } catch (e: Exception) {
                defaults(dark)
            }
        }

        // ---- colour arithmetic ----

        fun red(c: Int) = (c shr 16) and 0xFF
        fun green(c: Int) = (c shr 8) and 0xFF
        fun blue(c: Int) = c and 0xFF
        fun rgbOf(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

        /** a moved towards b by t (0..1). */
        fun mix(a: Int, b: Int, t: Float): Int = rgbOf(
            (red(a) + (red(b) - red(a)) * t).toInt(),
            (green(a) + (green(b) - green(a)) * t).toInt(),
            (blue(a) + (blue(b) - blue(a)) * t).toInt())

        fun luminance(c: Int): Double {
            fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(red(c)) + 0.7152 * ch(green(c)) + 0.0722 * ch(blue(c))
        }

        fun contrast(a: Int, b: Int): Double {
            val x = luminance(a); val y = luminance(b)
            return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
        }
    }
}
