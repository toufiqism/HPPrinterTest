package com.tofiq.hpprintertest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import com.hp.jipp.encoding.IppInputStream
import com.hp.jipp.encoding.IppOutputStream
import com.hp.jipp.encoding.IppPacket
import com.hp.jipp.model.Types
import com.hp.jipp.pdl.ColorSpace
import com.hp.jipp.pdl.OutputSettings
import com.hp.jipp.pdl.RenderableDocument
import com.hp.jipp.pdl.RenderablePage
import com.hp.jipp.pdl.pwg.PwgSettings
import com.hp.jipp.pdl.pwg.PwgWriter
import com.hp.jipp.trans.IppClientTransport
import com.hp.jipp.trans.IppPacketData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Helper that sends a print job directly to the HP printer via IPP.
 *
 * Printer details (from status report screenshot):
 *   Model : HP DesignJet Smart Tank T858
 *   IP    : 10.50.102.165
 *   Host  : HP137FE41
 *   URL   : https://10.50.102.165
 */
object IppPrintHelper {

    private const val TAG = "IppPrintHelper"

    private const val PRINTER_IP = "10.50.102.165"
    private const val DPI = 300

    // ── Paper sizes ─────────────────────────────────────────────────────
    enum class IppMediaSize(
        val ippValue: String,
        val displayName: String,
        val widthInches: Double,
        val heightInches: Double
    ) {
        ISO_A4("iso_a4_210x297mm",  "A4",          8.27,  11.69),
        ISO_A3("iso_a3_297x420mm",  "A3",         11.69,  16.54),
        NA_LETTER("na_letter_8.5x11in", "Letter",   8.5,   11.0),
        NA_LEGAL("na_legal_8.5x14in",   "Legal",    8.5,   14.0);

        val widthPx: Int  get() = (widthInches * DPI).toInt()
        val heightPx: Int get() = (heightInches * DPI).toInt()
    }

    // Endpoints to try in order
    private data class Endpoint(val scheme: String, val port: Int, val path: String) {
        val uri: URI get() = URI.create("$scheme://$PRINTER_IP:$port$path")
        override fun toString() = "$scheme://$PRINTER_IP:$port$path"
    }

    private val ENDPOINTS = listOf(
        Endpoint("ipp", 631, "/ipp/print"),
        Endpoint("ipps", 443, "/ipp/print"),
        Endpoint("ipp", 631, "/ipp"),
        Endpoint("ipp", 80, "/ipp/print"),
    )

    // ── public API ──────────────────────────────────────────────────────

    suspend fun printText(
        context: Context,
        text: String,
        mediaSize: IppMediaSize = IppMediaSize.ISO_A4
    ): String = withContext(Dispatchers.IO) {
        try {
            // Step 1: Port scan to find which endpoint is reachable
            Log.d(TAG, "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            Log.d(TAG, "Starting IPP print job")
            Log.d(TAG, "Printer IP: $PRINTER_IP")

            val reachableEndpoint = findReachableEndpoint()
            if (reachableEndpoint == null) {
                return@withContext "❌ Cannot reach printer at $PRINTER_IP on any port (631, 443, 80). Check Wi-Fi."
            }

            Log.d(TAG, "✓ Using endpoint: $reachableEndpoint")

            // Step 2: Render content to PWG Raster
            Log.d(TAG, "Media size: ${mediaSize.displayName} (${mediaSize.ippValue}) → ${mediaSize.widthPx}x${mediaSize.heightPx}px")
            val pwgBytes = createPwgRaster(text, mediaSize)
            Log.d(TAG, "PWG Raster generated: ${pwgBytes.size} bytes (${pwgBytes.size / 1024} KB)")

            // Step 3: Build IPP Print-Job request
            val printerUri = reachableEndpoint.uri
            Log.d(TAG, "Building Print-Job request for URI: $printerUri")

            val request = IppPacket.printJob(printerUri)
                .putOperationAttributes(
                    Types.requestingUserName.of("HPPrinterTest"),
                    Types.jobName.of("IPP Test Page"),
                    Types.documentFormat.of("image/pwg-raster")
                )
                .putJobAttributes(
                    Types.media.of(mediaSize.ippValue)
                )
                .build()

            Log.d(TAG, "Request packet: code=0x${String.format("%04X", request.code)}, " +
                    "requestId=${request.requestId}, groups=${request.attributeGroups.size}")
            request.attributeGroups.forEach { group ->
                Log.d(TAG, "  Group [${group.tag}]:")
                group.forEach { attr ->
                    Log.d(TAG, "    ${attr.name} = ${attr}")
                }
            }

            // Step 4: Send to printer
            Log.d(TAG, "Sending ${pwgBytes.size} bytes to $reachableEndpoint…")
            val requestData = IppPacketData(request, ByteArrayInputStream(pwgBytes))
            val response = sendData(reachableEndpoint, requestData)

            // Step 5: Parse response
            val statusCode = response.packet.code
            Log.d(TAG, "Response status: 0x${String.format("%04X", statusCode)}")
            response.packet.attributeGroups.forEach { group ->
                Log.d(TAG, "  Response Group [${group.tag}]:")
                group.forEach { attr ->
                    Log.d(TAG, "    ${attr.name} = ${attr}")
                }
            }

            if (statusCode in 0x0000..0x00FF) {
                "✅ Job sent successfully! (0x${String.format("%04X", statusCode)}) via $reachableEndpoint"
            } else {
                "⚠️ Printer status 0x${String.format("%04X", statusCode)} — check Logcat tag '$TAG'"
            }
        } catch (e: Exception) {
            Log.e(TAG, "IPP print failed", e)
            "❌ IPP error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // ── network helpers ─────────────────────────────────────────────────

    /**
     * Tries to TCP-connect to each endpoint to find a reachable one.
     */
    private fun findReachableEndpoint(): Endpoint? {
        for (ep in ENDPOINTS) {
            Log.d(TAG, "Probing $PRINTER_IP:${ep.port} (${ep.scheme})…")
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(PRINTER_IP, ep.port), 3_000)
                }
                Log.d(TAG, "  ✓ Port ${ep.port} is OPEN")
                return ep
            } catch (e: Exception) {
                Log.d(TAG, "  ✗ Port ${ep.port} failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return null
    }

    /**
     * Sends IPP data to the given endpoint, handling both HTTP and HTTPS.
     */
    private fun sendData(endpoint: Endpoint, request: IppPacketData): IppPacketData {
        val isHttps = endpoint.port == 443 || endpoint.scheme == "ipps"
        val protocol = if (isHttps) "https" else "http"
        val url = URL("$protocol://$PRINTER_IP:${endpoint.port}${endpoint.path}")

        Log.d(TAG, "HTTP ${if (isHttps) "HTTPS" else "HTTP"} POST → $url")

        val connection = if (isHttps) {
            // Self-signed cert: trust all (printer uses self-signed SSL)
            val trustAll = arrayOf(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
            })
            val sslContext = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }

            (url.openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslContext.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/ipp")
                connectTimeout = 15_000
                readTimeout = 60_000
            }
        } else {
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/ipp")
                connectTimeout = 15_000
                readTimeout = 60_000
            }
        }

        try {
            // Write request
            connection.outputStream.use { out ->
                IppOutputStream(out).write(request.packet)
                request.data?.use { input ->
                    val copied = input.copyTo(out)
                    Log.d(TAG, "Wrote $copied document bytes to output stream")
                }
                out.flush()
            }

            val responseCode = connection.responseCode
            Log.d(TAG, "HTTP response code: $responseCode")

            // Read response
            val inputStream = if (responseCode in 200..299) {
                connection.inputStream
            } else {
                Log.e(TAG, "HTTP error body: ${connection.errorStream?.bufferedReader()?.readText()}")
                connection.inputStream // still try to parse IPP
            }

            val responsePacket = inputStream.use { input ->
                IppInputStream(input).readPacket()
            }
            return IppPacketData(responsePacket)
        } finally {
            connection.disconnect()
        }
    }

    // ── PWG Raster rendering ────────────────────────────────────────────

    private fun createPwgRaster(text: String, mediaSize: IppMediaSize): ByteArray {
        val w = mediaSize.widthPx
        val h = mediaSize.heightPx
        val bitmap = renderTextBitmap(text, w, h)
        Log.d(TAG, "Bitmap rendered: ${bitmap.width}x${bitmap.height}")

        val page = object : RenderablePage(w, h) {
            override fun render(yOffset: Int, swathHeight: Int, colorSpace: ColorSpace, byteArray: ByteArray) {
                byteArray.fill(0xFF.toByte())
                val endY = minOf(yOffset + swathHeight, bitmap.height)
                for (y in yOffset until endY) {
                    for (x in 0 until bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        val rowOffset = (y - yOffset) * bitmap.width * 3
                        val idx = rowOffset + x * 3
                        if (idx + 2 < byteArray.size) {
                            byteArray[idx] = ((pixel shr 16) and 0xFF).toByte()
                            byteArray[idx + 1] = ((pixel shr 8) and 0xFF).toByte()
                            byteArray[idx + 2] = (pixel and 0xFF).toByte()
                        }
                    }
                }
            }
        }

        val doc = object : RenderableDocument() {
            override val dpi: Int get() = DPI
            override fun iterator(): Iterator<RenderablePage> = listOf(page).iterator()
        }

        val pwgSettings = PwgSettings(output = OutputSettings(colorSpace = ColorSpace.Rgb))
        val baos = ByteArrayOutputStream()
        PwgWriter(baos, pwgSettings).use { writer ->
            writer.write(doc)
        }

        bitmap.recycle()
        Log.d(TAG, "PWG Raster encoding complete: ${baos.size()} bytes")
        return baos.toByteArray()
    }

    private fun renderTextBitmap(text: String, widthPx: Int, heightPx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val paint = Paint().apply {
            textSize = 48f
            isAntiAlias = true
            color = Color.BLACK
        }

        val lines = text.split("\n")
        var y = 200f
        for (line in lines) {
            canvas.drawText(line, 200f, y, paint)
            y += 72f
        }
        return bitmap
    }
}
