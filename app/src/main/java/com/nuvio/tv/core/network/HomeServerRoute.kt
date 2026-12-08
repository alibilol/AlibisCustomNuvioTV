package com.nuvio.tv.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.nuvio.tv.BuildConfig
import okhttp3.Dns
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.HttpsURLConnection

/**
 * Home shortcut for builds locked to one server (NUVIO_HOME_SERVER_ADDRESS).
 *
 * Inside the home network, reaching the server through its public address means going out to the
 * router and straight back in ("hairpin"), which some home routers handle very slowly. When the
 * server answers on its home address, connections to it go there directly instead. The server's
 * certificate is still checked against its public name, so a different device at that address on
 * another network is never trusted.
 *
 * Sends names that lead to the house to the home address when the server answers there.
 *
 * Two kinds of names qualify: the locked server's own name, and any other name that points to the
 * same public address as the server (e.g. AIOStreams on its own DuckDNS name), because those would
 * hairpin through the router too. Every other name is looked up normally. Before using the home
 * address, [HomeServerRoute] checks the certificate there is valid for the exact name asked for.
 */
class HomeServerDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val serverHost = HomeServerRoute.serverHost() ?: return delegate.lookup(hostname)
        if (hostname.equals(serverHost, ignoreCase = true)) {
            return HomeServerRoute.homeAddressFor(hostname)?.let { listOf(it) } ?: delegate.lookup(hostname)
        }
        val publicAddresses = delegate.lookup(hostname)
        val serverPublic = runCatching { delegate.lookup(serverHost) }.getOrDefault(emptyList())
        if (publicAddresses.none { it in serverPublic }) return publicAddresses
        return HomeServerRoute.homeAddressFor(hostname)?.let { listOf(it) } ?: publicAddresses
    }
}

/** Decides, per name, whether it answers on the home address. See [HomeServerDns]. */
object HomeServerRoute {
    /** How long to wait for the home address before deciding we're away. */
    private const val CHECK_TIMEOUT_MS = 700

    /** How long a home/away decision is trusted before checking again. */
    private const val REMEMBER_NANOS = 15_000_000_000L

    private class Decision(val checkedAtNanos: Long, val homeAddress: InetAddress?)

    private val decisions = mutableMapOf<String, Decision>()

    /** The locked server's name, or null when this build has no home address. */
    fun serverHost(): String? {
        if (BuildConfig.HOME_SERVER_ADDRESS.isBlank()) return null
        return runCatching { URI(BuildConfig.LOCKED_SERVER_URL.trim()).host }.getOrNull()
    }

    /** The home address if [hostname] answers there with a valid certificate, else null. */
    fun homeAddressFor(hostname: String): InetAddress? {
        val address = BuildConfig.HOME_SERVER_ADDRESS.trim()
        if (address.isEmpty()) return null
        val key = hostname.lowercase()
        synchronized(this) {
            val known = decisions[key]
            if (known != null && System.nanoTime() - known.checkedAtNanos <= REMEMBER_NANOS) {
                return known.homeAddress
            }
        }
        // Checked outside the lock, so one slow check doesn't hold up other names.
        val home = if (answersAs(address, 443, hostname)) InetAddress.getByName(address) else null
        synchronized(this) { decisions[key] = Decision(System.nanoTime(), home) }
        return home
    }

    /** Forgets every decision, so the next connections check again (e.g. after a network change). */
    fun forget() {
        synchronized(this) { decisions.clear() }
    }

    private var watchingNetwork = false

    /** Checks again whenever the TV switches network (Wi-Fi, Ethernet, VPN). */
    fun watchNetworkChanges(context: Context) {
        if (BuildConfig.HOME_SERVER_ADDRESS.isBlank()) return
        synchronized(this) {
            if (watchingNetwork) return
            watchingNetwork = true
        }
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = forget()
                override fun onLost(network: Network) = forget()
            })
        }
    }

    /** True if [address] answers on [port] with a valid certificate for [name]. */
    private fun answersAs(address: String, port: Int, name: String): Boolean = runCatching {
        Socket().use { raw ->
            raw.connect(InetSocketAddress(address, port), CHECK_TIMEOUT_MS)
            raw.soTimeout = CHECK_TIMEOUT_MS
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(raw, name, port, false) as SSLSocket).use { tls ->
                tls.sslParameters = tls.sslParameters.apply {
                    serverNames = listOf(SNIHostName(name))
                }
                tls.startHandshake()
                // Android's standard check that the certificate is for name.
                HttpsURLConnection.getDefaultHostnameVerifier().verify(name, tls.session)
            }
        }
    }.getOrDefault(false)
}
