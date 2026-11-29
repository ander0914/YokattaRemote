package com.yokatta.remote

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.yokatta.remote.hid.BluetoothHidManager
import com.yokatta.remote.hid.HidConnectionState
import com.yokatta.remote.hid.HidForegroundService
import com.yokatta.remote.hid.HidKeyCodes
import kotlin.math.abs

class MainActivity : AppCompatActivity(), BluetoothHidManager.Listener {

    private var hidService: HidForegroundService? = null
    private var isServiceBound = false
    private val hidManager: BluetoothHidManager?
        get() = hidService?.hidManager

    // UI Elements
    private lateinit var viewStatusDot: View
    private lateinit var tvStatusText: TextView
    private lateinit var btnDeviceAction: Button

    // Tabs & Containers
    private lateinit var btnTabTouchpad: Button
    private lateinit var btnTabDpad: Button
    private lateinit var layoutTouchpadContainer: LinearLayout
    private lateinit var layoutDpadContainer: LinearLayout

    // Touchpad elements
    private lateinit var viewTouchpadSurface: View
    private lateinit var btnSensLow: Button
    private lateinit var btnSensMed: Button
    private lateinit var btnSensHigh: Button

    // OK Mode Capsule
    private lateinit var btnOkModeCapsule: Button

    // Touchpad tracking state
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downTouchX = 0f
    private var downTouchY = 0f
    private var downTimeMs = 0L
    private var isDragging = false
    private var sensitivityMultiplier = 1.8f
    private var okModeSpace = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val btGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            results[Manifest.permission.BLUETOOTH_CONNECT] == true
        } else {
            true
        }
        if (btGranted) {
            startAndBindHidService()
        } else {
            Toast.makeText(this, "請允許藍牙權限以連線好咖機", Toast.LENGTH_LONG).show()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as HidForegroundService.LocalBinder
            hidService = binder.getService()
            isServiceBound = true
            hidManager?.let { mgr ->
                mgr.addListener(this@MainActivity)
                loadUserSettings(mgr)
                // 服務綁定後若已就緒且未連線，主動觸發自動重連
                if (mgr.isServiceReady()) {
                    mgr.triggerAutoReconnectIfNeeded()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isServiceBound = false
            hidService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        setupWindowInsets()
        initViews()
        setupControls()
        checkPermissionsAndStartService()
    }

    override fun onStart() {
        super.onStart()
        // 開啟 App（或從背景切回前景）時，若目前未連線且有記憶裝置，觸發自動重連
        if (hasBluetoothPermission()) {
            if (!isServiceBound) {
                startAndBindHidService()
            } else {
                hidManager?.triggerAutoReconnectIfNeeded()
            }
        }
    }

    override fun onDestroy() {
        if (isServiceBound) {
            hidManager?.removeListener(this)
            unbindService(serviceConnection)
            isServiceBound = false
        }
        super.onDestroy()
    }

    private fun setupWindowInsets() {
        val root = findViewById<View>(R.id.rootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                systemBars.left + dpToPx(12),
                systemBars.top + dpToPx(8),
                systemBars.right + dpToPx(12),
                systemBars.bottom + dpToPx(10)
            )
            insets
        }
    }

    private fun initViews() {
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvStatusText = findViewById(R.id.tvStatusText)
        btnDeviceAction = findViewById(R.id.btnDeviceAction)

        btnTabTouchpad = findViewById(R.id.btnTabTouchpad)
        btnTabDpad = findViewById(R.id.btnTabDpad)
        layoutTouchpadContainer = findViewById(R.id.layoutTouchpadContainer)
        layoutDpadContainer = findViewById(R.id.layoutDpadContainer)

        viewTouchpadSurface = findViewById(R.id.viewTouchpadSurface)
        btnSensLow = findViewById(R.id.btnSensLow)
        btnSensMed = findViewById(R.id.btnSensMed)
        btnSensHigh = findViewById(R.id.btnSensHigh)

        btnOkModeCapsule = findViewById(R.id.btnOkModeCapsule)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        // 右上角手動切換／中斷連線按鈕
        btnDeviceAction.setOnClickListener {
            haptic()
            showDeviceControlDialog()
        }

        // 頂部：電源/休眠、喚醒螢幕、語音
        findViewById<Button>(R.id.btnPower).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_POWER)
        }
        findViewById<Button>(R.id.btnWake).setOnClickListener {
            haptic()
            // 發送無害喚醒訊號（Shift/移動 1px 或 Menu）喚醒 Android 14 螢幕
            hidManager?.sendMouseMove(1, 0)
            hidManager?.sendMouseMove(-1, 0)
        }
        findViewById<Button>(R.id.btnVoice).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_VOICE_COMMAND)
        }

        // 亮度 +/-
        findViewById<Button>(R.id.btnBrightDown).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_BRIGHTNESS_DOWN)
        }
        findViewById<Button>(R.id.btnBrightUp).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_BRIGHTNESS_UP)
        }

        // 音量 - / 靜音 / 音量 +
        findViewById<Button>(R.id.btnVolDown).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_VOLUME_DOWN)
        }
        findViewById<Button>(R.id.btnMute).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_MUTE)
        }
        findViewById<Button>(R.id.btnVolUp).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_VOLUME_UP)
        }

        // 分頁切換：滑鼠觸控板 / 方向鍵盤
        btnTabTouchpad.setOnClickListener {
            haptic()
            selectCenterTab(showTouchpad = true)
        }
        btnTabDpad.setOnClickListener {
            haptic()
            selectCenterTab(showTouchpad = false)
        }

        // 觸控板手勢：單指移動、輕點左鍵
        viewTouchpadSurface.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    downTouchX = event.x
                    downTouchY = event.y
                    downTimeMs = System.currentTimeMillis()
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val rawDx = event.x - lastTouchX
                    val rawDy = event.y - lastTouchY
                    lastTouchX = event.x
                    lastTouchY = event.y

                    if (abs(event.x - downTouchX) > 12f || abs(event.y - downTouchY) > 12f) {
                        isDragging = true
                    }

                    val dx = (rawDx * sensitivityMultiplier).toInt()
                    val dy = (rawDy * sensitivityMultiplier).toInt()
                    if (dx != 0 || dy != 0) {
                        hidManager?.sendMouseMove(dx, dy)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val duration = System.currentTimeMillis() - downTimeMs
                    if (!isDragging && duration < 240L) {
                        haptic()
                        hidManager?.sendMouseClick(HidKeyCodes.MOUSE_BTN_LEFT)
                    }
                    true
                }
                else -> false
            }
        }

        // 獨立左鍵
        findViewById<Button>(R.id.btnMouseLeftClick).setOnClickListener {
            haptic()
            hidManager?.sendMouseClick(HidKeyCodes.MOUSE_BTN_LEFT)
        }

        // 三段靈敏度
        btnSensLow.setOnClickListener { haptic(); setSensitivity(0) }
        btnSensMed.setOnClickListener { haptic(); setSensitivity(1) }
        btnSensHigh.setOnClickListener { haptic(); setSensitivity(2) }

        // 方向鍵盤
        findViewById<Button>(R.id.btnDpadUp).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_UP)
        }
        findViewById<Button>(R.id.btnDpadDown).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_DOWN)
        }
        findViewById<Button>(R.id.btnDpadLeft).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_LEFT)
        }
        findViewById<Button>(R.id.btnDpadRight).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_RIGHT)
        }
        findViewById<Button>(R.id.btnDpadOk).setOnClickListener {
            haptic()
            val key = if (okModeSpace) HidKeyCodes.KEY_SPACE else HidKeyCodes.KEY_ENTER
            hidManager?.sendKeyboardKey(key)
        }

        // OK 模式切換膠囊
        btnOkModeCapsule.setOnClickListener {
            haptic()
            okModeSpace = !okModeSpace
            hidManager?.prefs?.okModeSpace = okModeSpace
            updateOkModeCapsuleUi()
        }

        // 系統導覽：返回 / 首頁 / 最近
        findViewById<Button>(R.id.btnBack).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_AC_BACK)
        }
        findViewById<Button>(R.id.btnHome).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_AC_HOME)
        }
        findViewById<Button>(R.id.btnRecents).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_TAB, HidKeyCodes.MOD_LEFT_ALT)
        }

        // 媒體控制：上一首 / 播放暫停 / 下一首
        findViewById<Button>(R.id.btnPrev).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_SCAN_PREV)
        }
        findViewById<Button>(R.id.btnPlayPause).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_PLAY_PAUSE)
        }
        findViewById<Button>(R.id.btnNext).setOnClickListener {
            haptic()
            hidManager?.sendConsumerKey(HidKeyCodes.CONSUMER_SCAN_NEXT)
        }

        // 影片快轉：倒退 10 秒 / 快進 10 秒
        findViewById<Button>(R.id.btnRewind10).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_J)
        }
        findViewById<Button>(R.id.btnForward10).setOnClickListener {
            haptic()
            hidManager?.sendKeyboardKey(HidKeyCodes.KEY_L)
        }

        // 預設顯示滑鼠觸控板
        selectCenterTab(showTouchpad = true)
        setSensitivity(1, save = false)
        updateOkModeCapsuleUi()
    }

    private fun loadUserSettings(mgr: BluetoothHidManager) {
        setSensitivity(mgr.prefs.sensitivityLevel, save = false)
        okModeSpace = mgr.prefs.okModeSpace
        updateOkModeCapsuleUi()
    }

    private fun selectCenterTab(showTouchpad: Boolean) {
        layoutTouchpadContainer.visibility = if (showTouchpad) View.VISIBLE else View.GONE
        layoutDpadContainer.visibility = if (showTouchpad) View.GONE else View.VISIBLE

        btnTabTouchpad.setBackgroundResource(
            if (showTouchpad) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive
        )
        btnTabDpad.setBackgroundResource(
            if (!showTouchpad) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive
        )
    }

    private fun setSensitivity(level: Int, save: Boolean = true) {
        sensitivityMultiplier = when (level) {
            0 -> 1.0f
            2 -> 2.8f
            else -> 1.8f
        }
        if (save) {
            hidManager?.prefs?.sensitivityLevel = level
        }
        btnSensLow.setBackgroundResource(if (level == 0) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
        btnSensMed.setBackgroundResource(if (level == 1) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
        btnSensHigh.setBackgroundResource(if (level == 2) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
    }

    private fun updateOkModeCapsuleUi() {
        btnOkModeCapsule.text = if (okModeSpace) "OK：空白鍵 (YT)" else "OK：Enter (通用)"
    }

    // ==================== 藍牙連線狀態更新（含 v1.6.0 自動重連狀態列） ====================

    override fun onConnectionStateChanged(state: HidConnectionState) {
        runOnUiThread {
            when (state) {
                is HidConnectionState.Connected -> {
                    viewStatusDot.setBackgroundResource(R.drawable.dot_green)
                    tvStatusText.text = "已連線：${state.deviceName}"
                    btnDeviceAction.text = "中斷 / 切換"
                }
                is HidConnectionState.AutoReconnecting -> {
                    viewStatusDot.setBackgroundResource(R.drawable.dot_amber)
                    val retrySuffix = if (state.attempt > 0) " (${state.attempt}/${state.maxRetries})" else ""
                    tvStatusText.text = "自動重連中...$retrySuffix"
                    btnDeviceAction.text = "切換裝置"
                }
                is HidConnectionState.Connecting -> {
                    viewStatusDot.setBackgroundResource(R.drawable.dot_amber)
                    tvStatusText.text = "連線中：${state.deviceName}..."
                    btnDeviceAction.text = "切換裝置"
                }
                is HidConnectionState.Standby -> {
                    viewStatusDot.setBackgroundResource(R.drawable.dot_amber)
                    val savedName = hidManager?.prefs?.lastDeviceName
                    tvStatusText.text = if (savedName != null) "待命中（上次：$savedName）" else "待命中（未連線）"
                    btnDeviceAction.text = "連線裝置"
                }
                is HidConnectionState.Uninitialized -> {
                    viewStatusDot.setBackgroundResource(R.drawable.dot_red)
                    tvStatusText.text = "藍牙 HID 初始化中..."
                    btnDeviceAction.text = "連線裝置"
                }
            }
        }
    }

    override fun onServiceReady() {
        // 當藍牙 HID 服務就緒時，若未連線則嘗試自動重連
        hidManager?.triggerAutoReconnectIfNeeded()
    }

    @SuppressLint("MissingPermission")
    private fun showDeviceControlDialog() {
        val mgr = hidManager
        if (mgr == null) {
            Toast.makeText(this, "藍牙服務尚未就緒", Toast.LENGTH_SHORT).show()
            return
        }

        val bondedDevices: List<BluetoothDevice> = mgr.getBondedDevices()
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (mgr.isConnected()) {
            val currentName = mgr.getConnectedDevice()?.name ?: "目前裝置"
            items.add("⏹ 中斷目前連線（$currentName）")
            actions.add { mgr.disconnect() }
        }

        bondedDevices.forEach { device ->
            val name = device.name ?: device.address
            val isSaved = device.address.equals(mgr.prefs.lastDeviceAddress, ignoreCase = true)
            val label = if (isSaved) "★ $name（已記憶自動重連）" else "📱 $name"
            items.add(label)
            actions.add { mgr.connect(device) }
        }

        if (items.isEmpty()) {
            Toast.makeText(this, "找不到已配對的藍牙裝置，請先至系統藍牙配對 S10", Toast.LENGTH_LONG).show()
            return
        }

        AlertDialog.Builder(this, R.style.ThemeOverlay_Yokatta_Dialog)
            .setTitle("選擇好咖機 / 連線管理")
            .setItems(items.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 權限與服務啟動 ====================

    private fun checkPermissionsAndStartService() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startAndBindHidService()
        }
    }

    private fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun startAndBindHidService() {
        val intent = Intent(this, HidForegroundService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun haptic() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {}
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}
