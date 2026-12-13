package com.mmbasic.keyboard

import android.content.SharedPreferences

/**
 * Settings › Look & Feel (3.20): how every keyboard behaves, whichever one is live.
 * (Until 3.19 vibration and key repeat belonged to each keyboard.)
 *
 * legend: 0 single legend, 1 the Sym symbol small in the top-left corner, 2 top-right (letter and number keys).
 * Modifier modes: 0 Two fingers (hold it while tapping a key), 2 One finger (once for the next key, twice to lock
 *   on, once more to unlock). 1 (Tap, next key only, no lock) is no longer offered (3.23) but still works.
 * Ctrl legends: whether letter, number and function keys show ^ while Ctrl is on; letters in upper case always,
 *   or following Shift / Caps.
 */
data class Feel(
    val vibrate: Boolean = true,
    val intensity: Int = 70,          // 10..100 %
    val repeatDelay: Int = 500,       // ms
    val repeatRate: Int = 20,         // repeats per second
    val legend: Int = 0,
    val shiftMode: Int = 0,
    val ctrlMode: Int = 0,
    val symMode: Int = 0,
    val cursorMode: Int = 0,
    val caretLetters: Boolean = true,
    val caretDigits: Boolean = true,
    val caretF: Boolean = true,
    val caretUpper: Boolean = true,
) {
    fun modeOf(m: Mod): Int = when (m) {
        Mod.SHIFT -> shiftMode
        Mod.CTRL -> ctrlMode
        Mod.SYM -> symMode
        Mod.CURSOR -> cursorMode
    }

    fun withMode(m: Mod, v: Int): Feel = when (m) {
        Mod.SHIFT -> copy(shiftMode = v)
        Mod.CTRL -> copy(ctrlMode = v)
        Mod.SYM -> copy(symMode = v)
        Mod.CURSOR -> copy(cursorMode = v)
    }
}

object FeelStore {
    private const val SAVED = "feelSaved"

    /** The saved Look & Feel. The first time (after 3.19), vibration and repeat come from the keyboard in use. */
    fun load(prefs: SharedPreferences, inUse: Profile): Feel {
        if (!prefs.getBoolean(SAVED, false)) {
            return Feel(vibrate = inUse.vibrate, intensity = inUse.intensity.coerceIn(10, 100),
                repeatDelay = inUse.repeatDelay, repeatRate = inUse.repeatRate)
        }
        // 0 Two fingers (hold), 2 One finger (tap; twice locks). The plain "Tap" (1) of 3.20 is now One finger.
        fun mode(k: String) = if (prefs.getInt(k, 0) == 0) 0 else 2
        return Feel(
            vibrate = prefs.getBoolean("fVibrate", true),
            intensity = prefs.getInt("fIntensity", 70).coerceIn(10, 100),
            repeatDelay = prefs.getInt("fRepeatDelay", 500),
            repeatRate = prefs.getInt("fRepeatRate", 20),
            legend = prefs.getInt("fLegend", 0).coerceIn(0, 2),
            shiftMode = mode("fShiftMode"),
            ctrlMode = mode("fCtrlMode"),
            symMode = mode("fSymMode"),
            cursorMode = mode("fCursorMode"),
            caretLetters = prefs.getBoolean("fCaretLetters", true),
            caretDigits = prefs.getBoolean("fCaretDigits", true),
            caretF = prefs.getBoolean("fCaretF", true),
            caretUpper = prefs.getBoolean("fCaretUpper", true),
        )
    }

    fun save(prefs: SharedPreferences, f: Feel) {
        prefs.edit()
            .putBoolean(SAVED, true)
            .putBoolean("fVibrate", f.vibrate)
            .putInt("fIntensity", f.intensity)
            .putInt("fRepeatDelay", f.repeatDelay)
            .putInt("fRepeatRate", f.repeatRate)
            .putInt("fLegend", f.legend)
            .putInt("fShiftMode", f.shiftMode)
            .putInt("fCtrlMode", f.ctrlMode)
            .putInt("fSymMode", f.symMode)
            .putInt("fCursorMode", f.cursorMode)
            .putBoolean("fCaretLetters", f.caretLetters)
            .putBoolean("fCaretDigits", f.caretDigits)
            .putBoolean("fCaretF", f.caretF)
            .putBoolean("fCaretUpper", f.caretUpper)
            .apply()
    }
}
