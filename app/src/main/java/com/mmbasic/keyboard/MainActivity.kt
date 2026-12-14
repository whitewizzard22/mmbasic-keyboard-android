package com.mmbasic.keyboard

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

class MainActivity : Activity() {

    private lateinit var keyboard: KeyboardView
    private lateinit var link: PicoLink
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    @Volatile private var wifi: Network? = null
    private var linkState = 0          // 0 connecting, 1 connected, 2 offline
    private var btMode = false         // 3.29: Bluetooth picked in Settings (not built yet: nothing is sent)
    private var linkReason = ""
    private var settingsOpen = false
    private var settingsScreen: SettingsScreen? = null     // 3.30: so Settings can follow Android's light/dark
    private var linkHost = ""          // the address the link is using now
    private var linkPort = 0
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    // 3.27: the battery level and charging, shown in the status corner (no permission needed)
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { readBattery(i) }
    }

    private fun readBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        Battery.pct = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        Battery.charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (::keyboard.isInitialized) keyboard.invalidate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)                               // 3.19: record why the app closes
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // stay awake while typing
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        keyboard = KeyboardView(this)
        setContentView(keyboard)
        applyToKeyboard(loadSettings())

        val s = loadSettings()
        linkHost = s.host; linkPort = s.port
        link = PicoLink(s.host, s.port, { wifi }) { status ->
            main.post {
                when (status) {
                    is PicoLink.Status.Connecting -> { linkState = 0; linkReason = "" }
                    is PicoLink.Status.Connected -> { linkState = 1; linkReason = "" }
                    is PicoLink.Status.Offline -> { linkState = 2; linkReason = status.reason }
                }
                keyboard.statusDot = if (btMode) 2 else linkState
            }
        }
        keyboard.onSend = { bytes ->
            // 3.29: Bluetooth can be picked but isn't built yet, so nothing is sent while it is
            if (!btMode) {
                link.send(bytes)
            }
        }
        // Repeats pause while more than a few keys are waiting for the Pico
        keyboard.canRepeat = { btMode || link.unconfirmed() < 4 }
        keyboard.onOpenSettings = { showSettings() }

        watchWifi()
        link.start()
        pollBusy()
        try {
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { readBattery(it) }
        } catch (t: Throwable) {
            // no battery reading: the status corner just shows the connection
        }
        main.postDelayed({ showCrashReport() }, 600)
    }

    /** 3.19: if the app closed unexpectedly last time, say why (once), with a Copy button. */
    private fun showCrashReport() {
        if (isFinishing) return
        val report: String = (try { CrashLog.takeReport(this) } catch (t: Throwable) { null }) ?: return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = android.widget.TextView(this).apply {
            setText(report)
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(text) }
        val d = android.app.AlertDialog.Builder(this)
            .setTitle("The app closed unexpectedly last time")
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MMBasic Keys crash report", report))
                android.widget.Toast.makeText(this, "Report copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .create()
        d.setOnDismissListener { goFullScreen() }
        d.show()
        hideBars(d.window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullScreen()
    }

    /** Android switched between light and dark: follow it (the link to the Pico is not disturbed). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyToKeyboard(loadSettings())
        settingsScreen?.systemDarkChanged(systemDark())     // 3.30: Settings follows too, if it is open
    }

    /** Android's own dark-mode setting, as it is now. */
    private fun systemDark() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun onPause() {
        keyboard.stopHaptics()          // never leave a buzz running in the background
        super.onPause()
    }

    override fun onDestroy() {
        try { unregisterReceiver(batteryReceiver) } catch (t: Throwable) { }
        link.stop()
        wifiCallback?.let {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
        }
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Hide the status and navigation bars; a swipe from the edge shows them briefly. */
    @Suppress("DEPRECATION")
    private fun goFullScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN)
        }
    }

    /** Track the Wi-Fi network (even though it has no internet) so the link can use it. */
    private fun watchWifi() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifi = network
                link.reconnect()
            }
            override fun onLost(network: Network) {
                if (wifi == network) wifi = null
            }
        }
        wifiCallback = cb
        try {
            cm.requestNetwork(request, cb)
        } catch (e: Exception) {
            wifiCallback = null   // fall back to the default network
        }
    }

    /** Amber dot while keys are waiting for the Pico's confirmation. */
    /**
     * 3.31: amber only when the Pico has confirmed nothing for about 1/3 s while keys are waiting, so
     * normal typing (and holding a key to repeat) stays green. Checked every 100 ms.
     */
    private var lastUnconfirmed = 0
    private var waitingSince = 0L
    private fun pollBusy() {
        val n = if (btMode) 0 else link.unconfirmed()
        val now = android.os.SystemClock.uptimeMillis()
        if (n == 0) waitingSince = 0L
        else if (waitingSince == 0L || n < lastUnconfirmed) waitingSince = now   // new wait, or the Pico confirmed some
        lastUnconfirmed = n
        keyboard.busy = waitingSince != 0L && now - waitingSince >= 330
        main.postDelayed({ pollBusy() }, 100)
    }

    // ---------------- Settings ----------------

    private fun loadSettings(): Settings {
        val loaded = ProfileStore.load(prefs)
        val s = Settings(
            host = prefs.getString("host", "192.168.4.1") ?: "192.168.4.1",
            port = prefs.getInt("port", 5000),
            // Light or dark follows Android's own dark-mode setting
            dark = systemDark(),
            profiles = loaded.profiles,
            liveLight = loaded.liveLight,
            liveDark = loaded.liveDark,
            layout = prefs.getString("letterLayout", "QWERTY")?.takeIf { it in LetterLayout.NAMES } ?: "QWERTY",
            bt = prefs.getBoolean("linkBt", false),
            pairCode = prefs.getString("pairCode", "") ?: "",
        )
        // Look & Feel is for every keyboard (3.20); the first time it starts from the keyboard in use
        return s.copy(feel = FeelStore.load(prefs, s.live()))
    }

    /** The keyboard takes the live Light or Dark profile, whichever Android's dark mode asks for. */
    private fun applyToKeyboard(s: Settings) {
        LetterLayout.current = s.layout                 // QWERTY, QWERTZ or AZERTY, for every keyboard
        // 3.30: light or dark always comes from Android as it is now, never from an older copy of the settings
        val p = s.copy(dark = systemDark()).live()
        keyboard.theme = if (p.dark) Theme.DARK else Theme.LIGHT
        keyboard.colours = p.colours
        keyboard.applyFeel(s.feel)
        // 3.29: the status corner shows the link picked in Settings > Connection
        btMode = s.bt
        keyboard.linkType = if (s.bt) 1 else 0
        keyboard.statusDot = if (s.bt) 2 else linkState
    }

    private fun showSettings() {
        if (settingsOpen) return
        settingsOpen = true
        // The long buzz has had its moment; make sure nothing keeps vibrating behind the settings
        main.postDelayed({ keyboard.stopHaptics() }, 400)
        settingsScreen = SettingsScreen(
            this, loadSettings(),
            status = { LinkStatus(linkState, linkReason, link.unconfirmed(), keyboard.lastSent) },
            // Called after every change (Settings saves as it goes) and once more when it closes
            onSave = { s ->
                prefs.edit()
                    .putString("host", s.host)
                    .putInt("port", s.port)
                    .putString("letterLayout", s.layout)
                    .putBoolean("linkBt", s.bt)
                    .putString("pairCode", s.pairCode)
                    .apply()
                ProfileStore.save(prefs, s.profiles, s.liveLight, s.liveDark)
                FeelStore.save(prefs, s.feel)
                applyToKeyboard(s)
                if (s.host != linkHost || s.port != linkPort) {
                    linkHost = s.host; linkPort = s.port
                    link.update(s.host, s.port)
                }
            },
            onClosed = { settingsOpen = false; settingsScreen = null; keyboard.clearLatches(); goFullScreen() },
        )
        settingsScreen?.show { d -> hideBars(d.window) }
    }

    /** Hide the system bars on a dialog's window too. */
    @Suppress("DEPRECATION")
    private fun hideBars(w: android.view.Window?) {
        w ?: return
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
            w.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            w.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN)
        }
    }
}
