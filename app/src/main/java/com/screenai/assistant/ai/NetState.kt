package com.screenai.assistant.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live internet state from a ConnectivityManager.NetworkCallback. Calls [AiRouter.onNetwork] when it flips. */
object NetState {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private var started = false

    private fun hasInternet(cm: ConnectivityManager, n: Network?): Boolean {
        val caps = (if (n != null) cm.getNetworkCapabilities(n) else cm.getNetworkCapabilities(cm.activeNetwork)) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    @Synchronized
    fun start(context: Context) {
        if (started) return
        val app = context.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            _online.value = hasInternet(cm, null)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    update(app, networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                }

                override fun onLost(network: Network) {
                    update(app, false)
                }
            })
            started = true
        } catch (t: Throwable) {
            started = false
        }
    }

    /**
     * Reads the real "Mobile data" switch without any permission: Settings.Global "mobile_data<subId>" for the default data SIM,
     * then plain "mobile_data". Returns null when the ROM doesn't expose it.
     */
    fun isMobileDataEnabled(context: Context): Boolean? {
        val cr = context.applicationContext.contentResolver
        val keys = ArrayList<String>()
        try {
            val sub = android.telephony.SubscriptionManager.getDefaultDataSubscriptionId()
            if (sub != android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID) keys.add("mobile_data$sub")
        } catch (t: Throwable) { }
        keys.add("mobile_data")
        for (k in keys) {
            try {
                val v = android.provider.Settings.Global.getInt(cr, k)
                return v == 1
            } catch (t: Throwable) { }
        }
        return null
    }

    /** True when the active network is Wi-Fi AND Android has validated that it really reaches the internet. */
    fun wifiHasInternet(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** True when Wi-Fi already reaches the internet (NET_CAPABILITY_VALIDATED), so mobile data needn't be touched. */
    fun hasValidatedInternet(context: Context): Boolean = wifiHasInternet(context)

    /** True when a cellular network that can carry internet currently exists (so false once mobile data is really off). */
    fun cellularActive(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    /** One fast TCP connect to the Gemini endpoint. Never throws. */
    private fun probeGemini(timeoutMs: Int = 1500): Boolean = try {
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress("generativelanguage.googleapis.com", 443), timeoutMs)
            true
        }
    } catch (t: Throwable) {
        false
    }

    /**
     * Waits until the phone REALLY has internet. NET_CAPABILITY_INTERNET fires too early on cellular data, so this needs either
     * NET_CAPABILITY_VALIDATED on the active network, or a successful 1.5 s TCP connect to generativelanguage.googleapis.com:443
     * (probed every 750 ms). Returns false when [timeoutMs] passes first.
     */
    suspend fun waitForInternetReady(context: Context, timeoutMs: Long = 15_000L): Boolean {
        val app = context.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return withTimeoutOrNull(timeoutMs) {
            var ready = false
            while (!ready) {
                ready = try { hasInternet(cm, null) } catch (t: Throwable) { false }
                if (!ready) ready = withContext(Dispatchers.IO) { probeGemini(1500) }
                if (!ready) delay(750L)
            }
            true
        } ?: false
    }

    private fun update(app: Context, now: Boolean) {
        val was = _online.value
        _online.value = now
        if (was != now) AiRouter.onNetwork(app, now)
    }
}
