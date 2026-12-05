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
 * Sends the locked server's name to its home address when [HomeServerRoute] says we're home.
 */
class HomeServerDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        HomeServerRoute.addressFor(hostname)?.let { listOf(it) } ?: delegate.lookup(hostname)
}

/** Decides whether the server is reachable on its home address. See [HomeServerDns]. */
object HomeServerRoute {
    /** How long to wait for the home address before deciding we're away. */
    private const val CHECK_TIMEOUT_MS = 700

    /** How long a home/away decision is trusted before checking again. */
    private const val REMEMBER_NANOS = 15_000_000_000L

    private var checkedAtNanos = 0L
    private var hasChecked = false
    private var homeAddress: InetAddress? = null

    fun addressFor(hostname: String): InetAddress? {
        val address = BuildConfig.HOME_SERVER_ADDRESS.trim()
        if (address.isEmpty()) return null
        val server = runCatching { URI(BuildConfig.LOCKED_SERVER_URL.trim()) }.getOrNull()
            ?: return null
        if (!hostname.equals(server.host, ignoreCase = true)) return null
        val port = server.port.takeIf { it > 0 } ?: 443
        synchronized(this) {
            if (!hasChecked || System.nanoTime() - checkedAtNanos > REMEMBER_NANOS) {
                homeAddress = if (answersAsServer(address, port, server.host)) {
                    InetAddress.getByName(address)
                } else {
                    null
                }
                checkedAtNanos = System.nanoTime()
                hasChecked = true
            }
            return homeAddress
        }
    }

    /** Forgets the last decision, so the next connection checks again (e.g. after a network change). */
    fun forget() {
        synchronized(this) { hasChecked = false }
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

    /** True if [address] answers on [port] with a valid certificate for [serverName]. */
    private fun answersAsServer(address: String, port: Int, serverName: String): Boolean = runCatching {
        Socket().use { raw ->
            raw.connect(InetSocketAddress(address, port), CHECK_TIMEOUT_MS)
            raw.soTimeout = CHECK_TIMEOUT_MS
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(raw, serverName, port, false) as SSLSocket).use { tls ->
                tls.sslParameters = tls.sslParameters.apply {
                    serverNames = listOf(SNIHostName(serverName))
                }
                tls.startHandshake()
                // Android's standard check that the certificate is for serverName.
                HttpsURLConnection.getDefaultHostnameVerifier().verify(serverName, tls.session)
            }
        }
    }.getOrDefault(false)
}
