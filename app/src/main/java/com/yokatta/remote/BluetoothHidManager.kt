package com.yokatta.remote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

@SuppressLint("MissingPermission")
class BluetoothHidManager(
    private val context: Context
) {
    companion object {
        private const val PREFS_NAME = "yokatta_remote_prefs"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_device_address"
        private const val KEY_LAST_DEVICE_NAME = "last_device_name"
        const val MAX_AUTO_RECONNECT_RETRIES = 2
        const val AUTO_RECONNECT_DELAY_MS = 2000L
    }

    interface Listener {
        fun onServiceReady(registered: Boolean)
        fun onConnectionStateChanged(device: BluetoothDevice?, state: Int)
        fun onAutoReconnectStateChanged(
            reconnecting: Boolean,
            attempt: Int,
            maxRetries: Int,
            deviceName: String?
        )
        fun onError(message: String)
    }

    var listener: Listener? = null

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter

    private var hidDevice: BluetoothHidDevice? = null
    private var connectedHost: BluetoothDevice? = null
    var isAppRegistered: Boolean = false
        private set
    var currentState: Int = BluetoothProfile.STATE_DISCONNECTED
        private set

    // v1.6.0 自動重連狀態控管
    var isAutoReconnecting: Boolean = false
        private set
    var autoReconnectAttempt: Int = 0
        private set
    private var autoReconnectTarget: BluetoothDevice? = null
    private var userManuallyDisconnected: Boolean = false
    private var retryRunnable: Runnable? = null

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = proxy as BluetoothHidDevice
                registerApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                cancelAutoReconnect(notify = false)
                hidDevice = null
                connectedHost = null
                isAppRegistered = false
                currentState = BluetoothProfile.STATE_DISCONNECTED
                mainHandler.post { listener?.onServiceReady(false) }
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isAppRegistered = registered
            mainHandler.post {
                if (registered && pluggedDevice != null &&
                    hidDevice?.getConnectionState(pluggedDevice) == BluetoothProfile.STATE_CONNECTED
                ) {
                    currentState = BluetoothProfile.STATE_CONNECTED
                    connectedHost = pluggedDevice
                    saveLastDevice(pluggedDevice)
                    cancelAutoReconnect(notify = false)
                    listener?.onServiceReady(true)
                    listener?.onConnectionStateChanged(pluggedDevice, BluetoothProfile.STATE_CONNECTED)
                } else {
                    listener?.onServiceReady(registered)
                    if (registered) {
                        tryAutoReconnect()
                    }
                }
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            currentState = state
            connectedHost = if (state == BluetoothProfile.STATE_CONNECTED) device else null
            mainHandler.post {
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        device?.let { saveLastDevice(it) }
                        userManuallyDisconnected = false
                        cancelAutoReconnect(notify = false)
                        listener?.onConnectionStateChanged(device, state)
                    }
                    BluetoothProfile.STATE_CONNECTING -> {
                        if (!isAutoReconnecting) {
                            listener?.onConnectionStateChanged(device, state)
                        }
                    }
                    else -> {
                        if (isAutoReconnecting) {
                            val target = autoReconnectTarget ?: device
                            if (target != null) {
                                scheduleNextAutoReconnectRetry(target)
                            } else {
                                cancelAutoReconnect(notify = true)
                                listener?.onConnectionStateChanged(device, state)
                            }
                        } else {
                            listener?.onConnectionStateChanged(device, state)
                        }
                    }
                }
            }
        }
    }

    fun start() {
        if (hidDevice != null && isAppRegistered) {
            mainHandler.post {
                listener?.onServiceReady(true)
                tryAutoReconnect()
            }
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            mainHandler.post { listener?.onError("請先開啟手機藍牙功能") }
            return
        }
        adapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
    }

    fun stop() {
        cancelAutoReconnect(notify = false)
        try {
            if (isAppRegistered) {
                hidDevice?.unregisterApp()
            }
            hidDevice?.let {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
            }
        } catch (_: Exception) {
        } finally {
            hidDevice = null
            connectedHost = null
            isAppRegistered = false
            currentState = BluetoothProfile.STATE_DISCONNECTED
        }
    }

    private fun registerApp() {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "Yokatta 好咖機遙控器",
            "Bluetooth HID Remote Control",
            "YokattaRemote",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidDescriptor.DESCRIPTOR
        )
        hidDevice?.registerApp(sdp, null, null, executor, hidCallback)
    }

    // === v1.6.0 記憶裝置與自動重連 ===

    fun getSavedDeviceAddress(): String? = prefs.getString(KEY_LAST_DEVICE_ADDRESS, null)

    fun getSavedDeviceName(): String? = prefs.getString(KEY_LAST_DEVICE_NAME, null)

    private fun saveLastDevice(device: BluetoothDevice) {
        prefs.edit()
            .putString(KEY_LAST_DEVICE_ADDRESS, device.address)
            .putString(KEY_LAST_DEVICE_NAME, device.name ?: device.address)
            .apply()
    }

    fun tryAutoReconnect(force: Boolean = false) {
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        if (!isAppRegistered || hidDevice == null) return
        if (isConnected()) return
        if (isAutoReconnecting) return
        if (userManuallyDisconnected && !force) return

        val savedAddress = getSavedDeviceAddress() ?: return
        val targetDevice = try {
            getBondedDevices().firstOrNull { it.address.equals(savedAddress, ignoreCase = true) }
                ?: adapter.getRemoteDevice(savedAddress)
        } catch (_: Exception) {
            return
        }

        // 若底層其實已連線，直接同步狀態
        if (hidDevice?.getConnectionState(targetDevice) == BluetoothProfile.STATE_CONNECTED) {
            connectedHost = targetDevice
            currentState = BluetoothProfile.STATE_CONNECTED
            saveLastDevice(targetDevice)
            listener?.onConnectionStateChanged(targetDevice, BluetoothProfile.STATE_CONNECTED)
            return
        }

        cancelAutoReconnect(notify = false)
        isAutoReconnecting = true
        autoReconnectAttempt = 0
        autoReconnectTarget = targetDevice
        executeAutoReconnectAttempt(targetDevice)
    }

    private fun executeAutoReconnectAttempt(target: BluetoothDevice) {
        if (!isAutoReconnecting || isConnected()) return
        val hid = hidDevice
        if (hid == null || !isAppRegistered) {
            cancelAutoReconnect(notify = true)
            return
        }

        val targetName = target.name ?: getSavedDeviceName() ?: target.address
        listener?.onAutoReconnectStateChanged(
            reconnecting = true,
            attempt = autoReconnectAttempt,
            maxRetries = MAX_AUTO_RECONNECT_RETRIES,
            deviceName = targetName
        )

        val initiated = try {
            hid.connect(target)
        } catch (_: Exception) {
            false
        }

        if (!initiated) {
            scheduleNextAutoReconnectRetry(target)
        }
    }

    private fun scheduleNextAutoReconnectRetry(target: BluetoothDevice) {
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        if (autoReconnectAttempt < MAX_AUTO_RECONNECT_RETRIES) {
            autoReconnectAttempt++
            val targetName = target.name ?: getSavedDeviceName() ?: target.address
            listener?.onAutoReconnectStateChanged(
                reconnecting = true,
                attempt = autoReconnectAttempt,
                maxRetries = MAX_AUTO_RECONNECT_RETRIES,
                deviceName = targetName
            )
            val runnable = Runnable {
                executeAutoReconnectAttempt(target)
            }
            retryRunnable = runnable
            mainHandler.postDelayed(runnable, AUTO_RECONNECT_DELAY_MS)
        } else {
            cancelAutoReconnect(notify = true)
            listener?.onConnectionStateChanged(null, BluetoothProfile.STATE_DISCONNECTED)
        }
    }

    fun cancelAutoReconnect(notify: Boolean = false) {
        val wasReconnecting = isAutoReconnecting
        isAutoReconnecting = false
        autoReconnectAttempt = 0
        autoReconnectTarget = null
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
        if (notify && wasReconnecting) {
            listener?.onAutoReconnectStateChanged(
                reconnecting = false,
                attempt = 0,
                maxRetries = MAX_AUTO_RECONNECT_RETRIES,
                deviceName = null
            )
        }
    }

    fun getBondedDevices(): List<BluetoothDevice> {
        return bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
    }

    fun connect(device: BluetoothDevice) {
        val hid = hidDevice
        if (hid == null || !isAppRegistered) {
            mainHandler.post { listener?.onError("藍牙 HID 服務尚未就緒，請稍候再試") }
            return
        }
        cancelAutoReconnect(notify = false)
        userManuallyDisconnected = false
        hid.connect(device)
    }

    fun disconnect() {
        cancelAutoReconnect(notify = false)
        userManuallyDisconnected = true
        val host = connectedHost ?: return
        hidDevice?.disconnect(host)
    }

    fun isConnected(): Boolean = connectedHost != null

    fun getConnectedDevice(): BluetoothDevice? = connectedHost

    fun getConnectedDeviceName(): String? = connectedHost?.name ?: connectedHost?.address

    // === Keyboard Reports ===
    fun sendKeyboardDown(keyCode: Byte, modifier: Byte = HidDescriptor.MOD_NONE): Boolean {
        val host = connectedHost ?: return false
        val report = byteArrayOf(modifier, 0x00, keyCode, 0x00, 0x00, 0x00, 0x00, 0x00)
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_KEYBOARD, report) == true
    }

    fun sendKeyboardUp(): Boolean {
        val host = connectedHost ?: return false
        val report = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_KEYBOARD, report) == true
    }

    fun tapKeyboardKey(keyCode: Byte, modifier: Byte = HidDescriptor.MOD_NONE): Boolean {
        if (!sendKeyboardDown(keyCode, modifier)) return false
        mainHandler.postDelayed({ sendKeyboardUp() }, 80)
        return true
    }

    // === Consumer Control Reports ===
    fun sendConsumerDown(usageId: Int): Boolean {
        val host = connectedHost ?: return false
        val low = (usageId and 0xFF).toByte()
        val high = ((usageId shr 8) and 0xFF).toByte()
        val report = byteArrayOf(low, high)
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_CONSUMER, report) == true
    }

    fun sendConsumerUp(): Boolean {
        val host = connectedHost ?: return false
        val report = byteArrayOf(0x00, 0x00)
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_CONSUMER, report) == true
    }

    fun tapConsumerKey(usageId: Int): Boolean {
        if (!sendConsumerDown(usageId)) return false
        mainHandler.postDelayed({ sendConsumerUp() }, 80)
        return true
    }

    // === Mouse Reports (游標移動 + 左鍵點擊 + 拖曳) ===
    fun sendMouseMove(dx: Int, dy: Int, leftButtonHeld: Boolean = false): Boolean {
        val host = connectedHost ?: return false
        val clampedX = dx.coerceIn(-127, 127).toByte()
        val clampedY = dy.coerceIn(-127, 127).toByte()
        val buttons: Byte = if (leftButtonHeld) 0x01 else 0x00
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_MOUSE, byteArrayOf(buttons, clampedX, clampedY)) == true
    }

    fun sendMouseLeftDown(): Boolean {
        val host = connectedHost ?: return false
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_MOUSE, byteArrayOf(0x01, 0x00, 0x00)) == true
    }

    fun sendMouseLeftUp(): Boolean {
        val host = connectedHost ?: return false
        return hidDevice?.sendReport(host, HidDescriptor.REPORT_ID_MOUSE, byteArrayOf(0x00, 0x00, 0x00)) == true
    }

    fun tapMouseLeftClick(): Boolean {
        if (!sendMouseLeftDown()) return false
        mainHandler.postDelayed({ sendMouseLeftUp() }, 70)
        return true
    }
}
