package com.mmbasic.keyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var keyboard: KeyboardView
    private lateinit var link: PicoLink
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    @Volatile private var wifi: Network? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // stay awake while typing
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        keyboard = KeyboardView(this)
        keyboard.theme = if (prefs.getBoolean("light", false)) Theme.LIGHT else Theme.DARK
        keyboard.haptics = prefs.getBoolean("haptics", true)
        setContentView(keyboard)

        val host = prefs.getString("host", "192.168.4.1") ?: "192.168.4.1"
        val port = prefs.getInt("port", 5000)
        keyboard.statusText = "$host:$port"

        link = PicoLink(host, port, { wifi }) { status ->
            main.post {
                val h = prefs.getString("host", "192.168.4.1")
                val p = prefs.getInt("port", 5000)
                when (status) {
                    is PicoLink.Status.Connecting -> { keyboard.statusDot = 0; keyboard.statusText = "Connecting to $h…" }
                    is PicoLink.Status.Connected -> { keyboard.statusDot = 1; keyboard.statusText = "$h:$p" }
                    is PicoLink.Status.Offline -> { keyboard.statusDot = 2; keyboard.statusText = status.reason }
                }
            }
        }
        keyboard.onSend = { bytes ->
            link.send(bytes)
            keyboard.busy = true
        }
        keyboard.onOpenSettings = { showSettings() }

        watchWifi()
        link.start()
        pollBusy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullScreen()
    }

    override fun onDestroy() {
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
    private fun pollBusy() {
        keyboard.busy = link.unconfirmed() > 0
        main.postDelayed({ pollBusy() }, 150)
    }

    @Suppress("DEPRECATION")
    private fun showSettings() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad * 2, pad, pad * 2, 0)
        }
        fun caption(s: String) = TextView(this).apply { text = s; setPadding(0, pad / 2, 0, 0) }

        val hostField = EditText(this).apply {
            setText(prefs.getString("host", "192.168.4.1"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val portField = EditText(this).apply {
            setText(prefs.getInt("port", 5000).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        val lightSwitch = Switch(this).apply { text = "Light style"; isChecked = prefs.getBoolean("light", false) }
        val hapticSwitch = Switch(this).apply { text = "Key-press vibration"; isChecked = prefs.getBoolean("haptics", true) }

        box.addView(caption("Pico address"))
        box.addView(hostField)
        box.addView(caption("Port"))
        box.addView(portField)
        box.addView(lightSwitch)
        box.addView(hapticSwitch)
        box.addView(caption("Join the PicoKeyboard Wi-Fi in Android's settings first. If Android warns it has no internet, choose to stay connected."))

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Settings")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val host = hostField.text.toString().trim().ifEmpty { "192.168.4.1" }
                val port = portField.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: 5000
                prefs.edit()
                    .putString("host", host)
                    .putInt("port", port)
                    .putBoolean("light", lightSwitch.isChecked)
                    .putBoolean("haptics", hapticSwitch.isChecked)
                    .apply()
                keyboard.theme = if (lightSwitch.isChecked) Theme.LIGHT else Theme.DARK
                keyboard.haptics = hapticSwitch.isChecked
                link.update(host, port)
            }
            .setOnDismissListener { goFullScreen() }
            .show()
    }
}
