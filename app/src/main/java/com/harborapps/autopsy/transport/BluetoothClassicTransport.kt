package com.harborapps.autopsy.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.harborapps.autopsy.core.QueuedTransport
import com.harborapps.autopsy.core.Transport
import java.io.IOException
import java.util.UUID

/**
 * Bluetooth Classic serial (SPP). Covers the huge majority of cheap ELM327 dongles,
 * OBDLink LX/MX/MX+, vLinker MC/FS (BT), Veepeak Mini, BAFX, Konnwei KW902…
 */
@SuppressLint("MissingPermission")
class BluetoothClassicTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
) : QueuedTransport() {

    companion object { val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") }

    override val kind = Transport.Kind.BLUETOOTH_CLASSIC
    override val label: String = (device.name ?: device.address) + " (Bluetooth)"
    private var socket: BluetoothSocket? = null
    private var reader: Thread? = null
    override val isOpen get() = socket?.isConnected == true

    override fun open() {
        resetQueue()
        runCatching { adapter.cancelDiscovery() } // discovery kills RFCOMM throughput
        val attempts = listOf<() -> BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            // Many clones have a broken SDP record; channel 1 directly works.
            { device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(device, 1) as BluetoothSocket },
        )
        var last: Exception? = null
        for (make in attempts) {
            val s = try { make() } catch (e: Exception) { last = e; continue }
            try {
                s.connect()
                socket = s
                startReader(s)
                return
            } catch (e: IOException) {
                last = e
                runCatching { s.close() }
                Thread.sleep(300)
            }
        }
        throw IOException("Could not open Bluetooth link to ${device.name}: ${last?.message}", last)
    }

    private fun startReader(s: BluetoothSocket) {
        reader = Thread({
            val buf = ByteArray(512)
            try {
                val input = s.inputStream
                while (!Thread.currentThread().isInterrupted) {
                    val n = input.read(buf)
                    if (n < 0) throw IOException("stream closed")
                    if (n > 0) deliver(buf.copyOf(n))
                }
            } catch (e: Exception) {
                if (socket != null) fail(e)
            }
        }, "bt-reader").apply { isDaemon = true; start() }
    }

    override fun write(data: ByteArray) {
        val s = socket ?: throw IOException("Not connected")
        s.outputStream.write(data)
        s.outputStream.flush()
    }

    override fun close() {
        val s = socket; socket = null
        reader?.interrupt()
        runCatching { s?.close() }
    }
}
