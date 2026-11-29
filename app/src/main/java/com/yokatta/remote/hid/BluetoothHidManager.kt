package com.yokatta.remote.hid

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
import android.util.Log
import java.util.concurrent.Executors

sealed class HidConnectionState {
    object Uninitialized : HidConnectionState()
    object Standby : HidConnectionState()
    data class AutoReconnecting(
        val deviceName: String,
        val attempt: Int,
        val maxRetries: Int
    ) : HidConnectionState()
    data class Connecting(val deviceName: String) : HidConnectionState()
    data class Connected(val device: BluetoothDevice, val deviceName: String) : HidConnectionState()
}

class BluetoothHidManager(private val context: Context) {

    companion object {
        private const val TAG = "BluetoothHidManager"
        const val MAX_AUTO_RECONNECT_RETRIES = 2
        const val RETRY_DELAY_MS = 2000L
    }

    interface Listener {
        fun onConnectionStateChanged(state: HidConnectionState)
        fun onServiceReady()
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    val prefs = DevicePrefs(context)

    private var hidDevice: BluetoothHidDevice? = null
    private var connectedDevice: BluetoothDevice? = null
    private var isAppRegistered = false
    private var isProxyReady = false

    // v1.6.0 自動重連狀態控管
    private var isAutoReconnecting = false
    private var currentRetryCount = 0
    private var userManuallyDisconnected = false
    private var pendingRetryRunnable: Runnable? = null
    private var currentState: HidConnectionState = HidConnectionState.Uninitialized

    private val listeners = mutableSetOf<Listener>()

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onConnectionStateChanged(currentState)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun getCurrentState(): HidConnectionState = currentState

    fun isConnected(): Boolean = connectedDevice != null && currentState is HidConnectionState.Connected

    fun isServiceReady(): Boolean = isProxyReady && isAppRegistered

    fun getConnectedDevice(): BluetoothDevice? = connectedDevice

    @SuppressLint("MissingPermission")
    fun getBondedDevices(): List<BluetoothDevice> {
        return try {
            bluetoothAdapter?.bondedDevices?.toList()?.sortedBy {
                if (it.name?.contains("S10", ignoreCase = true) == true) 0 else 1
            } ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get bonded devices", e)
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun initialize() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            updateState(HidConnectionState.Standby)
            return
        }
        if (isProxyReady && isAppRegistered) {
            notifyServiceReady()
            return
        }
        adapter.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
    }

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        @SuppressLint("MissingPermission")
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = proxy as BluetoothHidDevice
                isProxyReady = true
                registerHidApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                cancelAutoReconnect()
                hidDevice = null
                connectedDevice = null
                isProxyReady = false
                isAppRegistered = false
                updateState(HidConnectionState.Standby)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerHidApp() {
        val hid = hidDevice ?: return
        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "YokattaRemote",
            "Bluetooth HID Remote for Yokatta",
            "YokattaRemote",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidDescriptor.DESCRIPTOR
        )
        try {
            hid.registerApp(sdpSettings, null, null, executor, hidCallback)
        } catch (e: Exception) {
            Log.e(TAG, "registerApp failed", e)
            updateState(HidConnectionState.Standby)
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            Log.d(TAG, "onAppStatusChanged: registered=$registered, plugged=${pluggedDevice?.name}")
            isAppRegistered = registered
            mainHandler.post {
                if (registered) {
                    if (pluggedDevice != null &&
                        hidDevice?.getConnectionState(pluggedDevice) == BluetoothProfile.STATE_CONNECTED
                    ) {
                        connectedDevice = pluggedDevice
                        val name = safeDeviceName(pluggedDevice)
                        prefs.saveLastDevice(pluggedDevice.address, name)
                        cancelAutoReconnect()
                        updateState(HidConnectionState.Connected(pluggedDevice, name))
                    } else {
                        updateState(HidConnectionState.Standby)
                    }
                    notifyServiceReady()
                    // 藍牙 HID 服務就緒時，若未連線則嘗試自動重連
                    triggerAutoReconnectIfNeeded()
                } else {
                    connectedDevice = null
                    updateState(HidConnectionState.Standby)
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            val deviceName = safeDeviceName(device)
            Log.d(TAG, "onConnectionStateChanged: $deviceName -> state=$state")
            mainHandler.post {
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        connectedDevice = device
                        userManuallyDisconnected = false
                        // 連線成功，自動記憶藍牙 MAC 位址與名稱
                        prefs.saveLastDevice(device.address, deviceName)
                        cancelAutoReconnect()
                        updateState(HidConnectionState.Connected(device, deviceName))
                    }
                    BluetoothProfile.STATE_CONNECTING -> {
                        if (!isAutoReconnecting) {
                            updateState(HidConnectionState.Connecting(deviceName))
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        if (connectedDevice?.address == device.address) {
                            connectedDevice = null
                        }
                        if (isAutoReconnecting) {
                            // 自動重連過程中連線失敗，排程延遲重試
                            scheduleNextReconnectRetry(device)
                        } else {
                            updateState(HidConnectionState.Standby)
                        }
                    }
                }
            }
        }
    }

    /**
     * v1.6.0 自動重連入口：
     * 於 MainActivity.onStart() 或 HID 服務就緒 (onServiceReady) 時呼叫。
     */
    @SuppressLint("MissingPermission")
    fun triggerAutoReconnectIfNeeded() {
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        if (!isProxyReady || !isAppRegistered) return
        if (connectedDevice != null) return
        if (isAutoReconnecting) return
        if (userManuallyDisconnected) return

        val savedAddress = prefs.lastDeviceAddress ?: return
        val targetDevice = try {
            adapter.bondedDevices?.firstOrNull { it.address.equals(savedAddress, ignoreCase = true) }
                ?: adapter.getRemoteDevice(savedAddress)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid saved MAC address: $savedAddress", e)
            return
        }

        // 若系統其實已經連線，直接同步狀態
        if (hidDevice?.getConnectionState(targetDevice) == BluetoothProfile.STATE_CONNECTED) {
            connectedDevice = targetDevice
            val name = safeDeviceName(targetDevice)
            prefs.saveLastDevice(targetDevice.address, name)
            updateState(HidConnectionState.Connected(targetDevice, name))
            return
        }

        startAutoReconnect(targetDevice)
    }

    @SuppressLint("MissingPermission")
    private fun startAutoReconnect(device: BluetoothDevice) {
        cancelAutoReconnect()
        isAutoReconnecting = true
        currentRetryCount = 0
        executeReconnectAttempt(device)
    }

    @SuppressLint("MissingPermission")
    private fun executeReconnectAttempt(device: BluetoothDevice) {
        if (!isAutoReconnecting || connectedDevice != null) return
        val hid = hidDevice
        if (hid == null || !isAppRegistered) {
            cancelAutoReconnect()
            updateState(HidConnectionState.Standby)
            return
        }

        val name = prefs.lastDeviceName ?: safeDeviceName(device)
        updateState(
            HidConnectionState.AutoReconnecting(
                deviceName = name,
                attempt = currentRetryCount,
                maxRetries = MAX_AUTO_RECONNECT_RETRIES
            )
        )

        val initiated = try {
            hid.connect(device)
        } catch (e: Exception) {
            Log.e(TAG, "Auto-reconnect connect() exception", e)
            false
        }

        if (!initiated) {
            scheduleNextReconnectRetry(device)
        }
    }

    private fun scheduleNextReconnectRetry(device: BluetoothDevice) {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        if (currentRetryCount < MAX_AUTO_RECONNECT_RETRIES) {
            currentRetryCount++
            val name = prefs.lastDeviceName ?: safeDeviceName(device)
            updateState(
                HidConnectionState.AutoReconnecting(
                    deviceName = name,
                    attempt = currentRetryCount,
                    maxRetries = MAX_AUTO_RECONNECT_RETRIES
                )
            )
            val runnable = Runnable {
                executeReconnectAttempt(device)
            }
            pendingRetryRunnable = runnable
            mainHandler.postDelayed(runnable, RETRY_DELAY_MS)
        } else {
            Log.d(TAG, "Auto-reconnect exhausted after $MAX_AUTO_RECONNECT_RETRIES retries")
            cancelAutoReconnect()
            updateState(HidConnectionState.Standby)
        }
    }

    fun cancelAutoReconnect() {
        isAutoReconnecting = false
        currentRetryCount = 0
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
    }

    /**
     * 手動連線至指定裝置（覆寫手動斷線旗標並取消舊重試）
     */
    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice): Boolean {
        val hid = hidDevice ?: return false
        if (!isAppRegistered) return false
        cancelAutoReconnect()
        userManuallyDisconnected = false
        val name = safeDeviceName(device)
        updateState(HidConnectionState.Connecting(name))
        return try {
            val result = hid.connect(device)
            if (!result) {
                updateState(HidConnectionState.Standby)
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Manual connect failed", e)
            updateState(HidConnectionState.Standby)
            false
        }
    }

    /**
     * 手動中斷連線（標記手動斷線，避免自動重連立即搶連）
     */
    @SuppressLint("MissingPermission")
    fun disconnect() {
        cancelAutoReconnect()
        userManuallyDisconnected = true
        val hid = hidDevice
        val device = connectedDevice
        if (hid != null && device != null) {
            try {
                hid.disconnect(device)
            } catch (e: Exception) {
                Log.e(TAG, "Disconnect failed", e)
            }
        }
        connectedDevice = null
        updateState(HidConnectionState.Standby)
    }

    // ==================== HID Report 發送方法 ====================

    @SuppressLint("MissingPermission")
    fun sendKeyboardKey(keyCode: Byte, modifier: Byte = HidKeyCodes.MOD_NONE) {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        val downReport = byteArrayOf(modifier, 0x00, keyCode, 0x00, 0x00, 0x00, 0x00, 0x00)
        val upReport = ByteArray(8)
        try {
            hid.sendReport(device, HidDescriptor.REPORT_ID_KEYBOARD, downReport)
            mainHandler.postDelayed({
                try {
                    hid.sendReport(device, HidDescriptor.REPORT_ID_KEYBOARD, upReport)
                } catch (_: Exception) {}
            }, 35L)
        } catch (e: Exception) {
            Log.e(TAG, "sendKeyboardKey failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun sendConsumerKey(usageId: Int) {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        val low = (usageId and 0xFF).toByte()
        val high = ((usageId shr 8) and 0xFF).toByte()
        val downReport = byteArrayOf(low, high)
        val upReport = byteArrayOf(0x00, 0x00)
        try {
            hid.sendReport(device, HidDescriptor.REPORT_ID_CONSUMER, downReport)
            mainHandler.postDelayed({
                try {
                    hid.sendReport(device, HidDescriptor.REPORT_ID_CONSUMER, upReport)
                } catch (_: Exception) {}
            }, 35L)
        } catch (e: Exception) {
            Log.e(TAG, "sendConsumerKey failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun sendMouseMove(dx: Int, dy: Int, buttons: Byte = HidKeyCodes.MOUSE_BTN_NONE, wheel: Int = 0) {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        val clampedDx = dx.coerceIn(-127, 127).toByte()
        val clampedDy = dy.coerceIn(-127, 127).toByte()
        val clampedWheel = wheel.coerceIn(-127, 127).toByte()
        val report = byteArrayOf(buttons, clampedDx, clampedDy, clampedWheel)
        try {
            hid.sendReport(device, HidDescriptor.REPORT_ID_MOUSE, report)
        } catch (e: Exception) {
            Log.e(TAG, "sendMouseMove failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun sendMouseClick(button: Byte = HidKeyCodes.MOUSE_BTN_LEFT) {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        val downReport = byteArrayOf(button, 0x00, 0x00, 0x00)
        val upReport = byteArrayOf(0x00, 0x00, 0x00, 0x00)
        try {
            hid.sendReport(device, HidDescriptor.REPORT_ID_MOUSE, downReport)
            mainHandler.postDelayed({
                try {
                    hid.sendReport(device, HidDescriptor.REPORT_ID_MOUSE, upReport)
                } catch (_: Exception) {}
            }, 40L)
        } catch (e: Exception) {
            Log.e(TAG, "sendMouseClick failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun cleanup() {
        cancelAutoReconnect()
        try {
            hidDevice?.unregisterApp()
            hidDevice?.let {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
            }
        } catch (_: Exception) {}
        hidDevice = null
        connectedDevice = null
        isProxyReady = false
        isAppRegistered = false
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String {
        return try {
            device.name ?: device.address
        } catch (_: Exception) {
            device.address
        }
    }

    private fun updateState(newState: HidConnectionState) {
        currentState = newState
        listeners.toList().forEach { it.onConnectionStateChanged(newState) }
    }

    private fun notifyServiceReady() {
        listeners.toList().forEach { it.onServiceReady() }
    }
}
