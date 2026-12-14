package com.harborapps.autopsy.core

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A byte pipe to an ELM327-compatible adapter. Implementations exist for
 * Bluetooth Classic (SPP), Bluetooth Low Energy, Wi-Fi (TCP) and a simulator.
 * All calls are blocking and must run off the main thread.
 */
interface Transport {
    enum class Kind { BLUETOOTH_CLASSIC, BLE, WIFI, USB, SIMULATOR }

    val kind: Kind
    val label: String
    val isOpen: Boolean

    @Throws(IOException::class)
    fun open()

    @Throws(IOException::class)
    fun write(data: ByteArray)

    /** Returns the next chunk of bytes, or null if nothing arrived within [timeoutMs]. */
    @Throws(IOException::class)
    fun read(timeoutMs: Long): ByteArray?

    fun close()
}

/** Base class for transports whose bytes arrive on a background reader (socket thread, BLE callback). */
abstract class QueuedTransport : Transport {
    private val inbox = LinkedBlockingQueue<ByteArray>()
    @Volatile private var failure: Throwable? = null

    protected fun deliver(bytes: ByteArray) {
        if (bytes.isNotEmpty()) inbox.offer(bytes)
    }

    protected fun fail(t: Throwable) {
        failure = t
        inbox.offer(ByteArray(0)) // wake any reader
    }

    override fun read(timeoutMs: Long): ByteArray? {
        failure?.let { throw IOException("Adapter link lost: ${it.message}", it) }
        val b = if (timeoutMs <= 0) inbox.poll() else inbox.poll(timeoutMs, TimeUnit.MILLISECONDS)
        failure?.let { throw IOException("Adapter link lost: ${it.message}", it) }
        return b
    }

    protected fun resetQueue() {
        inbox.clear()
        failure = null
    }
}
