package com.safestep.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.util.UUID

/**
 * Talks to the SafeStep glasses (ESP32 running SafeStep_BLE.ino).
 *
 * Sends:  CMD:<code>:<seq>:<ttl_ms>\n   over the Nordic UART RX characteristic
 * Reads:  HB:<ms>, ACK:<code>:<seq>, BOOT:OK, HELLO:SafeStep on TX (notifications)
 */
@SuppressLint("MissingPermission")
class SafeStepBle(private val context: Context) {

    interface Listener {
        fun onStatus(text: String)
        fun onGlassesReady()
        fun onGlassesLost(reason: String)
    }

    var listener: Listener? = null

    companion object {
        private const val TAG = "SafeStepBle"
        private const val HEARTBEAT_TIMEOUT_MS = 2500L
        private const val SCAN_TIMEOUT_MS = 20000L

        val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null

    private var scanning = false
    private var ready = false
    private var stale = false
    private var watchRunning = false
    private var wantReconnect = false
    private var reconnectAttempts = 0
    private var seq = 0
    private var lastContact = 0L

    /**
     * Which buzz rhythms the glasses firmware knows.
     *
     * Firmware 2 sends "CAP:2" and can play a separate pattern for a wall, a
     * car, stairs and so on. Older firmware only knows the single danger
     * pattern, so the app falls back to that rather than going silent.
     */
    @Volatile private var caps = 0

    fun isReady(): Boolean = ready

    fun hasPatternSet(): Boolean = caps >= 2

    // ---------------------------------------------------------
    //  Scanning
    // ---------------------------------------------------------
    @SuppressLint("MissingPermission")
    fun startScan() {
        val a = adapter
        if (a == null) {
            post("This phone does not support Bluetooth.")
            return
        }
        if (!a.isEnabled) {
            post("Bluetooth is off. Please turn Bluetooth on, then tap Connect glasses.")
            return
        }
        if (scanning) return

        val scanner = a.bluetoothLeScanner
        if (scanner == null) {
            post("Bluetooth is not ready yet. Wait a second and tap Connect glasses again.")
            return
        }

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanning = true
        post("Searching for your glasses...")
        scanner.startScan(listOf(filter), settings, scanCallback)

        main.postDelayed({
            if (scanning) {
                stopScan()
                if (!ready) {
                    post(
                        "No glasses found. Check that the glasses are switched on " +
                            "(motors buzz briefly at power-up) and close to the phone, then try again."
                    )
                }
            }
        }, SCAN_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (ready || gatt != null) return
            stopScan()
            post("Glasses found. Connecting...")
            connect(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            post("Bluetooth search failed (code $errorCode). Turn Bluetooth off and on, then try again.")
        }
    }

    // ---------------------------------------------------------
    //  Connecting
    // ---------------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun connect(device: BluetoothDevice) {
        wantReconnect = true
        runCatching {
            gatt?.close()
        }
        gatt = null
        ready = false
        caps = 0
        rxChar = null
        txChar = null
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                reconnectAttempts = 0
                post("Glasses connected. Setting up...")
                runCatching { g.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasReady = ready
                ready = false
                stale = false
                rxChar = null
                txChar = null
                runCatching { g.close() }
                if (gatt === g) gatt = null
                if (wasReady) {
                    post("Glasses disconnected.")
                    listener?.onGlassesLost("Glasses disconnected")
                }
                if (wantReconnect) scheduleReconnect()
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(SERVICE_UUID)
            if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                post("Connected, but this device is not a SafeStep controller.")
                runCatching { g.disconnect() }
                return
            }
            val rx = service.getCharacteristic(RX_UUID)
            val tx = service.getCharacteristic(TX_UUID)
            if (rx == null || tx == null) {
                post("Glasses firmware is incomplete. Re-flash SafeStep_BLE.ino.")
                runCatching { g.disconnect() }
                return
            }
            rxChar = rx
            txChar = tx

            g.setCharacteristicNotification(tx, true)
            val cccd = tx.getDescriptor(CCCD_UUID)
            if (cccd == null) {
                markReady()
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            markReady()
        }

        // Android 13+
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncoming(value)
        }

        // Android 12 and older
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = characteristic.value ?: return
            handleIncoming(value)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "write failed: $status")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleReconnect() {
        if (reconnectAttempts >= 5) {
            post("Could not reconnect. Tap Connect glasses to try again.")
            return
        }
        reconnectAttempts++
        main.postDelayed({
            if (!ready && wantReconnect) {
                post("Reconnecting to the glasses...")
                startScan()
            }
        }, 4000L)
    }

    private fun markReady() {
        if (ready) return
        ready = true
        stale = false
        lastContact = SystemClock.elapsedRealtime()
        startWatch()
        post("Glasses ready.")
        listener?.onGlassesReady()
    }

    private fun handleIncoming(value: ByteArray) {
        val text = String(value, Charsets.US_ASCII).trim()
        if (text.isEmpty()) return
        // Monotonic clock: a clock change or an NTP sync must not look like a
        // lost glasses link.
        lastContact = SystemClock.elapsedRealtime()
        if (stale) {
            stale = false
            post("Glasses responding again.")
        }
        if (text.startsWith("CAP:")) {
            caps = text.removePrefix("CAP:").trim().toIntOrNull() ?: 0
        }
        if (text.startsWith("FAULT:")) {
            post("Glasses reported a fault: ${text.removePrefix("FAULT:")}")
        }
    }

    // ---------------------------------------------------------
    //  Heartbeat watchdog
    // ---------------------------------------------------------
    private fun startWatch() {
        if (watchRunning) return
        watchRunning = true
        main.postDelayed(watch, 1000L)
    }

    private val watch = object : Runnable {
        override fun run() {
            if (!watchRunning) return
            if (ready) {
                val age = SystemClock.elapsedRealtime() - lastContact
                if (age > HEARTBEAT_TIMEOUT_MS && !stale) {
                    stale = true
                    post("Glasses stopped responding.")
                    // Forget the silent link, or nothing can ever reconnect:
                    // the service only searches again while this link is not
                    // "ready", and a scan is refused while a GATT client is
                    // still held. Closing it here gives the next search a
                    // chance instead of leaving the app talking to a dead
                    // connection for the rest of the walk.
                    ready = false
                    caps = 0
                    rxChar = null
                    txChar = null
                    val dead = gatt
                    gatt = null
                    runCatching {
                        dead?.disconnect()
                        dead?.close()
                    }
                    listener?.onGlassesLost("Glasses stopped responding")
                }
            }
            main.postDelayed(this, 1000L)
        }
    }

    // ---------------------------------------------------------
    //  Sending commands
    // ---------------------------------------------------------
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun send(code: String, ttlMs: Int): Boolean {
        val g = gatt
        val c = rxChar
        if (!ready || g == null || c == null) {
            post("Glasses are not connected.")
            return false
        }

        seq = (seq + 1) and 0xFFFF
        val payload = "CMD:$code:$seq:$ttlMs\n".toByteArray(Charsets.US_ASCII)

        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // From Android 13 the three-argument write returns a
            // BluetoothStatusCodes value, not a BluetoothGatt GATT_SUCCESS.
            g.writeCharacteristic(c, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = payload
            g.writeCharacteristic(c)
        }

        if (!ok) post("Could not reach the glasses. Reconnect and try again.")
        return ok
    }

    // ---------------------------------------------------------
    //  Shutdown
    // ---------------------------------------------------------
    @SuppressLint("MissingPermission")
    fun disconnect() {
        wantReconnect = false
        ready = false
        stale = false
        stopScan()
        val g = gatt
        runCatching {
            g?.disconnect()
            g?.close()
        }
        gatt = null
        rxChar = null
        txChar = null
        post("Glasses disconnected.")
    }

    fun shutdown() {
        wantReconnect = false
        watchRunning = false
        main.removeCallbacksAndMessages(null)
        disconnect()
    }

    private fun post(text: String) {
        main.post { listener?.onStatus(text) }
    }
}
