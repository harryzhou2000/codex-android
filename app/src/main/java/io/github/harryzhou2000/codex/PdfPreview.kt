package io.github.harryzhou2000.codex

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

// Native PDF parsing runs in an isolated process with just the read-only
// descriptor for this document. Do not give it cache paths or credentials.
class PdfService : Service() {
    private var pdf: PdfRenderer? = null
    private val binder = object : IPdfPreview.Stub() {
        @Synchronized override fun open(input: ParcelFileDescriptor): Int {
            pdf?.close()
            pdf = null
            return try {
                val renderer = PdfRenderer(input) // Takes ownership on success.
                pdf = renderer
                renderer.pageCount
            } catch (_: SecurityException) {
                input.close()
                -1
            } catch (_: Exception) {
                input.close()
                0
            }
        }

        @Synchronized override fun render(index: Int, width: Int): Bitmap? = try {
            pdf?.openPage(index)?.use { page ->
                require(page.width > 0 && page.height > 0)
                val scale = minOf(width.coerceIn(1, 2048).toDouble() / page.width, 2048.0 / page.height)
                val bitmap = createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                    (page.height * scale).roundToInt().coerceAtLeast(1))
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        } catch (_: Exception) { null }
    }

    override fun onBind(intent: Intent) = binder
    override fun onDestroy() {
        synchronized(binder) { pdf?.close(); pdf = null }
        super.onDestroy()
    }
}

private const val PDF_ERROR = "Can’t preview this PDF. Download it to open in another app."

@Composable internal fun PdfPreview(file: File) {
    val context = LocalContext.current
    var renderer by remember(file) { mutableStateOf<IPdfPreview?>(null) }
    var count by remember(file) { mutableIntStateOf(0) }
    var index by rememberSaveable(file.path) { mutableIntStateOf(0) }
    var failure by remember(file) { mutableStateOf("") }
    // Leaving the effect unbinds the service. If the renderer dies, don't
    // let Android reconnect and retry the same document in a loop.
    if (failure.isNotEmpty()) {
        Text(failure, Modifier.padding(24.dp))
        return
    }
    DisposableEffect(context, file) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                renderer = IPdfPreview.Stub.asInterface(service)
            }
            override fun onServiceDisconnected(name: ComponentName) { renderer = null; failure = PDF_ERROR }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        val bound = try {
            context.bindService(Intent(context, PdfService::class.java), connection, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) { false }
        if (!bound) failure = PDF_ERROR
        onDispose { if (bound) context.unbindService(connection) }
    }
    val client = renderer
    LaunchedEffect(client, file) {
        if (client == null) return@LaunchedEffect
        try {
            count = withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { client.open(it) }
            }
            if (count < 0) failure = "Protected PDF. Download it to open with a password."
            else if (count == 0) failure = PDF_ERROR
            else index = index.coerceIn(0, count - 1)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = PDF_ERROR }
    }
    when {
        client == null || count == 0 -> CircularProgressIndicator()
        else -> Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                val width = (constraints.maxWidth * 2).coerceIn(768, 2048)
                val pageIndex = index
                key(pageIndex, width) {
                    var loaded by remember { mutableStateOf(false) }
                    val bitmap by produceState<Bitmap?>(null, client) {
                        value = try { withContext(Dispatchers.IO) { client.render(pageIndex, width) } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        loaded = true
                    }
                    val page = bitmap
                    when {
                        page != null -> ZoomablePicture(page, "PDF page ${pageIndex + 1}", Modifier.fillMaxSize())
                        !loaded -> CircularProgressIndicator()
                        else -> Text("Couldn’t display this page.", Modifier.padding(20.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton({ index = (index - 1).coerceAtLeast(0) }, enabled = index > 0) { Text("Previous") }
                Text("${index + 1} / $count", style = MaterialTheme.typography.labelLarge)
                TextButton({ index = (index + 1).coerceAtMost(count - 1) }, enabled = index < count - 1) { Text("Next") }
            }
        }
    }
}
