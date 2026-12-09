package com.mmbasic.keyboard

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * A named keyboard: its colours plus how it feels (vibration and key repeat).
 * Each profile is either a Light or a Dark keyboard. Two are built in ("Default Light" and
 * "Default Dark", the original colours); they can't be changed or deleted, only copied.
 * One Light profile and one Dark profile are live; Android's dark mode picks between them.
 */
class Profile(
    val id: String,
    var name: String,
    var dark: Boolean,
    var colours: KeyColours,
    var vibrate: Boolean = true,
    var intensity: Int = 70,       // 10..100 %
    var repeatDelay: Int = 500,    // ms
    var repeatRate: Int = 20,      // repeats per second
) {
    val builtIn: Boolean get() = id == ProfileStore.LIGHT_ID || id == ProfileStore.DARK_ID

    fun copy(): Profile = Profile(id, name, dark, colours.copy(), vibrate, intensity, repeatDelay, repeatRate)

    /** A new profile with this one's colours and feel, under another name. */
    fun copyAs(newName: String, newDark: Boolean): Profile =
        Profile(ProfileStore.newId(), newName, newDark, colours.copy(), vibrate, intensity, repeatDelay, repeatRate)

    fun typeName(): String = if (dark) "Dark" else "Light"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("dark", dark)
        .put("vibrate", vibrate).put("intensity", intensity)
        .put("repeatDelay", repeatDelay).put("repeatRate", repeatRate)
        .put("colours", colours.encode())
}

object ProfileStore {
    const val LIGHT_ID = "default-light"
    const val DARK_ID = "default-dark"
    private const val KEY = "profiles"
    private const val KEY_LIVE_LIGHT = "liveLight"
    private const val KEY_LIVE_DARK = "liveDark"

    fun defaultLight() = Profile(LIGHT_ID, "Default Light", false, KeyColours.defaults(false))
    fun defaultDark() = Profile(DARK_ID, "Default Dark", true, KeyColours.defaults(true))

    fun newId(): String = "p" + System.currentTimeMillis().toString(36) + (1000..9999).random()

    class Loaded(val profiles: List<Profile>, val liveLight: String, val liveDark: String)

    /** All profiles (the two built-in ones first) and which Light and Dark ones are live. */
    fun load(prefs: SharedPreferences): Loaded {
        if (!prefs.contains(KEY)) migrate(prefs)
        val list = arrayListOf(defaultLight(), defaultDark())
        try {
            val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                if (id.isEmpty() || id == LIGHT_ID || id == DARK_ID || list.any { it.id == id }) continue
                val dark = o.optBoolean("dark", false)
                list.add(Profile(
                    id = id,
                    name = o.optString("name", "Keyboard"),
                    dark = dark,
                    colours = KeyColours.decode(o.optString("colours", ""), dark),
                    vibrate = o.optBoolean("vibrate", true),
                    intensity = o.optInt("intensity", 70).coerceIn(10, 100),
                    repeatDelay = o.optInt("repeatDelay", 500),
                    repeatRate = o.optInt("repeatRate", 20),
                ))
            }
        } catch (e: Exception) {
            // unreadable: keep the built-in ones
        }
        return Loaded(list,
            fixLive(list, prefs.getString(KEY_LIVE_LIGHT, LIGHT_ID), dark = false),
            fixLive(list, prefs.getString(KEY_LIVE_DARK, DARK_ID), dark = true))
    }

    /** The live id if it names a profile of the right type, otherwise the built-in one. */
    fun fixLive(list: List<Profile>, id: String?, dark: Boolean): String =
        if (list.any { it.id == id && it.dark == dark }) id!! else if (dark) DARK_ID else LIGHT_ID

    fun save(prefs: SharedPreferences, profiles: List<Profile>, liveLight: String, liveDark: String) {
        val arr = JSONArray()
        for (p in profiles) if (!p.builtIn) arr.put(p.toJson())
        prefs.edit()
            .putString(KEY, arr.toString())
            .putString(KEY_LIVE_LIGHT, fixLive(profiles, liveLight, dark = false))
            .putString(KEY_LIVE_DARK, fixLive(profiles, liveDark, dark = true))
            .apply()
    }

    /**
     * Before profiles (3.12 and earlier) there was one set of Light colours, one set of Dark colours
     * and one Feel setting. Anything changed from the originals becomes "My Light" / "My Dark",
     * and those are made live, so the keyboard looks and feels the same after the update.
     */
    private fun migrate(prefs: SharedPreferences) {
        val vibrate = prefs.getBoolean("haptics", true)
        val intensity = prefs.getInt("intensity", 70)
        val delay = prefs.getInt("repeatDelay", 500)
        val rate = prefs.getInt("repeatRate", 20)
        val feelChanged = !vibrate || intensity != 70 || delay != 500 || rate != 20
        val out = ArrayList<Profile>()
        var liveLight = LIGHT_ID
        var liveDark = DARK_ID
        for (dark in listOf(false, true)) {
            val saved = prefs.getString(if (dark) "coloursDark" else "coloursLight", null)
            val colours = KeyColours.decode(saved, dark)
            val coloursChanged = saved != null && colours.encode() != KeyColours.defaults(dark).encode()
            if (!coloursChanged && !feelChanged) continue
            val p = Profile(newId() + (if (dark) "d" else "l"), if (dark) "My Dark" else "My Light", dark, colours,
                vibrate, intensity, delay, rate)
            out.add(p)
            if (dark) liveDark = p.id else liveLight = p.id
        }
        save(prefs, out, liveLight, liveDark)
    }
}
