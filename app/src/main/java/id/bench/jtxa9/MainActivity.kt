package id.bench.jtxa9

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import android.widget.*
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.driver.ProbeTable
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    companion object {
        const val VID = 0x1A86
        const val PID = 0x7522
        const val ACTION_USB_PERMISSION = "id.bench.jtxa9.USB_PERMISSION"
    }

    private lateinit var usbManager: UsbManager
    private var port: UsbSerialPort? = null
    private var readThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeLock = Any()

    private lateinit var status: TextView
    private lateinit var bigState: TextView
    private lateinit var voltage: TextView
    private lateinit var current: TextView
    private lateinit var power: TextView
    private lateinit var capacity: TextView
    private lateinit var energy: TextView
    private lateinit var elapsed: TextView
    private lateinit var raw: TextView
    private lateinit var controlLog: TextView
    private lateinit var settingsOutput: TextView
    private lateinit var connect: Button
    private lateinit var versionButton: Button
    private lateinit var readSettingsButton: Button
    private lateinit var settingId: EditText
    private lateinit var settingValue: EditText
    private lateinit var saveSettingButton: Button
    private lateinit var persistSettingsButton: Button
    private lateinit var modeButtons: List<Button>


    private lateinit var waveform: WaveformView
    private lateinit var gauge: GaugeView
    private lateinit var stats: TextView
    private lateinit var pauseGraphButton: Button
    private var graphPaused = false
    private val samples = ArrayDeque<Sample>()
    private var sampleCounter = 0L
    private var latestVoltage = 0.0
    private var latestCurrent = 0.0
    private var latestPower = 0.0
    private var latestCapacity = 0.0
    private var latestEnergy = 0.0
    private var minVoltage = Double.POSITIVE_INFINITY
    private var maxVoltage = Double.NEGATIVE_INFINITY
    private var minCurrent = Double.POSITIVE_INFINITY
    private var maxCurrent = Double.NEGATIVE_INFINITY
    private data class Sample(val t: Long, val v: Double, val a: Double, val w: Double)

    private val modeLabels = listOf("VI", "POWER", "VOLT", "DIODE")
    private val modeCommands = mapOf("VI" to "setC\r\n", "POWER" to "setB\r\n", "VOLT" to "setV\r\n", "DIODE" to "setD\r\n")
    private val modePrefixes = mapOf("VI" to "qc", "POWER" to "db", "VOLT" to "dv", "DIODE" to "zd")
    private var activeMode: String? = null
    private var pendingMode: String? = null
    private var modeAttempts = 0
    private var modeTimeout: Runnable? = null

    private var versionPending = false
    private var versionTimeout: Runnable? = null
    private var settingsReadPending = false
    private var settingsReadStarted = false
    private val settingsLines = mutableListOf<String>()
    private var settingsReadTimeout: Runnable? = null
    private var settingWriteId: Int? = null
    private var settingWriteTimeout: Runnable? = null
    private var settingsSavePending = false
    private var settingsSaveTimeout: Runnable? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_USB_PERMISSION) {
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) {
                    openDevice(device)
                } else {
                    setStatus("Izin USB ditolak")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        registerReceiver(permissionReceiver, IntentFilter(ACTION_USB_PERMISSION))
        buildUi()
        setStatus("Belum terhubung — sambungkan JTX A9 melalui OTG")
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 14, 14, 14)
            setBackgroundColor(0xFF101827.toInt())
        }
        fun label(text: String, size: Float, color: Int = 0xFFE5E7EB.toInt(), bold: Boolean = false): TextView =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(null, 1)
                gravity = Gravity.CENTER
            }

        root.addView(label("JTX A9  •  USB OTG MONITOR", 20f, 0xFFFFFFFF.toInt(), true))
        status = label("Menunggu perangkat", 12f, 0xFF9CA3AF.toInt())
        root.addView(status)
        bigState = label("—", 30f, 0xFF22C55E.toInt(), true)
        root.addView(bigState)

        val grid = GridLayout(this).apply { columnCount = 2; rowCount = 3; useDefaultMargins = true }
        fun tile(caption: String, initial: String): TextView {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(8, 10, 8, 10)
                setBackgroundColor(0xFF1F2937.toInt())
            }
            box.addView(label(caption, 12f, 0xFF9CA3AF.toInt(), true))
            val value = label(initial, 25f, 0xFFFFFFFF.toInt(), true)
            box.addView(value)
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(4, 4, 4, 4)
            }
            grid.addView(box, lp)
            return value
        }
        voltage = tile("VOLTAGE", "— V")
        current = tile("CURRENT", "— A")
        power = tile("POWER", "— W")
        capacity = tile("CAPACITY", "— mAh")
        energy = tile("ENERGY", "— mWh")
        elapsed = tile("TIME", "—")
        root.addView(grid)

        gauge = GaugeView(this)
        root.addView(gauge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(170)
        ))
        root.addView(label("LIVE WAVEFORM  •  V / A / W TREND", 13f, 0xFF93C5FD.toInt(), true))
        waveform = WaveformView(this)
        root.addView(waveform, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(210)
        ))
        stats = label("MIN/MAX  V: — / —    A: — / —", 11f, 0xFFCBD5E1.toInt())
        root.addView(stats)
        val graphRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        pauseGraphButton = Button(this).apply {
            text = "Pause grafik"
            setOnClickListener {
                graphPaused = !graphPaused
                text = if (graphPaused) "Resume grafik" else "Pause grafik"
                setStatus(if (graphPaused) "Grafik dijeda; pembacaan tetap berjalan" else "Grafik dilanjutkan")
            }
        }
        graphRow.addView(pauseGraphButton)
        graphRow.addView(Button(this).apply {
            text = "Clear grafik"
            setOnClickListener { clearHistory() }
        })
        graphRow.addView(Button(this).apply {
            text = "Ekspor CSV"
            setOnClickListener { exportCsv() }
        })
        root.addView(graphRow)

        val connectionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 4)
        }
        connect = Button(this).apply {
            text = "Hubungkan USB"
            setOnClickListener { if (port == null) findAndConnect() else disconnect() }
        }
        connectionRow.addView(connect)
        versionButton = Button(this).apply {
            text = "Versi"
            isEnabled = false
            setOnClickListener { requestFirmwareVersion() }
        }
        connectionRow.addView(versionButton)
        root.addView(connectionRow)

        root.addView(label("KONTROL MODE", 13f, 0xFF93C5FD.toInt(), true))
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        modeButtons = modeLabels.map { mode ->
            Button(this).apply {
                text = mode
                isEnabled = false
                setOnClickListener { requestMode(mode) }
                modeRow.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        root.addView(modeRow)

        root.addView(label("PENGATURAN PERANGKAT", 13f, 0xFF93C5FD.toInt(), true))
        val settingsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        readSettingsButton = Button(this).apply {
            text = "Baca GETP ALL"
            isEnabled = false
            setOnClickListener { requestDeviceSettings() }
        }
        settingsRow.addView(readSettingsButton)
        persistSettingsButton = Button(this).apply {
            text = "Simpan SAVEP"
            isEnabled = false
            setOnClickListener { persistDeviceSettings() }
        }
        settingsRow.addView(persistSettingsButton)
        root.addView(settingsRow)

        val editRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        settingId = EditText(this).apply {
            hint = "ID"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF9CA3AF.toInt())
            setBackgroundColor(0xFF263449.toInt())
        }
        editRow.addView(settingId, LinearLayout.LayoutParams(0, 48, 1f))
        settingValue = EditText(this).apply {
            hint = "Nilai"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF9CA3AF.toInt())
            setBackgroundColor(0xFF263449.toInt())
        }
        editRow.addView(settingValue, LinearLayout.LayoutParams(0, 48, 2f))
        saveSettingButton = Button(this).apply {
            text = "SETP"
            isEnabled = false
            setOnClickListener { writeDeviceSetting() }
        }
        editRow.addView(saveSettingButton)
        root.addView(editRow)

        settingsOutput = label("Hasil GETP ALL akan tampil di sini.", 11f, 0xFFCBD5E1.toInt())
        settingsOutput.gravity = Gravity.START
        settingsOutput.setPadding(8, 8, 8, 8)
        root.addView(settingsOutput)

        raw = label("RX: menunggu data serial…", 11f, 0xFF9CA3AF.toInt())
        root.addView(raw)
        controlLog = label("TX: belum ada perintah", 11f, 0xFF93C5FD.toInt())
        root.addView(controlLog)

        root.addView(label("115200 baud • 8-N-1 • mode berubah setelah data konfirmasi diterima", 10f, 0xFF6B7280.toInt()))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
    }


    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun recordSample(v: Double, a: Double, w: Double) {
        latestVoltage = v; latestCurrent = a; latestPower = w
        minVoltage = minOf(minVoltage, v); maxVoltage = maxOf(maxVoltage, v)
        minCurrent = minOf(minCurrent, a); maxCurrent = maxOf(maxCurrent, a)
        if (!graphPaused) {
            samples.addLast(Sample(System.currentTimeMillis(), v, a, w))
            while (samples.size > 600) samples.removeFirst()
            waveform.setPoints(samples.map { Triple(it.v, it.a, it.w) })
        }
        gauge.setReading(v, a)
        stats.text = String.format(Locale.US,
            "MIN/MAX  V: %.3f / %.3f V    A: %.3f / %.3f A",
            if (minVoltage.isFinite()) minVoltage else 0.0,
            if (maxVoltage.isFinite()) maxVoltage else 0.0,
            if (minCurrent.isFinite()) minCurrent else 0.0,
            if (maxCurrent.isFinite()) maxCurrent else 0.0)
    }

    private fun clearHistory() {
        samples.clear()
        minVoltage = Double.POSITIVE_INFINITY; maxVoltage = Double.NEGATIVE_INFINITY
        minCurrent = Double.POSITIVE_INFINITY; maxCurrent = Double.NEGATIVE_INFINITY
        waveform.setPoints(emptyList())
        stats.text = "MIN/MAX  V: — / —    A: — / —"
        setStatus("Riwayat grafik dibersihkan")
    }

    private fun exportCsv() {
        if (samples.isEmpty()) {
            setStatus("Belum ada sampel untuk diekspor")
            return
        }
        val csv = buildString {
            append("timestamp,voltage_V,current_A,power_W\n")
            samples.forEach {
                append("${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(it.t))},")
                append(String.format(Locale.US, "%.6f,%.6f,%.6f\n", it.v, it.a, it.w))
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "JTX A9 measurement")
            putExtra(Intent.EXTRA_TEXT, csv)
        }
        startActivity(Intent.createChooser(send, "Bagikan data CSV"))
    }

    private fun findAndConnect() {
        val table = ProbeTable().apply { addProduct(VID, PID, Ch34xSerialDriver::class.java) }
        val drivers = UsbSerialProber(table).findAllDrivers(usbManager)
        val driver = drivers.firstOrNull { it.device.vendorId == VID && it.device.productId == PID }
        if (driver == null) {
            setStatus("JTX A9 belum ditemukan (VID 1A86 / PID 7522). Periksa OTG dan kabel data.")
            return
        }
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            val pi = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_USB_PERMISSION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            usbManager.requestPermission(device, pi)
        } else {
            openDevice(device)
        }
    }

    private fun openDevice(device: UsbDevice) {
        try {
            val driver = UsbSerialProber(
                ProbeTable().apply { addProduct(VID, PID, Ch34xSerialDriver::class.java) }
            ).probeDevice(device) ?: throw IOException("Driver CH34x tidak cocok")
            val connection = usbManager.openDevice(device) ?: throw IOException("Gagal membuka USB")
            val p = driver.ports.firstOrNull() ?: throw IOException("Port serial tidak tersedia")
            p.open(connection)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            p.dtr = true
            p.rts = true
            port = p
            connect.text = "Putuskan USB"
            setControlsEnabled(true)
            setStatus("Terhubung • CH340 • 115200 8-N-1")
            startReader(p)
        } catch (e: Exception) {
            setStatus("Gagal: ${e.message}")
        }
    }

    private fun setControlsEnabled(enabled: Boolean) {
        versionButton.isEnabled = enabled
        readSettingsButton.isEnabled = enabled
        saveSettingButton.isEnabled = enabled
        persistSettingsButton.isEnabled = enabled
        modeButtons.forEach { it.isEnabled = enabled }
    }

    private fun startReader(p: UsbSerialPort) {
        running.set(true)
        readThread = Thread {
            val buffer = ByteArray(256)
            val line = StringBuilder()
            while (running.get()) {
                try {
                    val n = p.read(buffer, 1000)
                    for (i in 0 until n) {
                        val c = buffer[i].toInt() and 0xff
                        if (c == 10) {
                            val s = line.toString().trim()
                            line.setLength(0)
                            if (s.isNotEmpty()) runOnUiThread { handleIncomingLine(s) }
                        } else if (c != 13 && line.length < 512) {
                            line.append(c.toChar())
                        } else if (line.length >= 512) {
                            line.setLength(0)
                        }
                    }
                } catch (e: Exception) {
                    if (running.get()) runOnUiThread { setStatus("USB read error: ${e.message}") }
                    break
                }
            }
        }.apply { name = "JTX-serial-reader"; start() }
    }

    private fun handleIncomingLine(line: String) {
        raw.text = "RX: $line"

        if (versionPending && !isTelemetryLine(line)) {
            versionPending = false
            versionTimeout?.let { mainHandler.removeCallbacks(it) }
            versionTimeout = null
            setStatus("Firmware: $line")
            appendControlLog("RX VERSION: $line")
            return
        }

        if (handleSettingsLine(line)) return

        val mode = modePrefixes.entries.firstOrNull { line.startsWith("${it.value}'") }?.key
        if (mode != null) {
            if (pendingMode == mode) {
                modeTimeout?.let { mainHandler.removeCallbacks(it) }
                modeTimeout = null
                pendingMode = null
                activeMode = mode
                bigState.text = mode
                setStatus("Mode terkonfirmasi: $mode")
            } else if (pendingMode == null) {
                activeMode = mode
                bigState.text = mode
            }
        }
        parseTelemetry(line)
    }

    private fun isTelemetryLine(line: String): Boolean =
        line.startsWith("qc'") || line.startsWith("zd'") || line.startsWith("dv'") || line.startsWith("db'")

    private fun parseTelemetry(line: String) {
        val match = Regex("^(dv|zd|qc|db)'([0-9+\\-\\.eE: ]+)$").matchEntire(line) ?: return
        val prefix = match.groupValues[1]
        val tokens = match.groupValues[2].trim().split(Regex("\\s+"))
        fun num(i: Int): Double? = tokens.getOrNull(i)?.toDoubleOrNull()?.takeIf { it.isFinite() }

        when (prefix) {
            "qc" -> {
                val a = num(0) ?: return
                val v = num(1) ?: return
                current.text = fmt(a, " A")
                voltage.text = fmt(v, " V")
                power.text = fmt(a * v, " W")
                recordSample(v, a, a * v)
                bigState.text = "VI"
            }
            "dv" -> {
                val v = num(0) ?: return
                voltage.text = fmt(v, " V")
                recordSample(v, latestCurrent, v * latestCurrent)
                bigState.text = "VOLT"
            }
            "db" -> {
                if (tokens.size !in listOf(3, 4, 6)) return
                val a = num(0) ?: return
                val v = num(1) ?: return
                val w = if (tokens.size == 6) num(2) ?: return else v * a
                val mah = num(if (tokens.size == 6) 3 else 2) ?: return
                val mwh = if (tokens.size >= 4) num(if (tokens.size == 6) 4 else 3) else null
                current.text = fmt(a, " A")
                voltage.text = fmt(v, " V")
                power.text = fmt(w, " W")
                recordSample(v, a, w)
                capacity.text = fmt(mah, " mAh")
                if (mwh != null) energy.text = fmt(mwh, " mWh")
                if (tokens.size == 6) elapsed.text = tokens[5]
                bigState.text = "POWER"
            }
            "zd" -> {
                val x = num(0) ?: return
                bigState.text = "DIODE"
                voltage.text = fmt(x, " V")
            }
        }
    }

    private fun requestMode(mode: String) {
        if (port == null) {
            setStatus("Hubungkan JTX A9 terlebih dahulu")
            return
        }
        if (pendingMode != null) {
            setStatus("Tunggu konfirmasi mode $pendingMode")
            return
        }
        if (activeMode == mode) {
            setStatus("Mode $mode sudah aktif")
            return
        }
        pendingMode = mode
        modeAttempts = 0
        sendModeAttempt()
    }

    private fun sendModeAttempt() {
        val mode = pendingMode ?: return
        if (modeAttempts >= 3) {
            pendingMode = null
            modeTimeout = null
            setStatus("Gagal konfirmasi mode $mode setelah 3 percobaan")
            appendControlLog("MODE FAIL: $mode")
            return
        }
        val command = modeCommands[mode] ?: return
        try {
            writeSerial(command)
            modeAttempts++
            appendControlLog("TX MODE ($mode) percobaan $modeAttempts: ${command.trim()}")
            setStatus("Meminta mode $mode • percobaan $modeAttempts/3")
            modeTimeout?.let { mainHandler.removeCallbacks(it) }
            modeTimeout = Runnable { sendModeAttempt() }.also {
                mainHandler.postDelayed(it, 1000)
            }
        } catch (e: Exception) {
            pendingMode = null
            setStatus("Gagal mengirim mode: ${e.message}")
        }
    }

    private fun requestFirmwareVersion() {
        if (port == null || versionPending) return
        if (settingsReadPending || settingWriteId != null || settingsSavePending || pendingMode != null) {
            setStatus("Selesaikan operasi yang sedang berjalan terlebih dahulu")
            return
        }
        versionPending = true
        try {
            writeSerial("G_VER\r\n")
            appendControlLog("TX: G_VER")
            setStatus("Meminta versi firmware…")
            versionTimeout = Runnable {
                versionPending = false
                setStatus("Tidak ada respons versi firmware")
            }.also { mainHandler.postDelayed(it, 2500) }
        } catch (e: Exception) {
            versionPending = false
            setStatus("Gagal meminta versi: ${e.message}")
        }
    }

    private fun requestDeviceSettings() {
        if (port == null || settingsReadPending) return
        if (versionPending || settingWriteId != null || settingsSavePending || pendingMode != null) {
            setStatus("Selesaikan operasi yang sedang berjalan terlebih dahulu")
            return
        }
        settingsReadPending = true
        settingsReadStarted = false
        settingsLines.clear()
        try {
            writeSerial("GETP ALL\r\n")
            appendControlLog("TX: GETP ALL")
            setStatus("Membaca pengaturan perangkat…")
            settingsReadTimeout = Runnable {
                settingsReadPending = false
                settingsReadStarted = false
                settingsOutput.text = "GETP timeout. Perangkat tidak mengirim PARAMS_END."
                setStatus("Pembacaan pengaturan timeout")
            }.also { mainHandler.postDelayed(it, 5000) }
        } catch (e: Exception) {
            settingsReadPending = false
            setStatus("Gagal GETP: ${e.message}")
        }
    }

    private fun handleSettingsLine(line: String): Boolean {
        if (settingsReadPending) {
            when {
                line == "PARAMS_BEGIN" -> {
                    settingsReadStarted = true
                    settingsLines.clear()
                    return true
                }
                line.startsWith("GETP ERR") -> {
                    finishSettingsRead()
                    settingsOutput.text = line
                    setStatus("Perangkat menolak GETP")
                    return true
                }
                settingsReadStarted && line.startsWith("P,") -> {
                    settingsLines.add(line)
                    return true
                }
                settingsReadStarted && line == "PARAMS_END" -> {
                    finishSettingsRead()
                    settingsOutput.text = formatSettings(settingsLines)
                    setStatus("Pengaturan diterima: ${settingsLines.size} parameter")
                    return true
                }
            }
        }

        val writeId = settingWriteId
        if (writeId != null) {
            if (line.startsWith("SETP OK")) {
                val confirmedId = line.trim().split(Regex("\\s+")).getOrNull(2)?.toIntOrNull()
                if (confirmedId == writeId) {
                    settingWriteId = null
                    settingWriteTimeout?.let { mainHandler.removeCallbacks(it) }
                    settingWriteTimeout = null
                    setStatus("Pengaturan ID $writeId diterima perangkat")
                    return true
                }
            } else if (line.startsWith("SETP ERR")) {
                settingWriteId = null
                settingWriteTimeout?.let { mainHandler.removeCallbacks(it) }
                settingWriteTimeout = null
                setStatus("Perangkat menolak SETP: $line")
                return true
            }
        }

        if (settingsSavePending && line == "SAVEP OK") {
            settingsSavePending = false
            settingsSaveTimeout?.let { mainHandler.removeCallbacks(it) }
            settingsSaveTimeout = null
            setStatus("Pengaturan berhasil disimpan di perangkat")
            return true
        }
        return false
    }

    private fun finishSettingsRead() {
        settingsReadPending = false
        settingsReadStarted = false
        settingsReadTimeout?.let { mainHandler.removeCallbacks(it) }
        settingsReadTimeout = null
    }

    private fun formatSettings(lines: List<String>): String {
        if (lines.isEmpty()) return "Perangkat tidak mengirim parameter yang dapat ditampilkan."
        return lines.joinToString("\n") { line ->
            val p = line.split(",")
            val id = p.getOrNull(1)?.trim() ?: "?"
            val type = p.getOrNull(2)?.trim() ?: "?"
            val value = p.getOrNull(3)?.trim() ?: "?"
            val nameIndex = when (type) {
                "INT" -> 6
                "FLOAT" -> 7
                "STRING" -> {
                    val count = p.getOrNull(4)?.toIntOrNull() ?: 0
                    5 + count
                }
                else -> p.size
            }
            val name = p.drop(nameIndex).joinToString(",").trim().ifBlank { "Parameter $id" }
            "ID $id • $name\n  $type = $value\n  RAW: $line"
        }
    }

    private fun writeDeviceSetting() {
        if (port == null || settingWriteId != null) return
        if (settingsReadPending || versionPending || settingsSavePending || pendingMode != null) {
            setStatus("Selesaikan operasi lain terlebih dahulu")
            return
        }
        val id = settingId.text.toString().trim().toIntOrNull()
        val value = settingValue.text.toString().trim()
        if (id == null || id < 0 || value.isBlank() || value.contains("\n") || value.contains("\r")) {
            setStatus("Isi ID angka dan nilai parameter yang valid")
            return
        }
        try {
            settingWriteId = id
            writeSerial("SETP $id $value\r\n")
            appendControlLog("TX: SETP $id $value")
            setStatus("Menunggu konfirmasi SETP ID $id…")
            settingWriteTimeout = Runnable {
                settingWriteId = null
                setStatus("SETP timeout: perangkat belum mengonfirmasi ID $id")
            }.also { mainHandler.postDelayed(it, 2500) }
        } catch (e: Exception) {
            settingWriteId = null
            setStatus("Gagal SETP: ${e.message}")
        }
    }

    private fun persistDeviceSettings() {
        if (port == null || settingsSavePending) return
        if (settingsReadPending || versionPending || settingWriteId != null || pendingMode != null) {
            setStatus("Selesaikan operasi lain terlebih dahulu")
            return
        }
        try {
            settingsSavePending = true
            writeSerial("SAVEP\r\n")
            appendControlLog("TX: SAVEP")
            setStatus("Menunggu konfirmasi penyimpanan…")
            settingsSaveTimeout = Runnable {
                settingsSavePending = false
                setStatus("SAVEP timeout: belum ada konfirmasi perangkat")
            }.also { mainHandler.postDelayed(it, 3000) }
        } catch (e: Exception) {
            settingsSavePending = false
            setStatus("Gagal SAVEP: ${e.message}")
        }
    }

    private fun writeSerial(command: String) {
        val p = port ?: throw IOException("USB belum terhubung")
        synchronized(writeLock) {
            p.write(command.toByteArray(Charsets.US_ASCII), 1000)
        }
    }

    private fun appendControlLog(message: String) {
        controlLog.text = message
    }

    private fun fmt(v: Double, unit: String) = String.format(Locale.US, "%.3f%s", v, unit)

    private fun setStatus(message: String) {
        if (::status.isInitialized) status.text = message
    }

    private fun disconnect() {
        running.set(false)
        modeTimeout?.let { mainHandler.removeCallbacks(it) }
        versionTimeout?.let { mainHandler.removeCallbacks(it) }
        settingsReadTimeout?.let { mainHandler.removeCallbacks(it) }
        settingWriteTimeout?.let { mainHandler.removeCallbacks(it) }
        settingsSaveTimeout?.let { mainHandler.removeCallbacks(it) }
        pendingMode = null
        versionPending = false
        settingsReadPending = false
        settingWriteId = null
        settingsSavePending = false
        try { port?.close() } catch (_: Exception) {}
        port = null
        if (::connect.isInitialized) {
            connect.text = "Hubungkan USB"
            setControlsEnabled(false)
        }
        setStatus("Terputus")
    }

    override fun onDestroy() {
        disconnect()
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }
}


private class GaugeView(context: android.content.Context) : View(context) {
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF34465E.toInt(); style = Paint.Style.STROKE; strokeWidth = 13f
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF38BDF8.toInt(); strokeWidth = 4f; strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE5E7EB.toInt(); textSize = 12f; textAlign = Paint.Align.CENTER
    }
    private var voltage = 0.0
    private var current = 0.0
    fun setReading(v: Double, a: Double) { voltage = v; current = a; invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height * .82f
        val radius = minOf(width * .34f, height * .68f)
        val rect = RectF(cx-radius, cy-radius, cx+radius, cy+radius)
        canvas.drawArc(rect, 180f, 180f, false, arcPaint)
        val fraction = (voltage / 30.0).coerceIn(0.0, 1.0)
        val angle = Math.toRadians(180.0 + fraction * 180.0)
        val x = cx + (radius * .82f * kotlin.math.cos(angle)).toFloat()
        val y = cy + (radius * .82f * kotlin.math.sin(angle)).toFloat()
        canvas.drawLine(cx, cy, x, y, needlePaint)
        canvas.drawCircle(cx, cy, 6f, needlePaint)
        canvas.drawText(String.format(Locale.US, "%.3f V  •  %.3f A", voltage, current), cx, height-8f, textPaint)
        canvas.drawText("0", cx-radius, cy+18f, textPaint)
        canvas.drawText("30 V", cx+radius, cy+18f, textPaint)
    }
}

private class WaveformView(context: android.content.Context) : View(context) {
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF52647A.toInt(); strokeWidth = 1f; style = Paint.Style.STROKE
    }
    private val voltagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF35D399.toInt(); strokeWidth = 2.5f; style = Paint.Style.STROKE
    }
    private val currentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF08BC4.toInt(); strokeWidth = 2.5f; style = Paint.Style.STROKE
    }
    private val powerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF60A5FA.toInt(); strokeWidth = 1.8f; style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCBD5E1.toInt(); textSize = 10f
    }
    private val points = ArrayList<Triple<Double,Double,Double>>()
    fun setPoints(data: List<Triple<Double,Double,Double>>) { points.clear(); points.addAll(data); invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xFF152235.toInt())
        val left = 34f; val right = width - 34f; val top = 14f; val bottom = height - 22f
        for (i in 0..4) {
            val y = top + (bottom-top) * i / 4f
            canvas.drawLine(left,y,right,y,gridPaint)
        }
        for (i in 0..5) {
            val x = left + (right-left) * i / 5f
            canvas.drawLine(x,top,x,bottom,gridPaint)
        }
        canvas.drawText("V", 8f, 13f, labelPaint)
        canvas.drawText("A", width-22f, 13f, labelPaint)
        if (points.size < 2) {
            canvas.drawText("Menunggu data pengukuran…", left+8f, (top+bottom)/2f, labelPaint)
            return
        }
        val vMax = maxOf(1.0, points.maxOf { it.first } * 1.15)
        val aMax = maxOf(0.1, points.maxOf { it.second } * 1.15)
        val wMax = maxOf(1.0, points.maxOf { it.third } * 1.15)
        fun drawSeries(index: Int, max: Double, paint: Paint) {
            val path = Path()
            points.forEachIndexed { i, p ->
                val value = when(index) { 0 -> p.first; 1 -> p.second; else -> p.third }
                val x = left + (right-left) * i / (points.size-1).toFloat()
                val y = bottom - ((value/max).coerceIn(0.0,1.0) * (bottom-top)).toFloat()
                if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
            }
            canvas.drawPath(path,paint)
        }
        drawSeries(0,vMax,voltagePaint)
        drawSeries(1,aMax,currentPaint)
        drawSeries(2,wMax,powerPaint)
        canvas.drawText(String.format(Locale.US,"V max %.2f",vMax), left, height-5f, voltagePaint)
        canvas.drawText(String.format(Locale.US,"A max %.2f",aMax), left+90f, height-5f, currentPaint)
        canvas.drawText(String.format(Locale.US,"W max %.2f",wMax), left+180f, height-5f, powerPaint)
    }
}
