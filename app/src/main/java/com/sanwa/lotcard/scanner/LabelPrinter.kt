package com.sanwa.lotcard.scanner

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

/**
 * CETAK QR ke printer thermal Bluetooth 58 mm (Iware MP-581RL = Rongta
 * RPP02N: ESC/POS, 203 dpi = 8 titik/mm, lebar cetak 48 mm = 384 titik).
 *
 * Kartu digambar SAMA dengan halaman web "Print Card" (label 30 × 20 mm):
 *   [No. IPCS besar] [kode proses + tanggal] [QR stage, diputar 90°] [produk + line]  (teks diputar -90°)
 * lalu dikirim sebagai gambar:
 *  - TSPL (mode label — sama dengan setting RawBT "TSPL" yang dipakai di
 *    web; default), perintah SIZE/GAP/CLS/BITMAP/PRINT; atau
 *  - ESC/POS raster (GS v 0) untuk printer mode struk.
 * Tanpa driver/aplikasi lain (tidak perlu RawBT).
 */
object LabelRenderer {
    const val DOTS_PER_MM = 8
    const val CARD_W = 30 * DOTS_PER_MM // 240
    const val CARD_H = 20 * DOTS_PER_MM // 160
    const val PRINT_WIDTH = 384         // 48 mm

    /** Gambar 1 kartu 30 × 20 mm (240 × 160 titik), hitam-putih. */
    fun renderCard(card: JSONObject): Bitmap {
        val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = false
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 11f
            textAlign = Paint.Align.CENTER
        }

        // Tata letak (titik, 8/mm) mengikuti print-card.blade.php (9 Des 2026):
        //   [No. IPCS 3,2 mm] 0,5 [kode proses + tanggal 3,7 mm] 0,5 [QR 15 mm] 1 [produk + line 2,6 mm]
        // Semua teks diputar -90°: saat kartu dibaca tegak, No. IPCS paling atas.
        val qrSize = 15 * DOTS_PER_MM // 120
        val left = 14
        val ipcsCx = left + 12.5f
        val stageCx = left + 25 + 4 + 15f
        val qrX = left + 25 + 4 + 30 + 4
        val qrY = (CARD_H - qrSize) / 2
        val prodCx = qrX + qrSize + 8 + 10.5f
        val cy = CARD_H / 2f

        // Paling kiri: No. IPCS besar (server lama tanpa "lot_id" → dilewati).
        val lotId = card.optString("lot_id")
        if (lotId.isNotBlank()) {
            val big = Paint(paint).apply { textSize = 23f }
            drawRotatedLines(c, big, listOf(lotId), ipcsCx, cy)
        }

        // Kode proses + tanggal (diputar -90°, dibaca dari bawah ke atas).
        drawRotatedLines(c, paint, listOf(card.optString("stage_code"), card.optString("date")), stageCx, cy)

        // Tengah: QR dari server (PNG yang sama dengan web), diputar 90°.
        val b64 = card.optString("qr_png")
        if (b64.isNotEmpty()) {
            val raw = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let { qr ->
                val m = Matrix()
                m.postRotate(90f)
                val rotated = Bitmap.createBitmap(qr, 0, 0, qr.width, qr.height, m, true)
                val scaled = Bitmap.createScaledBitmap(rotated, qrSize, qrSize, true)
                c.drawBitmap(scaled, qrX.toFloat(), qrY.toFloat(), null)
            }
        }

        // Kanan: nama produk + line ("MANUAL" untuk proses Manual), diputar -90°.
        // Server lama tanpa "line": baris mesin hanya untuk stage Auto.
        val lines = mutableListOf(card.optString("product"))
        val line = if (card.has("line")) card.optString("line") else if (!card.isNull("machine")) card.optString("machine") else ""
        if (line.isNotBlank()) lines += line
        drawRotatedLines(c, paint, lines, prodCx, cy)

        return threshold(bmp)
    }

    /** Kartu uji kalibrasi: bingkai 30 × 20 mm + tanda tengah. */
    fun renderTestCard(): Bitmap {
        val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2f; isAntiAlias = false }
        c.drawRect(1f, 1f, CARD_W - 2f, CARD_H - 2f, p)
        c.drawLine(CARD_W / 2f, 10f, CARD_W / 2f, CARD_H - 10f, p)
        c.drawLine(10f, CARD_H / 2f, CARD_W - 10f, CARD_H / 2f, p)
        val t = Paint().apply {
            color = Color.BLACK; textSize = 16f; isAntiAlias = false; textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        c.drawText("TES 30x20", CARD_W / 2f, CARD_H / 2f - 8f, t)
        return threshold(bmp)
    }

    private fun drawRotatedLines(c: Canvas, paint: Paint, lines: List<String>, cx: Float, cy: Float) {
        val lh = paint.textSize * 1.3f
        c.save()
        c.rotate(-90f, cx, cy)
        val top = cy - lh * lines.size / 2f
        lines.forEachIndexed { i, s ->
            c.drawText(s, cx, top + lh * (i + 1) - lh * 0.25f, paint)
        }
        c.restore()
    }

    private fun threshold(src: Bitmap): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val w = out.width
        val h = out.height
        val px = IntArray(w * h)
        out.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            val a = (p ushr 24) and 0xff
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            val dark = a > 0 && lum < 150
            px[i] = if (dark) Color.BLACK else Color.WHITE
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /** Lebar area cetak dalam titik (kelipatan 8, minimal selebar kartu 30 mm, maksimal 104 mm). */
    fun widthDots(widthMm: Float): Int {
        val d = (widthMm * DOTS_PER_MM).roundToInt().coerceIn(CARD_W, 104 * DOTS_PER_MM)
        return (d + 7) / 8 * 8
    }

    /** Gambar selebar area cetak ([widthMm], default 48 mm = 384 titik) dengan kartu digeser [offsetMm] dari kiri. Bit 1 = hitam. */
    private fun rasterRows(card: Bitmap, offsetMm: Float, widthMm: Float): Pair<ByteArray, Int> {
        val printWidth = widthDots(widthMm)
        val offset = (offsetMm * DOTS_PER_MM).roundToInt().coerceIn(0, printWidth - card.width)
        val widthBytes = printWidth / 8
        val height = card.height
        val raster = ByteArray(widthBytes * height)
        val px = IntArray(card.width * height)
        card.getPixels(px, 0, card.width, 0, 0, card.width, height)
        for (y in 0 until height) {
            for (x in 0 until card.width) {
                if (px[y * card.width + x] == Color.BLACK) {
                    val gx = x + offset
                    raster[y * widthBytes + gx / 8] = (raster[y * widthBytes + gx / 8].toInt() or (0x80 ushr (gx % 8))).toByte()
                }
            }
        }
        return raster to widthBytes
    }

    /**
     * Perintah TSPL (printer label). Seperti RawBT: area selebar kepala cetak
     * (48 mm) dengan kartu 30 × 20 mm digeser [offsetMm] dari kiri, tinggi
     * label 20 mm + [gapMm]. BITMAP TSPL: bit 0 = hitam (dibalik bila [invert]).
     */
    fun tspl(card: Bitmap, offsetMm: Float, topMm: Float, gapMm: Float, copies: Int, invert: Boolean, rotate180: Boolean,
             widthMm: Float = PRINT_WIDTH / DOTS_PER_MM.toFloat()): ByteArray {
        val (raster, widthBytes) = rasterRows(card, offsetMm, widthMm)
        val data = ByteArray(raster.size) { i -> if (invert) raster[i] else raster[i].toInt().inv().toByte() }
        val top = (topMm * DOTS_PER_MM).roundToInt().coerceIn(0, 80)
        val out = ByteArrayOutputStream()
        fun cmd(s: String) = out.write((s + "\r\n").toByteArray(Charsets.US_ASCII))
        val sizeMm = String.format(java.util.Locale.US, "%.1f", widthBytes * 8f / DOTS_PER_MM).removeSuffix(".0")
        cmd("SIZE $sizeMm mm,${CARD_H / DOTS_PER_MM} mm")
        cmd("GAP ${String.format(java.util.Locale.US, "%.1f", gapMm)} mm,0 mm")
        cmd("DIRECTION ${if (rotate180) 1 else 0}")
        cmd("REFERENCE 0,0")
        cmd("CLS")
        out.write("BITMAP 0,$top,$widthBytes,${card.height},0,".toByteArray(Charsets.US_ASCII))
        out.write(data)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
        cmd("PRINT 1,${copies.coerceIn(1, 50)}")
        return out.toByteArray()
    }

    /** Perintah ESC/POS untuk 1 kartu (beberapa salinan). */
    fun escPos(card: Bitmap, offsetMm: Float, topMm: Float, gapMm: Float, useGsFf: Boolean, copies: Int,
               widthMm: Float = PRINT_WIDTH / DOTS_PER_MM.toFloat()): ByteArray {
        val top = (topMm * DOTS_PER_MM).roundToInt().coerceIn(0, 80)
        val (raster, widthBytes) = rasterRows(card, offsetMm, widthMm)
        val height = card.height
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x1B, 0x40)) // ESC @ — inisialisasi
        repeat(copies.coerceIn(1, 50)) {
            if (top > 0) out.write(byteArrayOf(0x1B, 0x4A, top.toByte())) // ESC J n — maju n titik
            // GS v 0 m xL xH yL yH d1..dk — gambar raster
            out.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00,
                (widthBytes and 0xff).toByte(), ((widthBytes shr 8) and 0xff).toByte(),
                (height and 0xff).toByte(), ((height shr 8) and 0xff).toByte()))
            out.write(raster)
            if (useGsFf) {
                out.write(byteArrayOf(0x1D, 0x0C)) // GS FF — maju ke awal label berikutnya
            } else {
                var gap = (gapMm * DOTS_PER_MM).roundToInt().coerceIn(0, 400)
                while (gap > 0) {
                    val n = gap.coerceAtMost(255)
                    out.write(byteArrayOf(0x1B, 0x4A, n.toByte()))
                    gap -= n
                }
            }
        }
        return out.toByteArray()
    }
}

/** Koneksi Bluetooth klasik (SPP) ke printer yang sudah di-pair di Android. */
object BluetoothPrinter {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<BluetoothDevice> =
        adapter(context)?.bondedDevices?.sortedBy { it.name ?: it.address } ?: emptyList()

    /** Kirim data ke printer. Mengembalikan null bila berhasil, atau pesan error. */
    @SuppressLint("MissingPermission")
    suspend fun send(context: Context, address: String, data: ByteArray): String? = withContext(Dispatchers.IO) {
        val ad = adapter(context) ?: return@withContext "HP ini tidak punya Bluetooth."
        if (!ad.isEnabled) return@withContext "Bluetooth HP belum dinyalakan."
        val device = try { ad.getRemoteDevice(address) } catch (e: IllegalArgumentException) { null }
            ?: return@withContext "Printer belum dipilih."
        try { ad.cancelDiscovery() } catch (_: Exception) {}
        var socket: BluetoothSocket? = null
        try {
            val secure = device.createRfcommSocketToServiceRecord(SPP)
            socket = secure
            try {
                secure.connect()
            } catch (first: IOException) {
                try { secure.close() } catch (_: IOException) {}
                val insecure = device.createInsecureRfcommSocketToServiceRecord(SPP)
                socket = insecure
                insecure.connect()
            }
            val os = socket!!.outputStream
            // Dikirim per potongan kecil — printer murah mudah kelebihan data.
            var i = 0
            while (i < data.size) {
                val n = minOf(512, data.size - i)
                os.write(data, i, n)
                os.flush()
                i += n
                Thread.sleep(30)
            }
            // Beri waktu printer mencetak sebelum koneksi ditutup.
            Thread.sleep(800L + data.size / 20)
            null
        } catch (e: IOException) {
            "Tidak bisa tersambung ke printer ${device.name ?: address}. Pastikan printer menyala, sudah di-pair, dan tidak sedang dipakai HP lain. (${e.message})"
        } catch (e: SecurityException) {
            "Izin Bluetooth belum diberikan."
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }
}

/**
 * Printer WiFi/LAN (26 Nov 2026) — mis. HPRT XT300 dengan modul WiFi/Ethernet.
 * Data TSPL/ESC-POS yang sama dikirim mentah lewat TCP (port 9100 = "RAW").
 * Tablet & printer harus satu jaringan (atau jaringannya saling terhubung).
 */
object NetworkPrinter {
    /** Kirim data ke printer. Mengembalikan null bila berhasil, atau pesan error. */
    suspend fun send(host: String, port: Int, data: ByteArray): String? = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext "Alamat IP printer belum diisi."
        val socket = java.net.Socket()
        try {
            socket.connect(java.net.InetSocketAddress(host, port), 5000)
            socket.soTimeout = 10000
            val os = socket.getOutputStream()
            var i = 0
            while (i < data.size) {
                val n = minOf(4096, data.size - i)
                os.write(data, i, n)
                i += n
            }
            os.flush()
            Thread.sleep(500) // beri waktu printer menerima sebelum koneksi ditutup
            null
        } catch (e: java.net.SocketTimeoutException) {
            "Printer $host:$port tidak menjawab (waktu habis). Pastikan printer menyala, IP-nya benar, dan tablet satu jaringan dengan printer."
        } catch (e: java.net.UnknownHostException) {
            "Alamat printer \"$host\" tidak dikenal. Periksa penulisan IP."
        } catch (e: java.net.ConnectException) {
            "Tidak bisa tersambung ke printer $host:$port. Pastikan printer menyala, IP & port benar (biasanya 9100), dan tablet satu jaringan dengan printer. (${e.message})"
        } catch (e: IOException) {
            "Gagal mengirim ke printer $host:$port. (${e.message})"
        } catch (e: IllegalArgumentException) {
            "Port printer tidak valid."
        } finally {
            try { socket.close() } catch (_: IOException) {}
        }
    }
}
