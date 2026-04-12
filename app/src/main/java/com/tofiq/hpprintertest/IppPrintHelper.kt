package com.tofiq.hpprintertest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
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
import java.io.File
import java.io.FileOutputStream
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

    private var PRINTER_IP = "10.50.102.235"
    private const val DPI = 300

    /**
     * Updates the printer IP address dynamically
     */
    fun updatePrinterIp(newIp: String) {
        PRINTER_IP = newIp
        Log.d(TAG, "Printer IP updated to: $PRINTER_IP")
    }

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

        fun getWidthPx(isLandscape: Boolean): Int = 
            if (isLandscape) (heightInches * DPI).toInt() else (widthInches * DPI).toInt()
        
        fun getHeightPx(isLandscape: Boolean): Int = 
            if (isLandscape) (widthInches * DPI).toInt() else (heightInches * DPI).toInt()
    }

    enum class Orientation(val displayName: String) {
        PORTRAIT("Portrait"),
        LANDSCAPE("Landscape")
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
        mediaSize: IppMediaSize = IppMediaSize.ISO_A4,
        orientation: Orientation = Orientation.PORTRAIT
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            Log.d(TAG, "Starting IPP print job (text)")
            Log.d(TAG, "Printer IP: $PRINTER_IP")

            val reachableEndpoint = findReachableEndpoint()
                ?: return@withContext "❌ Cannot reach printer at $PRINTER_IP on any port (631, 443, 80). Check Wi-Fi."

            Log.d(TAG, "✓ Using endpoint: $reachableEndpoint")

            val isLandscape = orientation == Orientation.LANDSCAPE
            val w = mediaSize.getWidthPx(isLandscape)
            val h = mediaSize.getHeightPx(isLandscape)
            Log.d(TAG, "Media size: ${mediaSize.displayName} (${mediaSize.ippValue}) ${orientation.displayName} → ${w}x${h}px")
            val pwgBytes = createPwgRaster(text, w, h)
            Log.d(TAG, "PWG Raster generated: ${pwgBytes.size} bytes (${pwgBytes.size / 1024} KB)")

            sendPwgPrintJob(
                endpoint = reachableEndpoint,
                pwgBytes = pwgBytes,
                jobName = "IPP Test Page",
                mediaSize = mediaSize,
                orientation = orientation
            )
        } catch (e: Exception) {
            Log.e(TAG, "IPP print failed", e)
            "❌ IPP error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /**
     * Picks a PDF from storage (via content URI), renders it to PWG Raster,
     * and sends it to the printer via IPP.
     */
    suspend fun printPdf(
        context: Context,
        pdfUri: Uri,
        mediaSize: IppMediaSize = IppMediaSize.ISO_A4,
        orientation: Orientation = Orientation.PORTRAIT
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            Log.d(TAG, "Starting IPP print job (PDF)")
            Log.d(TAG, "Printer IP: $PRINTER_IP")
            Log.d(TAG, "PDF URI: $pdfUri")

            val reachableEndpoint = findReachableEndpoint()
                ?: return@withContext "❌ Cannot reach printer at $PRINTER_IP on any port (631, 443, 80). Check Wi-Fi."

            Log.d(TAG, "✓ Using endpoint: $reachableEndpoint")

            // Copy content:// URI to a temp file so PdfRenderer can use a SeekableFileDescriptor
            val tempFile = File(context.cacheDir, "print_temp.pdf")
            context.contentResolver.openInputStream(pdfUri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext "❌ Could not read the selected PDF file."

            Log.d(TAG, "Temp PDF: ${tempFile.length()} bytes")

            // Render PDF pages to PWG Raster
            val isLandscape = orientation == Orientation.LANDSCAPE
            val pwgBytes = renderPdfToPwg(tempFile, mediaSize, isLandscape)
            Log.d(TAG, "PWG Raster from PDF: ${pwgBytes.size} bytes (${pwgBytes.size / 1024} KB)")

            // Clean up temp file
            tempFile.delete()

            sendPwgPrintJob(
                endpoint = reachableEndpoint,
                pwgBytes = pwgBytes,
                jobName = "PDF Print Job",
                mediaSize = mediaSize,
                orientation = orientation
            )
        } catch (e: Exception) {
            Log.e(TAG, "IPP PDF print failed", e)
            "❌ IPP error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /**
     * Picks an image from storage (via content URI), renders it to PWG Raster,
     * and sends it to the printer via IPP.
     */
    suspend fun printImage(
        context: Context,
        imageUri: Uri,
        mediaSize: IppMediaSize = IppMediaSize.ISO_A4,
        orientation: Orientation = Orientation.PORTRAIT
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            Log.d(TAG, "Starting IPP print job (Image)")
            Log.d(TAG, "Printer IP: $PRINTER_IP")
            Log.d(TAG, "Image URI: $imageUri")

            val reachableEndpoint = findReachableEndpoint()
                ?: return@withContext "❌ Cannot reach printer at $PRINTER_IP on any port (631, 443, 80). Check Wi-Fi."

            Log.d(TAG, "✓ Using endpoint: $reachableEndpoint")

            // Load image from URI
            val bitmap = context.contentResolver.openInputStream(imageUri)?.use { input ->
                android.graphics.BitmapFactory.decodeStream(input)
            } ?: return@withContext "❌ Could not read the selected image file."

            Log.d(TAG, "Image loaded: ${bitmap.width}x${bitmap.height}px")

            // Scale image to fit paper size while maintaining aspect ratio
            val isLandscape = orientation == Orientation.LANDSCAPE
            val scaledBitmap = scaleImageToFit(bitmap, mediaSize, isLandscape)
            bitmap.recycle()

            Log.d(TAG, "Image scaled to: ${scaledBitmap.width}x${scaledBitmap.height}px")

            // Convert to PWG Raster
            val pages = listOf(bitmapToRenderablePage(scaledBitmap, scaledBitmap.width, scaledBitmap.height))
            val pwgBytes = pagesToPwg(pages)
            scaledBitmap.recycle()

            Log.d(TAG, "PWG Raster from Image: ${pwgBytes.size} bytes (${pwgBytes.size / 1024} KB)")

            sendPwgPrintJob(
                endpoint = reachableEndpoint,
                pwgBytes = pwgBytes,
                jobName = "Image Print Job",
                mediaSize = mediaSize,
                orientation = orientation
            )
        } catch (e: Exception) {
            Log.e(TAG, "IPP Image print failed", e)
            "❌ IPP error: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // ── shared send helper ──────────────────────────────────────────────

    private fun sendPwgPrintJob(
        endpoint: Endpoint,
        pwgBytes: ByteArray,
        jobName: String,
        mediaSize: IppMediaSize,
        orientation: Orientation
    ): String {
        val printerUri = endpoint.uri
        Log.d(TAG, "Building Print-Job request for URI: $printerUri")

        val orientationValue = when (orientation) {
            Orientation.PORTRAIT -> 3  // portrait
            Orientation.LANDSCAPE -> 4 // landscape
        }

        val request = IppPacket.printJob(printerUri)
            .putOperationAttributes(
                Types.requestingUserName.of("HPPrinterTest"),
                Types.jobName.of(jobName),
                Types.documentFormat.of("image/pwg-raster")
            )
            .putJobAttributes(
                Types.media.of(mediaSize.ippValue),
                Types.orientationRequested.of(orientationValue)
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

        Log.d(TAG, "Sending ${pwgBytes.size} bytes to $endpoint…")
        val requestData = IppPacketData(request, ByteArrayInputStream(pwgBytes))
        val response = sendData(endpoint, requestData)

        val statusCode = response.packet.code
        Log.d(TAG, "Response status: 0x${String.format("%04X", statusCode)}")
        response.packet.attributeGroups.forEach { group ->
            Log.d(TAG, "  Response Group [${group.tag}]:")
            group.forEach { attr ->
                Log.d(TAG, "    ${attr.name} = ${attr}")
            }
        }

        return if (statusCode in 0x0000..0x00FF) {
            "✅ Job sent successfully! (0x${String.format("%04X", statusCode)}) via $endpoint"
        } else {
            "⚠️ Printer status 0x${String.format("%04X", statusCode)} — check Logcat tag '$TAG'"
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

    private fun createPwgRaster(text: String, w: Int, h: Int): ByteArray {
        val bitmap = renderTextBitmap(text, w, h)
        Log.d(TAG, "Bitmap rendered: ${bitmap.width}x${bitmap.height}")

        val pages = listOf(bitmapToRenderablePage(bitmap, w, h))
        val pwgBytes = pagesToPwg(pages)
        bitmap.recycle()
        return pwgBytes
    }

    /**
     * Renders every page of a PDF file into a single multi-page PWG Raster stream.
     */
    private fun renderPdfToPwg(pdfFile: File, mediaSize: IppMediaSize, isLandscape: Boolean): ByteArray {
        val w = mediaSize.getWidthPx(isLandscape)
        val h = mediaSize.getHeightPx(isLandscape)

        val fd = android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(fd)
        Log.d(TAG, "PDF has ${renderer.pageCount} page(s)")

        val bitmaps = mutableListOf<Bitmap>()
        val pages = mutableListOf<RenderablePage>()

        for (i in 0 until renderer.pageCount) {
            val pdfPage = renderer.openPage(i)

            // Render onto a bitmap matching the target paper size
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)

            // Scale PDF page to fit entirely within the target area
            val scaleX = w.toFloat() / pdfPage.width
            val scaleY = h.toFloat() / pdfPage.height
            val scale = minOf(scaleX, scaleY)
            val offsetX = (w - pdfPage.width * scale) / 2f
            val offsetY = (h - pdfPage.height * scale) / 2f

            canvas.save()
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)

            // PdfRenderer.Page.render uses the canvas transform
            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            canvas.restore()

            pdfPage.close()
            Log.d(TAG, "Rendered PDF page $i → ${bitmap.width}x${bitmap.height}px")

            bitmaps.add(bitmap)
            pages.add(bitmapToRenderablePage(bitmap, w, h))
        }

        renderer.close()
        fd.close()

        val pwgBytes = pagesToPwg(pages)

        bitmaps.forEach { it.recycle() }
        return pwgBytes
    }

    /**
     * Wraps a Bitmap into a [RenderablePage] for PWG Raster encoding.
     */
    private fun bitmapToRenderablePage(bitmap: Bitmap, w: Int, h: Int): RenderablePage {
        return object : RenderablePage(w, h) {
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
    }

    /**
     * Encodes a list of [RenderablePage]s into PWG Raster bytes.
     */
    private fun pagesToPwg(pages: List<RenderablePage>): ByteArray {
        val doc = object : RenderableDocument() {
            override val dpi: Int get() = DPI
            override fun iterator(): Iterator<RenderablePage> = pages.iterator()
        }

        val pwgSettings = PwgSettings(output = OutputSettings(colorSpace = ColorSpace.Rgb))
        val baos = ByteArrayOutputStream()
        PwgWriter(baos, pwgSettings).use { writer ->
            writer.write(doc)
        }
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

    /**
     * Scales an image to fit within the target paper size while maintaining aspect ratio.
     * Centers the image on a white background.
     */
    private fun scaleImageToFit(sourceBitmap: Bitmap, mediaSize: IppMediaSize, isLandscape: Boolean): Bitmap {
        val targetWidth = mediaSize.getWidthPx(isLandscape)
        val targetHeight = mediaSize.getHeightPx(isLandscape)

        // Calculate scale to fit within target dimensions
        val scaleX = targetWidth.toFloat() / sourceBitmap.width
        val scaleY = targetHeight.toFloat() / sourceBitmap.height
        val scale = minOf(scaleX, scaleY)

        val scaledWidth = (sourceBitmap.width * scale).toInt()
        val scaledHeight = (sourceBitmap.height * scale).toInt()

        // Create target bitmap with white background
        val targetBitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(targetBitmap)
        canvas.drawColor(Color.WHITE)

        // Scale and center the image
        val scaledBitmap = Bitmap.createScaledBitmap(sourceBitmap, scaledWidth, scaledHeight, true)
        val left = (targetWidth - scaledWidth) / 2f
        val top = (targetHeight - scaledHeight) / 2f
        canvas.drawBitmap(scaledBitmap, left, top, null)
        scaledBitmap.recycle()

        return targetBitmap
    }
}
