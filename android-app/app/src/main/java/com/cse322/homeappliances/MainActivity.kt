package com.cse322.homeappliances

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.cse322.homeappliances.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), BluetoothSppClient.Listener {

    companion object {
        private const val PREFS_NAME = "home_appliances_prefs"
        private const val KEY_DOOR_LOG = "door_log_v1"
        private const val KEY_TEMP_LIMIT = "temp_limit_c"
        private const val MAX_DOOR_LOG = 100
        private const val MAX_TERMINAL_CHARS = 12000
        private const val ACK_TIMEOUT_MS = 2500L
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var btClient: BluetoothSppClient
    private val doorLogAdapter = DoorLogAdapter()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Live UI & Protocol State
    private var lampOn: Boolean = false
    private var plugOn: Boolean = false
    private var lampPending: Boolean? = null
    private var plugPending: Boolean? = null
    private var doorState: DoorState = DoorState.UNKNOWN
    private var currentTempC: Double? = null
    private var currentTempText: String? = null
    private var lastTempTimestampMs: Long = 0L
    private var activeLimitC: Int = 30
    private var boardAlarmOn: Boolean = false
    private var wasShowingAlarm: Boolean = false
    private var isUpdatingSwitches: Boolean = false

    private val doorLog = mutableListOf<DoorLogEntry>()
    private val terminalBuffer = SpannableStringBuilder()
    private var alarmPulseAnimator: ObjectAnimator? = null

    private val lampAckTimeoutRunnable = Runnable {
        if (lampPending != null) {
            lampPending = null
            renderDashboard()
            Toast.makeText(this, "No ACK from board for LAMP command", Toast.LENGTH_SHORT).show()
        }
    }

    private val plugAckTimeoutRunnable = Runnable {
        if (plugPending != null) {
            plugPending = null
            renderDashboard()
            Toast.makeText(this, "No ACK from board for PLUG command", Toast.LENGTH_SHORT).show()
        }
    }

    private val ageTickerRunnable = object : Runnable {
        override fun run() {
            updateTemperatureAgeText()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            showPairedDevicesDialog()
        } else {
            Toast.makeText(
                this,
                "Bluetooth permission is required to connect to HC-05",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (getBluetoothAdapter()?.isEnabled == true) {
            showPairedDevicesDialog()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        btClient = BluetoothSppClient(this)

        loadPersistedState()
        setupRecyclerView()
        setupClickListeners()
        renderDashboard()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.post(ageTickerRunnable)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(ageTickerRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        alarmPulseAnimator?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        btClient.shutdown()
    }

    // =========================================================================
    // UI Setup
    // =========================================================================

    private fun setupRecyclerView() {
        binding.rvDoorLog.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = doorLogAdapter
            addItemDecoration(
                DividerItemDecoration(this@MainActivity, DividerItemDecoration.VERTICAL)
            )
        }
    }

    private fun setupClickListeners() {
        binding.btnConnect.setOnClickListener {
            if (btClient.isConnected) {
                AlertDialog.Builder(this)
                    .setTitle("Disconnect Bluetooth?")
                    .setMessage("Close connection to HC-05?")
                    .setPositiveButton("Disconnect") { _, _ -> btClient.disconnect() }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else {
                ensureBluetoothPermissionsAndConnect()
            }
        }

        // Tabs
        binding.btnTabDashboard.setOnClickListener { switchTab(showDashboard = true) }
        binding.btnTabTerminal.setOnClickListener { switchTab(showDashboard = false) }

        // Lamp Switch (R1)
        binding.switchLamp.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            val cmd = ProtocolCodec.cmdLamp(isChecked)
            if (!sendCommandOrWarn(cmd)) {
                renderDashboard()
                return@setOnCheckedChangeListener
            }
            lampPending = isChecked
            renderDashboard()
            mainHandler.removeCallbacks(lampAckTimeoutRunnable)
            mainHandler.postDelayed(lampAckTimeoutRunnable, ACK_TIMEOUT_MS)
        }

        // Plug Switch (R2)
        binding.switchPlug.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            val cmd = ProtocolCodec.cmdPlug(isChecked)
            if (!sendCommandOrWarn(cmd)) {
                renderDashboard()
                return@setOnCheckedChangeListener
            }
            plugPending = isChecked
            renderDashboard()
            mainHandler.removeCallbacks(plugAckTimeoutRunnable)
            mainHandler.postDelayed(plugAckTimeoutRunnable, ACK_TIMEOUT_MS)
        }

        // Temperature Limit Stepper & Set (R5)
        binding.btnLimitMinus.setOnClickListener {
            val cur = binding.etLimitValue.text.toString().toIntOrNull() ?: activeLimitC
            binding.etLimitValue.setText((cur - 1).toString())
        }
        binding.btnLimitPlus.setOnClickListener {
            val cur = binding.etLimitValue.text.toString().toIntOrNull() ?: activeLimitC
            binding.etLimitValue.setText((cur + 1).toString())
        }
        binding.btnSetLimit.setOnClickListener {
            val entered = binding.etLimitValue.text.toString().trim().toIntOrNull()
            if (entered == null || entered < -99 || entered > 999) {
                Toast.makeText(
                    this,
                    "Enter a valid whole number (-99 to 999 °C)",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            activeLimitC = entered
            saveLimitToPrefs(entered)
            renderDashboard()
            if (btClient.isConnected) {
                btClient.sendLine(ProtocolCodec.cmdLimit(entered))
            } else {
                Toast.makeText(
                    this,
                    "Limit saved ($entered °C); connect HC-05 to sync with board",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // Door Log & Status Refresh (R6)
        binding.btnRefreshStatus.setOnClickListener {
            sendCommandOrWarn(ProtocolCodec.cmdStatus())
        }
        binding.btnClearLog.setOnClickListener {
            doorLog.clear()
            saveDoorLogToPrefs()
            renderDoorLog()
        }

        // Terminal Controls
        binding.btnQuickLampOn.setOnClickListener { sendCommandOrWarn("LAMP:1") }
        binding.btnQuickLampOff.setOnClickListener { sendCommandOrWarn("LAMP:0") }
        binding.btnQuickPlugOn.setOnClickListener { sendCommandOrWarn("PLUG:1") }
        binding.btnQuickPlugOff.setOnClickListener { sendCommandOrWarn("PLUG:0") }
        binding.btnQuickLimit30.setOnClickListener { sendCommandOrWarn("LIMIT:30") }
        binding.btnQuickStatus.setOnClickListener { sendCommandOrWarn("STATUS?") }
        binding.btnClearTerminal.setOnClickListener {
            terminalBuffer.clear()
            binding.tvTerminalLog.text = ""
        }

        binding.btnTerminalSend.setOnClickListener { sendManualTerminalLine() }
        binding.etTerminalInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendManualTerminalLine()
                true
            } else {
                false
            }
        }
    }

    private fun sendManualTerminalLine() {
        val raw = binding.etTerminalInput.text.toString().trim()
        if (raw.isEmpty()) return
        if (sendCommandOrWarn(raw)) {
            binding.etTerminalInput.setText("")
        }
    }

    private fun sendCommandOrWarn(cmd: String): Boolean {
        if (!btClient.isConnected) {
            Toast.makeText(this, "Not connected — tap Connect HC-05 first", Toast.LENGTH_SHORT)
                .show()
            return false
        }
        return btClient.sendLine(cmd)
    }

    private fun switchTab(showDashboard: Boolean) {
        binding.scrollDashboard.visibility = if (showDashboard) View.VISIBLE else View.GONE
        binding.layoutTerminal.visibility = if (showDashboard) View.GONE else View.VISIBLE

        val darkColor = ContextCompat.getColor(this, R.color.text_primary)
        val lightColor = ContextCompat.getColor(this, R.color.neutral_pill_bg)
        val white = ContextCompat.getColor(this, android.R.color.white)
        val muted = ContextCompat.getColor(this, R.color.text_secondary)

        if (showDashboard) {
            binding.btnTabDashboard.backgroundTintList = ColorStateList.valueOf(darkColor)
            binding.btnTabDashboard.setTextColor(white)
            binding.btnTabTerminal.backgroundTintList = ColorStateList.valueOf(lightColor)
            binding.btnTabTerminal.setTextColor(muted)
        } else {
            binding.btnTabTerminal.backgroundTintList = ColorStateList.valueOf(darkColor)
            binding.btnTabTerminal.setTextColor(white)
            binding.btnTabDashboard.backgroundTintList = ColorStateList.valueOf(lightColor)
            binding.btnTabDashboard.setTextColor(muted)
        }
    }

    // =========================================================================
    // Bluetooth Permission & HC-05 Device Picker
    // =========================================================================

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    private fun ensureBluetoothPermissionsAndConnect() {
        val adapter = getBluetoothAdapter()
        if (adapter == null) {
            Toast.makeText(this, "Bluetooth is not available on this device", Toast.LENGTH_LONG)
                .show()
            return
        }

        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }

        if (!adapter.isEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }

        showPairedDevicesDialog()
    }

    @SuppressLint("MissingPermission")
    private fun showPairedDevicesDialog() {
        val adapter = getBluetoothAdapter() ?: return
        val bonded = adapter.bondedDevices?.toList().orEmpty()

        if (bonded.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No Paired Bluetooth Devices")
                .setMessage(
                    "Pair your phone with HC-05 in Android Bluetooth Settings first " +
                        "(default PIN is 1234 or 0000), then tap Connect HC-05 again."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }

        // Prioritize HC-05 at the top of the device picker
        val sorted = bonded.sortedWith(
            compareByDescending<BluetoothDevice> {
                (it.name ?: "").contains("HC-05", ignoreCase = true) ||
                    (it.name ?: "").contains("HC05", ignoreCase = true)
            }.thenBy { it.name ?: it.address }
        )

        val labels = sorted.map { dev ->
            val name = dev.name?.takeIf { it.isNotBlank() } ?: "Unknown Device"
            "$name\n${dev.address}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Select HC-05 Bluetooth Module")
            .setItems(labels) { _, which ->
                btClient.connect(adapter, sorted[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // =========================================================================
    // BluetoothSppClient.Listener Callbacks (Main Thread)
    // =========================================================================

    override fun onConnecting(deviceName: String) {
        binding.btnConnect.isEnabled = false
        binding.btnConnect.text = getString(R.string.connecting)
        appendTerminalLine("[BT] Connecting to $deviceName…", R.color.accent_amber)
    }

    override fun onConnected(deviceName: String) {
        binding.btnConnect.isEnabled = true
        binding.btnConnect.text = getString(R.string.connected_fmt, deviceName)
        binding.btnConnect.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.accent_green_bg)
        )
        binding.btnConnect.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
        appendTerminalLine("[BT] Connected to $deviceName", R.color.terminal_tx)

        // Sync active limit & query initial board state automatically
        mainHandler.postDelayed({
            if (btClient.isConnected) {
                btClient.sendLine(ProtocolCodec.cmdStatus())
            }
        }, 250L)
    }

    override fun onDisconnected(reason: String) {
        binding.btnConnect.isEnabled = true
        binding.btnConnect.text = getString(R.string.connect_hc05)
        binding.btnConnect.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.neutral_pill_bg)
        )
        binding.btnConnect.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        lampPending = null
        plugPending = null
        appendTerminalLine("[BT] $reason", R.color.terminal_err)
        renderDashboard()
    }

    override fun onLineSent(line: String) {
        appendTerminalLine("→ $line", R.color.terminal_tx)
    }

    override fun onLineReceived(line: String) {
        val msg = ProtocolCodec.parseBoardLine(line)
        val colorRes = if (msg is BoardMessage.ErrorReply || msg is BoardMessage.Unknown) {
            R.color.terminal_err
        } else {
            R.color.terminal_rx
        }
        appendTerminalLine("← $line", colorRes)

        when (msg) {
            is BoardMessage.Temperature -> {
                currentTempC = msg.celsius
                currentTempText = msg.rawText
                lastTempTimestampMs = System.currentTimeMillis()
            }
            is BoardMessage.Door -> {
                val changed = doorState != msg.state
                doorState = msg.state
                if (changed) {
                    recordDoorEvent(msg.state)
                }
            }
            is BoardMessage.Alarm -> {
                boardAlarmOn = msg.active
            }
            is BoardMessage.LampState -> {
                mainHandler.removeCallbacks(lampAckTimeoutRunnable)
                lampPending = null
                lampOn = msg.on
            }
            is BoardMessage.PlugState -> {
                mainHandler.removeCallbacks(plugAckTimeoutRunnable)
                plugPending = null
                plugOn = msg.on
            }
            is BoardMessage.LimitAck -> {
                activeLimitC = msg.limitC
                saveLimitToPrefs(msg.limitC)
                binding.etLimitValue.setText(msg.limitC.toString())
            }
            is BoardMessage.ErrorReply -> {
                Toast.makeText(
                    this,
                    "Board rejected command: ${msg.rejectedLine}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            is BoardMessage.Unknown -> Unit
        }

        renderDashboard()
    }

    // =========================================================================
    // State Rendering & Persistence
    // =========================================================================

    private fun renderDashboard() {
        // 1. Temperature (R4)
        binding.tvTemperature.text = if (currentTempText != null) {
            "${currentTempText}°C"
        } else {
            getString(R.string.temp_placeholder)
        }
        updateTemperatureAgeText()

        // 2. Over-Temperature Alert (R5): board ALARM:1 OR local temp > activeLimitC
        val localOverLimit = currentTempC?.let { it > activeLimitC.toDouble() } ?: false
        val showAlarm = boardAlarmOn || localOverLimit

        if (showAlarm) {
            binding.cardAlarmBanner.visibility = View.VISIBLE
            binding.tvAlarmText.text =
                "⚠ Temperature (${currentTempText ?: "--"}°C) is above limit ($activeLimitC°C)!"
            startAlarmPulse()
            if (!wasShowingAlarm) {
                triggerAlertVibration()
            }
        } else {
            binding.cardAlarmBanner.visibility = View.GONE
            stopAlarmPulse()
        }
        wasShowingAlarm = showAlarm

        // 3. Lamp & Plug Controls (R1 & R2)
        isUpdatingSwitches = true
        val targetLampSwitch = lampPending ?: lampOn
        if (binding.switchLamp.isChecked != targetLampSwitch) {
            binding.switchLamp.isChecked = targetLampSwitch
        }
        binding.tvLampState.text = when {
            lampPending != null -> "Waiting for ACK…"
            lampOn -> "ON"
            else -> "OFF"
        }
        binding.tvLampState.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    lampPending != null -> R.color.accent_amber
                    lampOn -> R.color.accent_green
                    else -> R.color.text_primary
                }
            )
        )

        val targetPlugSwitch = plugPending ?: plugOn
        if (binding.switchPlug.isChecked != targetPlugSwitch) {
            binding.switchPlug.isChecked = targetPlugSwitch
        }
        binding.tvPlugState.text = when {
            plugPending != null -> "Waiting for ACK…"
            plugOn -> "ON"
            else -> "OFF"
        }
        binding.tvPlugState.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    plugPending != null -> R.color.accent_amber
                    plugOn -> R.color.accent_green
                    else -> R.color.text_primary
                }
            )
        )
        isUpdatingSwitches = false

        // 4. Door Badge (R3)
        when (doorState) {
            DoorState.OPEN -> {
                binding.tvDoorBadge.text = "OPEN"
                binding.tvDoorBadge.setBackgroundResource(R.drawable.bg_pill_red)
                binding.tvDoorBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_red))
            }
            DoorState.CLOSED -> {
                binding.tvDoorBadge.text = "CLOSED"
                binding.tvDoorBadge.setBackgroundResource(R.drawable.bg_pill_green)
                binding.tvDoorBadge.setTextColor(
                    ContextCompat.getColor(this, R.color.accent_green)
                )
            }
            DoorState.UNKNOWN -> {
                binding.tvDoorBadge.text = "UNKNOWN"
                binding.tvDoorBadge.setBackgroundResource(R.drawable.bg_pill_neutral)
                binding.tvDoorBadge.setTextColor(
                    ContextCompat.getColor(this, R.color.text_secondary)
                )
            }
        }

        // 5. Active Limit Subtitle
        binding.tvActiveLimitHint.text = "Active limit: $activeLimitC °C"

        // 6. Door History List (R6)
        renderDoorLog()
    }

    private fun renderDoorLog() {
        if (doorLog.isEmpty()) {
            binding.tvEmptyDoorLog.visibility = View.VISIBLE
            binding.rvDoorLog.visibility = View.GONE
        } else {
            binding.tvEmptyDoorLog.visibility = View.GONE
            binding.rvDoorLog.visibility = View.VISIBLE
            doorLogAdapter.submitList(doorLog.toList())
        }
    }

    private fun updateTemperatureAgeText() {
        if (lastTempTimestampMs == 0L) {
            binding.tvLastUpdated.text = getString(R.string.updated_never)
            return
        }
        val elapsedSec = ((System.currentTimeMillis() - lastTempTimestampMs) / 1000L).coerceAtLeast(0L)
        binding.tvLastUpdated.text = if (elapsedSec <= 1L) "Just now" else "${elapsedSec}s ago"
    }

    private fun recordDoorEvent(state: DoorState) {
        if (state == DoorState.UNKNOWN) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        doorLog.add(0, DoorLogEntry(timestamp = stamp, state = state))
        if (doorLog.size > MAX_DOOR_LOG) {
            doorLog.subList(MAX_DOOR_LOG, doorLog.size).clear()
        }
        saveDoorLogToPrefs()
    }

    private fun appendTerminalLine(text: String, colorRes: Int) {
        val timePrefix = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val fullLine = "[$timePrefix] $text\n"
        val start = terminalBuffer.length
        terminalBuffer.append(fullLine)
        terminalBuffer.setSpan(
            ForegroundColorSpan(ContextCompat.getColor(this, colorRes)),
            start,
            terminalBuffer.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (terminalBuffer.length > MAX_TERMINAL_CHARS) {
            terminalBuffer.delete(0, terminalBuffer.length - MAX_TERMINAL_CHARS)
        }
        binding.tvTerminalLog.text = terminalBuffer
        binding.scrollTerminal.post {
            binding.scrollTerminal.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun startAlarmPulse() {
        if (alarmPulseAnimator?.isRunning == true) return
        alarmPulseAnimator = ObjectAnimator.ofFloat(binding.cardAlarmBanner, "alpha", 1f, 0.55f)
            .apply {
                duration = 550L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
    }

    private fun stopAlarmPulse() {
        alarmPulseAnimator?.cancel()
        alarmPulseAnimator = null
        binding.cardAlarmBanner.alpha = 1f
    }

    private fun triggerAlertVibration() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 200, 120, 200), -1)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(300L)
            }
        }
    }

    private fun loadPersistedState() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        activeLimitC = prefs.getInt(KEY_TEMP_LIMIT, 30)
        binding.etLimitValue.setText(activeLimitC.toString())

        val rawLog = prefs.getString(KEY_DOOR_LOG, "") ?: ""
        doorLog.clear()
        if (rawLog.isNotBlank()) {
            rawLog.split("\n").mapNotNull { DoorLogEntry.deserialize(it) }.forEach {
                doorLog.add(it)
            }
        }
    }

    private fun saveLimitToPrefs(limitC: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_TEMP_LIMIT, limitC)
            .apply()
    }

    private fun saveDoorLogToPrefs() {
        val serialized = doorLog.joinToString("\n") { it.serialize() }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DOOR_LOG, serialized)
            .apply()
    }
}
