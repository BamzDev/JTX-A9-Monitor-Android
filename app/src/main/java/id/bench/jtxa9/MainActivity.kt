package id.bench.jtxa9

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.graphics.pdf.PdfDocument
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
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

    // Local analysis features: no undocumented commands are sent to the meter.
    private lateinit var waveform: WaveformView
    private lateinit var featureStatus: TextView
    private lateinit var schematicView: SchematicView
    private val faultDetector = FaultDetector()
    private val captured = ArrayDeque<MeasurementSample>()
    private var baseline: MeasurementSample? = null
    private var latestSample: MeasurementSample? = null
    private var samplePaused = false
    private var lastFaults = emptyList<String>()
    private val CREATE_CSV = 7101
    private val CREATE_PDF = 7102
    private val PICK_SCHEMATIC = 7103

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
        getSharedPreferences("jtx_features", MODE_PRIVATE).let { prefs ->
            faultDetector.limits.maxCurrent = prefs.getString("maxA", "5.0")?.toDoubleOrNull() ?: 5.0
            faultDetector.limits.minVoltage = prefs.getString("minV", "3.0")?.toDoubleOrNull() ?: 3.0
            faultDetector.limits.maxVoltage = prefs.getString("maxV", "24.0")?.toDoubleOrNull() ?: 24.0
        }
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

        root.addView(label("ANALISIS & DIAGNOSIS", 14f, 0xFF93C5FD.toInt(), true))
        waveform = WaveformView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 260) }
        root.addView(waveform)
        val graphRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        graphRow.addView(Button(this@MainActivity).apply { text = "Pause / Resume"; setOnClickListener {
            samplePaused = !samplePaused; waveform.paused = samplePaused
            featureStatus.text = if (samplePaused) "Perekaman dijeda" else "Perekaman aktif"
        } })
        graphRow.addView(Button(this@MainActivity).apply { text = "Clear Grafik"; setOnClickListener { waveform.clear(); captured.clear(); featureStatus.text = "Grafik dan buffer dikosongkan" } })
        graphRow.addView(Button(this@MainActivity).apply { text = "Baseline"; setOnClickListener {
            baseline = latestSample
            featureStatus.text = baseline?.let { "Baseline tersimpan: ${fmt(it.voltage, " V")} / ${fmt(it.current, " A")}" } ?: "Belum ada data valid"
        } })
        root.addView(graphRow)
        root.addView(Button(this).apply { text = "Bandingkan dengan Baseline"; setOnClickListener { showComparison() } })
        featureStatus = label("Fault detection: menunggu data • batas awal dapat diubah", 12f, 0xFFFBBF24.toInt())
        featureStatus.gravity = Gravity.START
        root.addView(featureStatus)
        val limitsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun limitInput(hintText: String, initial: String): EditText = EditText(this).apply {
            hint = hintText; setSingleLine(true); setText(initial); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(Color.WHITE); setHintTextColor(0xFF9CA3AF.toInt()); setBackgroundColor(0xFF263449.toInt())
        }
        val maxCurrentInput = limitInput("Max A", "5.0")
        val minVoltageInput = limitInput("Min V", "3.0")
        val maxVoltageInput = limitInput("Max V", "24.0")
        limitsRow.addView(maxCurrentInput, LinearLayout.LayoutParams(0, 48, 1f)); limitsRow.addView(minVoltageInput, LinearLayout.LayoutParams(0, 48, 1f)); limitsRow.addView(maxVoltageInput, LinearLayout.LayoutParams(0, 48, 1f))
        root.addView(limitsRow)
        root.addView(Button(this).apply { text = "Terapkan Batas Alarm"; setOnClickListener {
            val a = maxCurrentInput.text.toString().toDoubleOrNull(); val lo = minVoltageInput.text.toString().toDoubleOrNull(); val hi = maxVoltageInput.text.toString().toDoubleOrNull()
            if (a == null || lo == null || hi == null || a <= 0 || lo < 0 || hi <= lo) featureStatus.text = "Nilai batas tidak valid"
            else { faultDetector.limits.maxCurrent = a; faultDetector.limits.minVoltage = lo; faultDetector.limits.maxVoltage = hi; getSharedPreferences("jtx_features", MODE_PRIVATE).edit().putString("maxA", "$a").putString("minV", "$lo").putString("maxV", "$hi").apply(); featureStatus.text = "Batas alarm tersimpan: ${a} A, ${lo}–${hi} V" }
        } })
        root.addView(label("SKEMATIK OVERLAY • ketuk gambar untuk menandai titik ukur", 13f, 0xFF93C5FD.toInt(), true))
        schematicView = SchematicView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 360); onPinAdded = { n -> featureStatus.text = "Penanda skematik: titik $n ditambahkan" } }
        root.addView(schematicView)
        root.addView(Button(this).apply { text = "Buka Gambar Skematik"; setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "image/*" }
            startActivityForResult(intent, PICK_SCHEMATIC)
        } })
        val reportRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        reportRow.addView(Button(this@MainActivity).apply { text = "Ekspor CSV"; setOnClickListener { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "text/csv"; putExtra(Intent.EXTRA_TITLE, "JTX-A9-measurement.csv") }, CREATE_CSV) } }, LinearLayout.LayoutParams(0, -2, 1f))
        reportRow.addView(Button(this@MainActivity).apply { text = "Laporan PDF"; setOnClickListener { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/pdf"; putExtra(Intent.EXTRA_TITLE, "JTX-A9-report.pdf") }, CREATE_PDF) } }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(reportRow)
        root.addView(label("115200 baud • 8-N-1 • kontrol perangkat tetap memakai protokol yang sudah terkonfirmasi", 10f, 0xFF6B7280.toInt()))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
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
                bigState.text = "VI"
            }
            "dv" -> {
                val v = num(0) ?: return
                voltage.text = fmt(v, " V")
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
        if (prefix == "qc" || prefix == "db") {
            val vNow = voltage.text.toString().substringBefore(" V").toDoubleOrNull()
            val aNow = current.text.toString().substringBefore(" A").toDoubleOrNull()
            val pNow = power.text.toString().substringBefore(" W").toDoubleOrNull()
            if (vNow != null && aNow != null && pNow != null) recordSample(vNow, aNow, pNow)
        }
    }

    private fun recordSample(v: Double, a: Double, w: Double) {
        val sample = MeasurementSample(System.currentTimeMillis(), v, a, w)
        latestSample = sample
        if (!samplePaused) {
            waveform.add(sample)
            captured.addLast(sample)
            while (captured.size > 10000) captured.removeFirst()
        }
        lastFaults = faultDetector.evaluate(sample)
        featureStatus.text = if (lastFaults.isEmpty()) "Normal terhadap batas yang disetel • bukan diagnosis komponen" else "PERINGATAN: " + lastFaults.joinToString(" | ")
    }

    private fun showComparison() {
        val b = baseline; val n = latestSample
        if (b == null || n == null) { featureStatus.text = "Simpan baseline dan tunggu data pengukuran"; return }
        featureStatus.text = "ΔV ${fmt(n.voltage - b.voltage, " V")} • ΔA ${fmt(n.current - b.current, " A")} • ΔW ${fmt(n.power - b.power, " W")}"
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            PICK_SCHEMATIC -> {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                schematicView.setImageURI(uri)
                schematicView.clearPins()
                featureStatus.text = "Skematik dimuat. Ketuk titik pada gambar untuk menambah penanda."
            }
            CREATE_CSV -> try {
                contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(ReportFormat.csv(captured.toList())) }
                featureStatus.text = "CSV berhasil diekspor: ${captured.size} sampel"
            } catch (e: Exception) { featureStatus.text = "Ekspor CSV gagal: ${e.message}" }
            CREATE_PDF -> exportPdf(uri)
        }
    }

    private fun exportPdf(uri: Uri) {
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 12f }
            var y = 42f
            page.canvas.drawText("JTX A9 • LAPORAN PENGUKURAN", 36f, y, paint); y += 24f
            page.canvas.drawText("Dibuat: ${ReportFormat.timestamp(System.currentTimeMillis())}", 36f, y, paint); y += 24f
            page.canvas.drawText("Sampel tersimpan: ${captured.size}", 36f, y, paint); y += 24f
            page.canvas.drawText("Waktu                         Volt (V)       Arus (A)       Daya (W)", 36f, y, paint); y += 18f
            captured.takeLast(35).forEach { sample ->
                if (y > 810f) return@forEach
                page.canvas.drawText("${ReportFormat.timestamp(sample.timeMs)}    ${"%.3f".format(Locale.US, sample.voltage)}       ${"%.3f".format(Locale.US, sample.current)}       ${"%.3f".format(Locale.US, sample.power)}", 36f, y, paint); y += 17f
            }
            y = minOf(y + 16f, 825f)
            page.canvas.drawText("Peringatan adalah indikator ambang, bukan diagnosis kerusakan komponen.", 36f, y, paint)
            doc.finishPage(page)
            contentResolver.openOutputStream(uri)?.use { doc.writeTo(it) }
            featureStatus.text = "Laporan PDF berhasil dibuat"
        } catch (e: Exception) { featureStatus.text = "PDF gagal dibuat: ${e.message}" }
        finally { doc.close() }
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
