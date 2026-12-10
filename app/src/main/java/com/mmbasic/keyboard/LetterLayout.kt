package com.mmbasic.keyboard

/**
 * The letter layout for every keyboard (Settings › Typing, 3.17): QWERTY, QWERTZ or AZERTY.
 * Only the letters change places; the keys themselves (and their colours and Sym symbols) stay where they are.
 * Keys are named by their QWERTY position ("lq", "lz" ...); letter() says which letter such a key types.
 * The keyboard's rows hold 10 / 9 / 7 letters, so on AZERTY M stays on the bottom row.
 */
object LetterLayout {
    val NAMES = listOf("QWERTY", "QWERTZ", "AZERTY")

    @Volatile var current = "QWERTY"

    private val SWAPS = mapOf(
        "QWERTZ" to mapOf('y' to 'z', 'z' to 'y'),
        "AZERTY" to mapOf('q' to 'a', 'a' to 'q', 'w' to 'z', 'z' to 'w'),
    )

    /** The letter (lower case) that the key at a QWERTY position types in a layout. */
    fun letter(qwerty: Char, layout: String = current): Char = SWAPS[layout]?.get(qwerty) ?: qwerty

    /** The three letter rows of a layout, as the keyboard shows them. */
    fun rows(layout: String): List<String> =
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row -> row.map { letter(it, layout) }.joinToString("") }

    /** Which countries use a layout, for the Typing tab. */
    fun countries(layout: String): String = when (layout) {
        "QWERTZ" -> "Germany, Austria, Switzerland, Czechia, Slovakia, Hungary, the Balkans…"
        "AZERTY" -> "France, Belgium"
        else -> "UK, US, Ireland, Spain, Italy, Portugal, Netherlands, Nordic countries…"
    }

    /** One line on what changes. */
    fun note(layout: String): String = when (layout) {
        "QWERTZ" -> "Y and Z swap places."
        "AZERTY" -> "A↔Q and Z↔W swap. M stays on the bottom row (in France it ends the middle row)."
        else -> "The standard layout."
    }
}
