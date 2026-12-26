package com.harborapps.autopsy.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.harborapps.autopsy.core.QueuedTransport
import com.harborapps.autopsy.core.Transport
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy dongles (OBDLink CX, vLinker MC+/BM+/FS BLE, Vgate iCar Pro BLE,
 * Veepeak OBDCheck BLE, Konnwei BLE, "IOS-Vlink" clones, Carista). They all fake a
 * serial port with one notify characteristic (adapter → phone) and one write characteristic.
 */
@SuppressLint("MissingPermission")
class BleTransport(private val context: Context, private val device: BluetoothDevice) : QueuedTransport() {

    companion object {
        private fun u16(x: String) = UUID.fromString("0000$x-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = u16("2902")

        /** service → (notify, write). Order matters: most specific first. */
        val KNOWN: List<Triple<UUID, UUID, UUID>> = listOf(
            Triple(UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"), UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"), UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")),
            Triple(u16("18f0"), u16("2af0"), u16("2af1")),
            Triple(u16("fff0"), u16("fff1"), u16("fff2")),
            Triple(u16("ffe0"), u16("ffe1"), u16("ffe1")),
            Triple(UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"), UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"), UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")),
        )
        val KNOWN_SERVICES: List<UUID> = KNOWN.map { it.first }
        private val IGNORE = setOf(u16("1800"), u16("1801"), u16("180a"), u16("180f"))
    }

    override val kind = Transport.Kind.BLE
    override val label: String = (device.name ?: device.address) + " (BLE)"

    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var mtu = 23
    @Volatile private var connected = false
    override val isOpen get() = connected

    private var connectLatch = CountDownLatch(1)
    private var servicesLatch = CountDownLatch(1)
    private var stepLatch = CountDownLatch(1)
    private val writeSlot = Semaphore(1)

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true; connectLatch.countDown()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val was = connected
                connected = false; connectLatch.countDown(); servicesLatch.countDown()
                if (was) fail(IOException("BLE disconnected (status $status)"))
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { servicesLatch.countDown() }
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) { if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu; stepLatch.countDown() }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { stepLatch.countDown() }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { writeSlot.release() }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == rxChar?.uuid) deliver(value.copyOf())
        }
        @Deprecated("pre-Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && c.uuid == rxChar?.uuid) c.value?.let { deliver(it.copyOf()) }
        }
    }

    override fun open() {
        resetQueue()
        connectLatch = CountDownLatch(1); servicesLatch = CountDownLatch(1)
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("connectGatt failed")
        gatt = g
        if (!connectLatch.await(12, TimeUnit.SECONDS) || !connected) { close(); throw IOException("BLE connect timed out") }
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        stepLatch = CountDownLatch(1)
        if (g.requestMtu(247)) stepLatch.await(3, TimeUnit.SECONDS)
        if (!g.discoverServices() || !servicesLatch.await(10, TimeUnit.SECONDS)) { close(); throw IOException("BLE service discovery failed") }
        pickCharacteristics(g) ?: run { close(); throw IOException("No serial-style characteristics found on ${device.name}") }
        val rx = rxChar!!
        g.setCharacteristicNotification(rx, true)
        rx.getDescriptor(CCCD)?.let { d ->
            val v = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            stepLatch = CountDownLatch(1)
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v)
            else @Suppress("DEPRECATION") run { d.value = v; g.writeDescriptor(d) }
            stepLatch.await(3, TimeUnit.SECONDS)
        }
    }

    private fun pickCharacteristics(g: BluetoothGatt): Unit? {
        for ((svc, n, w) in KNOWN) {
            val s = g.getService(svc) ?: continue
            val rc = s.getCharacteristic(n) ?: continue
            val wc = s.getCharacteristic(w) ?: continue
            rxChar = rc; txChar = wc; return Unit
        }
        // Unknown dongle: any custom service that has something to listen to and something to write to.
        for (s in g.services) {
            if (s.uuid in IGNORE) continue
            val rc = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 }
            val wc = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 }
            if (rc != null && wc != null) { rxChar = rc; txChar = wc; return Unit }
        }
        return null
    }

    override fun write(data: ByteArray) {
        val g = gatt ?: throw IOException("Not connected")
        val c = txChar ?: throw IOException("Not connected")
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val chunk = maxOf(20, mtu - 3)
        var off = 0; var refused = 0
        while (off < data.size) {
            if (!connected || refused > 100) throw IOException("Bluetooth adapter stopped accepting data")
            val part = data.copyOfRange(off, minOf(data.size, off + chunk))
            if (!writeSlot.tryAcquire(2, TimeUnit.SECONDS)) writeSlot.drainPermits() // lost callback – carry on
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, part, type) == BluetoothGatt.GATT_SUCCESS
                     else @Suppress("DEPRECATION") run { c.writeType = type; c.value = part; g.writeCharacteristic(c) }
            if (!ok) { writeSlot.release(); refused++; Thread.sleep(30); continue } // stack busy: retry this chunk
            off += part.size
        }
        if (!writeSlot.tryAcquire(2, TimeUnit.SECONDS)) {} ; writeSlot.release()
    }

    override fun close() {
        connected = false
        val g = gatt; gatt = null
        runCatching { g?.disconnect() }
        runCatching { g?.close() }
    }
}
