package com.yokatta.remote.hid

object HidKeyCodes {
    // Keyboard Modifiers
    const val MOD_NONE: Byte = 0x00
    const val MOD_LEFT_ALT: Byte = 0x04
    const val MOD_LEFT_GUI: Byte = 0x08

    // Keyboard Usage IDs (Usage Page 0x07)
    const val KEY_ENTER: Byte = 0x28
    const val KEY_ESCAPE: Byte = 0x29
    const val KEY_SPACE: Byte = 0x2C
    const val KEY_TAB: Byte = 0x2B
    const val KEY_RIGHT: Byte = 0x4F
    const val KEY_LEFT: Byte = 0x50
    const val KEY_DOWN: Byte = 0x51
    const val KEY_UP: Byte = 0x52
    const val KEY_J: Byte = 0x0D  // YouTube 倒退 10 秒
    const val KEY_K: Byte = 0x0E  // YouTube 播放/暫停
    const val KEY_L: Byte = 0x0F  // YouTube 快進 10 秒

    // Consumer Control Usage IDs (Usage Page 0x0C, 16-bit)
    const val CONSUMER_POWER = 0x0030
    const val CONSUMER_SLEEP = 0x0032
    const val CONSUMER_MENU = 0x0040
    const val CONSUMER_BRIGHTNESS_UP = 0x006F
    const val CONSUMER_BRIGHTNESS_DOWN = 0x0070
    const val CONSUMER_PLAY_PAUSE = 0x00CD
    const val CONSUMER_SCAN_NEXT = 0x00B5
    const val CONSUMER_SCAN_PREV = 0x00B6
    const val CONSUMER_VOICE_COMMAND = 0x00CF
    const val CONSUMER_MUTE = 0x00E2
    const val CONSUMER_VOLUME_UP = 0x00E9
    const val CONSUMER_VOLUME_DOWN = 0x00EA
    const val CONSUMER_AC_SEARCH = 0x0221
    const val CONSUMER_AC_HOME = 0x0223
    const val CONSUMER_AC_BACK = 0x0224

    // Mouse Buttons
    const val MOUSE_BTN_NONE: Byte = 0x00
    const val MOUSE_BTN_LEFT: Byte = 0x01
    const val MOUSE_BTN_RIGHT: Byte = 0x02
}
