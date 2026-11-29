package com.yokatta.remote.hid

import android.content.Context

class DevicePrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var lastDeviceAddress: String?
        get() = prefs.getString(KEY_LAST_DEVICE_ADDRESS, null)
        set(value) = prefs.edit().putString(KEY_LAST_DEVICE_ADDRESS, value).apply()

    var lastDeviceName: String?
        get() = prefs.getString(KEY_LAST_DEVICE_NAME, null)
        set(value) = prefs.edit().putString(KEY_LAST_DEVICE_NAME, value).apply()

    var sensitivityLevel: Int
        get() = prefs.getInt(KEY_SENSITIVITY_LEVEL, 1) // 0:低, 1:中, 2:高
        set(value) = prefs.edit().putInt(KEY_SENSITIVITY_LEVEL, value).apply()

    var okModeSpace: Boolean
        get() = prefs.getBoolean(KEY_OK_MODE_SPACE, false) // false: Enter, true: Space
        set(value) = prefs.edit().putBoolean(KEY_OK_MODE_SPACE, value).apply()

    fun saveLastDevice(address: String, name: String?) {
        prefs.edit()
            .putString(KEY_LAST_DEVICE_ADDRESS, address)
            .putString(KEY_LAST_DEVICE_NAME, name ?: address)
            .apply()
    }

    fun clearLastDevice() {
        prefs.edit()
            .remove(KEY_LAST_DEVICE_ADDRESS)
            .remove(KEY_LAST_DEVICE_NAME)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "yokatta_remote_prefs"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_device_address"
        private const val KEY_LAST_DEVICE_NAME = "last_device_name"
        private const val KEY_SENSITIVITY_LEVEL = "sensitivity_level"
        private const val KEY_OK_MODE_SPACE = "ok_mode_space"
    }
}
