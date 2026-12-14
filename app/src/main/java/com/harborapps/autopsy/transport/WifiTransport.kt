package com.harborapps.autopsy.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.harborapps.autopsy.core.QueuedTransport
import com.harborapps.autopsy.core.Transport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Wi-Fi dongles are a TCP server on their own access point (usually 192.168.0.10:35000).
 * That AP has no internet, so Android would happily route our socket over mobile data –
 * we bind the socket to the Wi-Fi network explicitly.
 */
class WifiTransport(
    private val context: Context,
    val host: String,
    val port: Int,
) : QueuedTransport() {

    companion object {
        /** Addresses used by Vgate iCar Wi-Fi, Konnwei, Veepeak Wi-Fi, vLinker FS Wi-Fi, generic clones, OBDLink MX Wi-Fi. */
        val COMMON = listOf(
            "192.168.0.10" to 35000, "192.168.0.123" to 35000, "192.168.1.10" to 35000, "192.168.0.10" to 23,
            "192.168.4.1" to 35000, "192.168.1.5" to 35000, "192.168.0.74" to 23, "10.10.100.254" to 8899,
        )
    }

    override val kind = Transport.Kind.WIFI
    override val label = "$host:$port (Wi-Fi)"
    private var socket: Socket? = null
    override val isOpen get() = socket?.isConnected == true && socket?.isClosed == false

    private fun wifiNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n -> cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    override fun open() = open(3000)

    fun open(connectTimeoutMs: Int) {
        resetQueue()
        val net = wifiNetwork() ?: throw IOException("Phone is not connected to the adapter's Wi-Fi network")
        val s = net.socketFactory.createSocket()
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        } catch (e: IOException) {
            runCatching { s.close() }; throw e
        }
        socket = s
        Thread({
            val buf = ByteArray(1024)
            try {
                val input = s.getInputStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) throw IOException("closed by adapter")
                    if (n > 0) deliver(buf.copyOf(n))
                }
            } catch (e: Exception) { if (socket != null) fail(e) }
        }, "wifi-reader").apply { isDaemon = true; start() }
    }

    override fun write(data: ByteArray) {
        val s = socket ?: throw IOException("Not connected")
        s.getOutputStream().write(data); s.getOutputStream().flush()
    }

    override fun close() {
        val s = socket; socket = null
        runCatching { s?.close() }
    }
}
