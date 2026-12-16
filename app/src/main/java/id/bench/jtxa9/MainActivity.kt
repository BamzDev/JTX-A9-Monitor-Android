package id.bench.jtxa9

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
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
import kotlin.concurrent.thread

class MainActivity : Activity() {
    companion object { const val VID = 0x1A86; const val PID = 0x7522; const val ACTION_USB_PERMISSION = "id.bench.jtxa9.USB_PERMISSION" }
    private lateinit var usbManager: UsbManager
    private var port: UsbSerialPort? = null
    private var readThread: Thread? = null
    private val running = AtomicBoolean(false)
    private lateinit var status: TextView
    private lateinit var bigState: TextView
    private lateinit var voltage: TextView
    private lateinit var current: TextView
    private lateinit var power: TextView
    private lateinit var capacity: TextView
    private lateinit var energy: TextView
    private lateinit var elapsed: TextView
    private lateinit var raw: TextView
    private lateinit var connect: Button
    private lateinit var modeSpinner: Spinner
    private val modes = listOf("VI", "Power", "Volt", "Diode")
    private val modeCodes = mapOf("VI" to "C", "Power" to "B", "Volt" to "V", "Diode" to "D")
    private var activeMode = "VI"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_USB_PERMISSION) {
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) openDevice(device)
                else setStatus("Izin USB ditolak")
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
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 18, 18, 18); setBackgroundColor(0xFF101827.toInt()) }
        fun label(text: String, size: Float, color: Int = 0xFFE5E7EB.toInt(), bold: Boolean = false): TextView = TextView(this).apply { this.text=text; textSize=size; setTextColor(color); if (bold) setTypeface(null, 1); gravity=Gravity.CENTER }
        root.addView(label("JTX A9  •  USB OTG MONITOR", 19f, 0xFFFFFFFF.toInt(), true))
        status = label("Menunggu perangkat", 12f, 0xFF9CA3AF.toInt()); root.addView(status)
        bigState = label("—", 34f, 0xFF22C55E.toInt(), true); root.addView(bigState)
        val grid = GridLayout(this).apply { columnCount=2; rowCount=3; useDefaultMargins=true }
        fun tile(caption: String, initial: String): TextView {
            val box = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(8,14,8,14); setBackgroundColor(0xFF1F2937.toInt()) }
            box.addView(label(caption, 12f, 0xFF9CA3AF.toInt(), true))
            val value = label(initial, 27f, 0xFFFFFFFF.toInt(), true); box.addView(value)
            val p = GridLayout.LayoutParams().apply { width=0; height=GridLayout.LayoutParams.WRAP_CONTENT; columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f); setMargins(4,4,4,4) }
            grid.addView(box,p); return value
        }
        voltage=tile("VOLTAGE", "— V"); current=tile("CURRENT", "— A"); power=tile("POWER", "— W"); capacity=tile("CAPACITY", "— mAh"); energy=tile("ENERGY", "— mWh"); elapsed=tile("TIME", "—")
        root.addView(grid)
        val controls = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER; setPadding(0,12,0,8) }
        connect = Button(this).apply { text="Hubungkan USB"; setOnClickListener { findAndConnect() } }; controls.addView(connect)
        modeSpinner = Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, modes); onItemSelectedListener=object: AdapterView.OnItemSelectedListener { override fun onNothingSelected(p:AdapterView<*>?){}; override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){ val m=modes[position]; if (m!=activeMode && port!=null) { activeMode=m; send("set${modeCodes[m]}\r\n") } } } }
        controls.addView(modeSpinner); root.addView(controls)
        raw=label("Menunggu data serial…", 11f, 0xFF9CA3AF.toInt()); root.addView(raw)
        val note=label("Prototipe • baud 115200, 8-N-1 • data mentah ditampilkan untuk verifikasi", 10f, 0xFF6B7280.toInt()); root.addView(note)
        setContentView(root)
    }

    private fun findAndConnect() {
        val table = ProbeTable().apply { addProduct(VID, PID, Ch34xSerialDriver::class.java) }
        val prober = UsbSerialProber(table)
        val drivers = prober.findAllDrivers(usbManager)
        val driver = drivers.firstOrNull { it.device.vendorId == VID && it.device.productId == PID }
        if (driver == null) { setStatus("JTX A9 belum ditemukan (VID 1A86 / PID 7522). Periksa OTG dan kabel data."); return }
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            usbManager.requestPermission(device, pi)
        } else openDevice(device)
    }

    private fun openDevice(device: UsbDevice) {
        try {
            val driver = UsbSerialProber(ProbeTable().apply { addProduct(VID, PID, Ch34xSerialDriver::class.java) }).probeDevice(device)
                ?: throw IOException("Driver CH34x tidak cocok")
            val connection = usbManager.openDevice(device) ?: throw IOException("Gagal membuka USB")
            val p = driver.ports.firstOrNull() ?: throw IOException("Port serial tidak tersedia")
            p.open(connection)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            p.dtr = true; p.rts = true
            port = p; connect.text="Putuskan"; connect.setOnClickListener { disconnect() }
            setStatus("Terhubung • CH340 • 115200 8-N-1")
            startReader(p)
        } catch (e: Exception) { setStatus("Gagal: ${e.message}") }
    }

    private fun startReader(p: UsbSerialPort) {
        running.set(true)
        readThread = thread(name="JTX-serial-reader") {
            val buffer=ByteArray(256); val line=StringBuilder()
            while (running.get()) {
                try {
                    val n=p.read(buffer, 1000)
                    for (i in 0 until n) {
                        val c=buffer[i].toInt() and 0xff
                        if (c==10) { val s=line.toString().trim(); line.setLength(0); if (s.isNotEmpty()) runOnUiThread { parseLine(s) } }
                        else if (c!=13 && line.length<256) line.append(c.toChar())
                        else if (line.length>=256) line.setLength(0)
                    }
                } catch (e: Exception) { if (running.get()) runOnUiThread { setStatus("USB read error: ${e.message}") }; break }
            }
        }
    }

    private fun parseLine(line: String) {
        raw.text="RX: $line"
        val match=Regex("^(dv|zd|qc|db)'([0-9+\\-\\.eE: ]+)$").matchEntire(line) ?: return
        val prefix=match.groupValues[1]; val t=match.groupValues[2].trim().split(Regex("\\s+"))
        fun num(i:Int): Double? = t.getOrNull(i)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        when(prefix) {
            "qc" -> { val a=num(0) ?: return; val v=num(1) ?: return; current.text=fmt(a," A"); voltage.text=fmt(v," V"); power.text=fmt(a*v," W"); bigState.text="VI"; activeMode="VI" }
            "dv" -> { val v=num(0) ?: return; voltage.text=fmt(v," V"); bigState.text="VOLT"; activeMode="Volt" }
            "db" -> {
                if (t.size !in listOf(3,4,6)) return
                val a=num(0) ?: return; val v=num(1) ?: return
                val w=if(t.size==6) num(2) ?: return else v*a
                val mah=num(if(t.size==6)3 else 2) ?: return
                val mwh=if(t.size>=4) num(if(t.size==6)4 else 3) else null
                current.text=fmt(a," A"); voltage.text=fmt(v," V"); power.text=fmt(w," W"); capacity.text=fmt(mah," mAh"); if(mwh!=null) energy.text=fmt(mwh," mWh")
                if(t.size==6) elapsed.text=t[5]; bigState.text="POWER"; activeMode="Power"
            }
            "zd" -> { val x=num(0) ?: return; bigState.text="DIODE"; voltage.text=fmt(x," V"); activeMode="Diode" }
        }
    }

    private fun fmt(v:Double, unit:String)=String.format(Locale.US,"%.3f%s",v,unit)
    private fun send(s:String) { try { port?.write(s.toByteArray(Charsets.US_ASCII),1000) } catch(e:Exception){setStatus("Gagal kirim perintah: ${e.message}")} }
    private fun disconnect() { running.set(false); try { port?.close() } catch (_:Exception){}; port=null; connect.text="Hubungkan USB"; connect.setOnClickListener{findAndConnect()}; setStatus("Terputus") }
    private fun setStatus(s:String) { if (::status.isInitialized) status.text=s }
    override fun onDestroy() { disconnect(); try { unregisterReceiver(permissionReceiver) } catch (_:Exception){}; super.onDestroy() }
}
