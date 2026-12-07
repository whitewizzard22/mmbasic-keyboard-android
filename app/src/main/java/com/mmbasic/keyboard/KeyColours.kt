package com.mmbasic.keyboard

/**
 * The colours of one keyboard style (Light or Dark), set in Settings > Colours.
 *
 * base: the group colours, by name:
 *   outside, panel                       one colour each
 *   fkey, num, alpha, mod, enter, space,
 *   hi (held key)                        <name>K = key, <name>L = legend
 *   caps (Caps Lock light)               capsK = on, capsL = off
 * singles: keys with colours of their own, by key name -> [key colour, legend colour].
 *   Function keys F1..F12, and the modifier keys Esc, Bksp, Del, Set (the settings cog
 *   shown in place of Del while Ctrl is held), Shift, Caps, Ctrl, Cursor, Sym.
 *   Left and right Shift, Ctrl, Sym and Cursor share one entry.
 */
class KeyColours(
    val base: HashMap<String, Int>,
    val singles: LinkedHashMap<String, IntArray>,
) {
    fun copy(): KeyColours {
        val s = LinkedHashMap<String, IntArray>()
        for ((k, v) in singles) s[k] = v.clone()
        return KeyColours(HashMap(base), s)
    }

    operator fun get(name: String): Int = base[name] ?: 0xFFFF00FF.toInt()

    /** Key and legend colours for a key in [group]; [single] is its own name, if it can have one. */
    fun pair(group: String, single: String?): IntArray {
        if (single != null) {
            singles[single]?.let { return it }
            if (single == "Set") singles["Del"]?.let { return it }   // the cog follows Del
        }
        return intArrayOf(get(group + "K"), get(group + "L"))
    }

    /** The colours a key starts with when it is given colours of its own. */
    fun startFor(id: String): IntArray {
        if (id == "Set") singles["Del"]?.let { return it.clone() }
        val g = groupOf(id)
        return intArrayOf(get(g + "K"), get(g + "L"))
    }

    /** One line of text, for saving. */
    fun encode(): String {
        val a = base.entries.sortedBy { it.key }.joinToString(",") { it.key + "=" + hex(it.value) }
        val b = singles.entries.joinToString(",") { it.key + "=" + hex(it.value[0]) + "/" + hex(it.value[1]) }
        return "$a|$b"
    }

    companion object {
        val FKEYS: List<String> = (1..12).map { "F$it" }
        val MKEYS: List<String> = listOf("Esc", "Bksp", "Del", "Set", "Shift", "Caps", "Ctrl", "Cursor", "Sym")

        fun groupOf(id: String): String = if (id in FKEYS) "fkey" else "mod"

        fun nameOf(id: String): String = when (id) {
            "Set" -> "Settings key (cog)"
            "Bksp" -> "Backspace"
            "Shift", "Ctrl", "Sym", "Cursor" -> "$id (both)"
            else -> id
        }

        fun shortOf(id: String): String = if (id == "Set") "Settings" else id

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
                b["enterK"] = rgb("2F6FDB"); b["enterL"] = rgb("FFFFFF")
                b["spaceK"] = rgb("222933"); b["spaceL"] = rgb("E6EDF3")
                b["hiK"] = rgb("F2A93B"); b["hiL"] = rgb("1A1205")
                b["capsK"] = rgb("56D364"); b["capsL"] = rgb("55606E")
                // Esc, Backspace and Del start in the lighter grey they have always had
                for (id in listOf("Esc", "Bksp", "Del")) singles[id] = intArrayOf(rgb("2B323D"), rgb("E6EDF3"))
            } else {
                b["outside"] = rgb("000000"); b["panel"] = rgb("D1D5DB")
                b["fkeyK"] = rgb("E9ECF0"); b["fkeyL"] = rgb("111418")
                b["numK"] = rgb("FFFFFF"); b["numL"] = rgb("111418")
                b["alphaK"] = rgb("FFFFFF"); b["alphaL"] = rgb("111418")
                b["modK"] = rgb("AAB3BF"); b["modL"] = rgb("111418")
                b["enterK"] = rgb("2563EB"); b["enterL"] = rgb("FFFFFF")
                b["spaceK"] = rgb("FFFFFF"); b["spaceL"] = rgb("111418")
                b["hiK"] = rgb("E39A2D"); b["hiL"] = rgb("1A1205")
                b["capsK"] = rgb("2EA043"); b["capsL"] = rgb("7F8894")
                for (id in listOf("Esc", "Bksp", "Del")) singles[id] = intArrayOf(rgb("E9ECF0"), rgb("111418"))
            }
            return KeyColours(b, singles)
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
                if (parts.size > 1) {
                    d.singles.clear()
                    for (e in parts[1].split(",")) {
                        if (e.isEmpty()) continue
                        val kv = e.split("=")
                        if (kv.size != 2) continue
                        val v = kv[1].split("/")
                        if (v.size == 2 && (kv[0] in FKEYS || kv[0] in MKEYS)) {
                            d.singles[kv[0]] = intArrayOf(v[0].toLong(16).toInt(), v[1].toLong(16).toInt())
                        }
                    }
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
