package com.tofiq.hpprintertest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tofiq.hpprintertest.ui.theme.HPPrinterTestTheme
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HPPrinterTestTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    PrinterScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Compose UI
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrinterScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // SharedPreferences for IP address
    val sharedPrefs = remember { context.getSharedPreferences("printer_prefs", Context.MODE_PRIVATE) }
    var ipAddress by remember { mutableStateOf(sharedPrefs.getString("printer_ip", "10.50.102.165") ?: "10.50.102.165") }

    // Initialize IppPrintHelper with saved IP address
    LaunchedEffect(Unit) {
        IppPrintHelper.updatePrinterIp(ipAddress)
    }

    var statusMessage by remember { mutableStateOf("Ready to print") }
    var isLoading by remember { mutableStateOf(false) }
    var selectedPdfName by remember { mutableStateOf<String?>(null) }
    var selectedImageName by remember { mutableStateOf<String?>(null) }

    // Paper size dropdown state
    val mediaSizes = IppPrintHelper.IppMediaSize.entries
    var selectedMediaSize by remember { mutableStateOf(IppPrintHelper.IppMediaSize.ISO_A4) }
    var dropdownExpanded by remember { mutableStateOf(false) }

    // Orientation dropdown state
    val orientations = IppPrintHelper.Orientation.entries
    var selectedOrientation by remember { mutableStateOf(IppPrintHelper.Orientation.PORTRAIT) }
    var orientationDropdownExpanded by remember { mutableStateOf(false) }

    // PDF picker launcher for IPP
    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedPdfName = resolveFileName(context, uri)
            isLoading = true
            statusMessage = "Printing PDF: ${selectedPdfName ?: "selected file"}…"
            scope.launch {
                val result = IppPrintHelper.printPdf(
                    context = context,
                    pdfUri = uri,
                    mediaSize = selectedMediaSize,
                    orientation = selectedOrientation
                )
                statusMessage = result
                isLoading = false
            }
        } else {
            statusMessage = "No file selected."
        }
    }

    // PDF picker launcher for Android default printing
    val pdfPickerAndroidLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedPdfName = resolveFileName(context, uri)
            statusMessage = "Opening Android print dialog for PDF…"
            printPdfViaAndroidFramework(context, uri, selectedPdfName ?: "Document")
        } else {
            statusMessage = "No file selected."
        }
    }

    // Image picker launcher for IPP
    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedImageName = resolveFileName(context, uri)
            isLoading = true
            statusMessage = "Printing Image: ${selectedImageName ?: "selected file"}…"
            scope.launch {
                val result = IppPrintHelper.printImage(
                    context = context,
                    imageUri = uri,
                    mediaSize = selectedMediaSize,
                    orientation = selectedOrientation
                )
                statusMessage = result
                isLoading = false
            }
        } else {
            statusMessage = "No image selected."
        }
    }

    // Image picker launcher for Android default printing
    val imagePickerAndroidLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedImageName = resolveFileName(context, uri)
            statusMessage = "Opening Android print dialog for image…"
            printImageViaAndroidFramework(context, uri, selectedImageName ?: "Image")
        } else {
            statusMessage = "No image selected."
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        
        Text(
            text = "HP Printer Test",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "HP DesignJet Smart Tank T858",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(16.dp))

        // ── IP Address Input ────────────────────────────────────────────
        OutlinedTextField(
            value = ipAddress,
            onValueChange = { newIp ->
                ipAddress = newIp
                // Save to SharedPreferences
                sharedPrefs.edit().putString("printer_ip", newIp).apply()
                // Update IppPrintHelper
                IppPrintHelper.updatePrinterIp(newIp)
            },
            label = { Text("Printer IP Address") },
            placeholder = { Text("10.50.102.165") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(24.dp))

        // ── Paper Size Dropdown ─────────────────────────────────────────
        ExposedDropdownMenuBox(
            expanded = dropdownExpanded,
            onExpandedChange = { dropdownExpanded = it }
        ) {
            OutlinedTextField(
                value = selectedMediaSize.displayName,
                onValueChange = {},
                readOnly = true,
                label = { Text("Paper Size") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor()
            )
            ExposedDropdownMenu(
                expanded = dropdownExpanded,
                onDismissRequest = { dropdownExpanded = false }
            ) {
                mediaSizes.forEach { size ->
                    DropdownMenuItem(
                        text = { Text("${size.displayName}  (${size.ippValue})") },
                        onClick = {
                            selectedMediaSize = size
                            dropdownExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ── Orientation Dropdown ────────────────────────────────────────
        ExposedDropdownMenuBox(
            expanded = orientationDropdownExpanded,
            onExpandedChange = { orientationDropdownExpanded = it }
        ) {
            OutlinedTextField(
                value = selectedOrientation.displayName,
                onValueChange = {},
                readOnly = true,
                label = { Text("Orientation") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = orientationDropdownExpanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor()
            )
            ExposedDropdownMenu(
                expanded = orientationDropdownExpanded,
                onDismissRequest = { orientationDropdownExpanded = false }
            ) {
                orientations.forEach { orientation ->
                    DropdownMenuItem(
                        text = { Text(orientation.displayName) },
                        onClick = {
                            selectedOrientation = orientation
                            orientationDropdownExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // ── Button 1 : Android Default Printing ────────────────────────
        Button(
            onClick = {
                statusMessage = "Opening Android print dialog…"
                printViaAndroidFramework(context, selectedMediaSize)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text("Print via Android Default", fontSize = 16.sp)
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ── Button 2 : IPP Direct Printing ─────────────────────────────
        Button(
            onClick = {
                isLoading = true
                statusMessage = "Sending IPP job…"
                scope.launch {
                    val result = IppPrintHelper.printText(
                        context = context,
                        text = "Hello from HPPrinterTest!\n\nThis page was printed via IPP\nto HP DesignJet Smart Tank T858\nat $ipAddress.\n\nPaper: ${selectedMediaSize.displayName}\nOrientation: ${selectedOrientation.displayName}",
                        mediaSize = selectedMediaSize,
                        orientation = selectedOrientation
                    )
                    statusMessage = result
                    isLoading = false
                }
            },
            enabled = !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.tertiary
            )
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onTertiary,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Text("Print via IPP (Direct)", fontSize = 16.sp)
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ── Button 3 : Print PDF from Storage ──────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    pdfPickerLauncher.launch(arrayOf("application/pdf"))
                },
                enabled = !isLoading,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary
                )
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onSecondary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("PDF (IPP)", fontSize = 12.sp)
                    }
                }
            }

            Button(
                onClick = {
                    pdfPickerAndroidLauncher.launch(arrayOf("application/pdf"))
                },
                enabled = !isLoading,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary
                )
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("PDF (Android)", fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ── Button 4 : Print Image from Storage ────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    imagePickerLauncher.launch(arrayOf("image/*"))
                },
                enabled = !isLoading,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Image (IPP)", fontSize = 12.sp)
                    }
                }
            }

            Button(
                onClick = {
                    imagePickerAndroidLauncher.launch(arrayOf("image/*"))
                },
                enabled = !isLoading,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Image (Android)", fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        // ── Status card ────────────────────────────────────────────────
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Text(
                text = statusMessage,
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Utility: resolve display name from content URI
// ─────────────────────────────────────────────────────────────────────────────

private fun resolveFileName(context: Context, uri: Uri): String? {
    val cursor = context.contentResolver.query(uri, null, null, null, null)
    return cursor?.use {
        if (it.moveToFirst()) {
            val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0) it.getString(nameIndex) else null
        } else null
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Android Default Printing (uses system PrintManager)
// ─────────────────────────────────────────────────────────────────────────────

private fun printViaAndroidFramework(
    context: Context,
    mediaSize: IppPrintHelper.IppMediaSize = IppPrintHelper.IppMediaSize.ISO_A4
) {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
    val jobName = "HPPrinterTest – Test Page"

    printManager.print(jobName, object : PrintDocumentAdapter() {

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: LayoutResultCallback?,
            extras: Bundle?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(jobName)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(1)
                .build()
            callback?.onLayoutFinished(info, true)
        }

        override fun onWrite(
            pages: Array<out android.print.PageRange>?,
            destination: android.os.ParcelFileDescriptor?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: WriteResultCallback?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onWriteCancelled()
                return
            }

            val pdfDocument = PdfDocument()
            // Convert inches to points (1 inch = 72 points)
            val pageWidthPt = (mediaSize.widthInches * 72).toInt()
            val pageHeightPt = (mediaSize.heightInches * 72).toInt()
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, 0).create()
            val page = pdfDocument.startPage(pageInfo)

            val paint = android.graphics.Paint().apply {
                textSize = 18f
                isAntiAlias = true
                color = android.graphics.Color.BLACK
            }

            val lines = listOf(
                "Hello from HPPrinterTest!",
                "",
                "This page was printed using",
                "Android's default print framework.",
                "",
                "Printer: HP DesignJet Smart Tank T858"
            )
            var y = 72f
            for (line in lines) {
                page.canvas.drawText(line, 72f, y, paint)
                y += 28f
            }

            pdfDocument.finishPage(page)

            try {
                destination?.fileDescriptor?.let { fd ->
                    FileOutputStream(fd).use { pdfDocument.writeTo(it) }
                }
                callback?.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback?.onWriteFailed(e.message)
            } finally {
                pdfDocument.close()
            }
        }
    }, null)
}

// ─────────────────────────────────────────────────────────────────────────────
// Android Default PDF Printing
// ─────────────────────────────────────────────────────────────────────────────

private fun printPdfViaAndroidFramework(
    context: Context,
    pdfUri: Uri,
    documentName: String
) {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
    val jobName = "HPPrinterTest – $documentName"

    printManager.print(jobName, object : PrintDocumentAdapter() {
        
        private var pageCount = 0

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: LayoutResultCallback?,
            extras: Bundle?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onLayoutCancelled()
                return
            }

            try {
                // Copy PDF to temp file to get page count
                val tempFile = File(context.cacheDir, "print_temp_android.pdf")
                context.contentResolver.openInputStream(pdfUri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }

                val fd = android.os.ParcelFileDescriptor.open(tempFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                pageCount = renderer.pageCount
                renderer.close()
                fd.close()
                tempFile.delete()

                val info = PrintDocumentInfo.Builder(jobName)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(pageCount)
                    .build()
                callback?.onLayoutFinished(info, true)
            } catch (e: Exception) {
                callback?.onLayoutFailed(e.message)
            }
        }

        override fun onWrite(
            pages: Array<out android.print.PageRange>?,
            destination: android.os.ParcelFileDescriptor?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: WriteResultCallback?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onWriteCancelled()
                return
            }

            try {
                // Simply copy the PDF content to the destination
                context.contentResolver.openInputStream(pdfUri)?.use { input ->
                    destination?.fileDescriptor?.let { fd ->
                        FileOutputStream(fd).use { output ->
                            input.copyTo(output)
                        }
                    }
                }
                callback?.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback?.onWriteFailed(e.message)
            }
        }
    }, null)
}

// ─────────────────────────────────────────────────────────────────────────────
// Android Default Image Printing
// ─────────────────────────────────────────────────────────────────────────────

private fun printImageViaAndroidFramework(
    context: Context,
    imageUri: Uri,
    imageName: String
) {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
    val jobName = "HPPrinterTest – $imageName"

    printManager.print(jobName, object : PrintDocumentAdapter() {

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: LayoutResultCallback?,
            extras: Bundle?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(jobName)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(1)
                .build()
            callback?.onLayoutFinished(info, true)
        }

        override fun onWrite(
            pages: Array<out android.print.PageRange>?,
            destination: android.os.ParcelFileDescriptor?,
            cancellationSignal: android.os.CancellationSignal?,
            callback: WriteResultCallback?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onWriteCancelled()
                return
            }

            try {
                // Load the image
                val bitmap = context.contentResolver.openInputStream(imageUri)?.use { input ->
                    BitmapFactory.decodeStream(input)
                } ?: throw Exception("Could not load image")

                // Create PDF with the image
                val pdfDocument = PdfDocument()
                
                // Use image aspect ratio to determine page size
                val imageAspect = bitmap.width.toFloat() / bitmap.height.toFloat()
                val pageWidth: Int
                val pageHeight: Int
                
                if (imageAspect > 1) {
                    // Landscape image
                    pageWidth = 792  // 11 inches at 72 DPI
                    pageHeight = (pageWidth / imageAspect).toInt()
                } else {
                    // Portrait image
                    pageHeight = 792
                    pageWidth = (pageHeight * imageAspect).toInt()
                }

                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 0).create()
                val page = pdfDocument.startPage(pageInfo)

                // Draw the image scaled to fit the page
                val canvas: Canvas = page.canvas
                val scale = minOf(
                    pageWidth.toFloat() / bitmap.width,
                    pageHeight.toFloat() / bitmap.height
                )
                val scaledWidth = (bitmap.width * scale).toInt()
                val scaledHeight = (bitmap.height * scale).toInt()
                val left = (pageWidth - scaledWidth) / 2
                val top = (pageHeight - scaledHeight) / 2

                val scaledBitmap = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)
                canvas.drawBitmap(scaledBitmap, left.toFloat(), top.toFloat(), null)
                scaledBitmap.recycle()
                bitmap.recycle()

                pdfDocument.finishPage(page)

                destination?.fileDescriptor?.let { fd ->
                    FileOutputStream(fd).use { pdfDocument.writeTo(it) }
                }
                callback?.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                pdfDocument.close()
            } catch (e: Exception) {
                callback?.onWriteFailed(e.message)
            }
        }
    }, null)
}
