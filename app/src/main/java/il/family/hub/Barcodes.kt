package il.family.hub

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Reads barcodes and QR codes from photos (on the phone) and draws them again so a cashier can scan the screen. */
object Barcodes {
    private val NAMES = mapOf(
        Barcode.FORMAT_QR_CODE to "QR_CODE", Barcode.FORMAT_CODE_128 to "CODE_128", Barcode.FORMAT_CODE_39 to "CODE_39",
        Barcode.FORMAT_CODE_93 to "CODE_93", Barcode.FORMAT_CODABAR to "CODABAR", Barcode.FORMAT_EAN_13 to "EAN_13",
        Barcode.FORMAT_EAN_8 to "EAN_8", Barcode.FORMAT_ITF to "ITF", Barcode.FORMAT_UPC_A to "UPC_A",
        Barcode.FORMAT_UPC_E to "UPC_E", Barcode.FORMAT_PDF417 to "PDF_417", Barcode.FORMAT_AZTEC to "AZTEC",
        Barcode.FORMAT_DATA_MATRIX to "DATA_MATRIX"
    )

    /** The first code found in the photo: its data and ZXing format name; null when there is none. */
    suspend fun read(ctx: Context, uri: Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
        val bmp = Vision.loadBitmap(ctx, uri) ?: return@withContext null
        val client = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build())
        try {
            val found = Tasks.await(client.process(InputImage.fromBitmap(bmp, 0)))
            found.firstNotNullOfOrNull { b ->
                val raw = b.rawValue
                val name = NAMES[b.format]
                if (!raw.isNullOrBlank() && name != null) raw to name else null
            }
        } catch (e: Exception) {
            null
        } finally {
            client.close()
        }
    }

    fun encode(text: String, format: String, width: Int): Bitmap? = try {
        val bf = BarcodeFormat.valueOf(format)
        val square = bf == BarcodeFormat.QR_CODE || bf == BarcodeFormat.AZTEC || bf == BarcodeFormat.DATA_MATRIX
        val height = if (square) width else width / 3
        val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8")
        val m = MultiFormatWriter().encode(text, bf, width, height, hints)
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) {
        null
    }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** The code on a white sheet at full screen brightness, ready to be scanned at the register. */
@Composable
fun BarcodeDialog(title: String, text: String, format: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val bmp = remember(text, format) { Barcodes.encode(text, format, 900) }
    DisposableEffect(Unit) {
        val w = ctx.activity()?.window
        val old = w?.attributes?.screenBrightness
        if (w != null) w.attributes = w.attributes.also { it.screenBrightness = 1f }
        onDispose { if (w != null) w.attributes = w.attributes.also { it.screenBrightness = old ?: -1f } }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f), shape = MaterialTheme.shapes.extraLarge, color = Color.White) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                if (bmp != null) {
                    Image(bmp.asImageBitmap(), contentDescription = "ברקוד", modifier = Modifier.fillMaxWidth())
                } else {
                    Text("לא הצלחתי לצייר את הקוד הזה.", color = Color.Black)
                }
                Text(text, fontSize = 15.sp, color = Color.Black)
                Text("הבהירות הועלתה למקסימום. קרבו את המסך לסורק.", fontSize = 12.sp, color = Color.DarkGray)
                Button(onClick = onDismiss) { Text("סגירה") }
            }
        }
    }
}

/** Add a barcode to a voucher: from a photo, or typed (the voucher number as a barcode or QR). */
@Composable
fun AttachBarcodeDialog(suggestion: String, onDismiss: () -> Unit, onSaved: (String, String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(suggestion) }
    var format by remember { mutableStateOf("CODE_128") }

    fun handle(uri: Uri) {
        busy = true
        msg = "קורא..."
        scope.launch {
            val r = Barcodes.read(ctx, uri)
            busy = false
            if (r == null) msg = "לא מצאתי ברקוד בתמונה. נסו תמונה קרובה וחדה יותר." else onSaved(r.first, r.second)
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) handle(it) }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) camUri?.let { handle(it) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("הוספת ברקוד או QR") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("מצלמים את הברקוד או ה-QR שעל השובר, ואני אשמור אותו כדי שאפשר יהיה להציג אותו בקופה.", fontSize = 14.sp)
                Button(
                    modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    onClick = {
                        val dir = File(ctx.cacheDir, "scan").also { it.mkdirs() }
                        camUri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(dir, "code_${System.currentTimeMillis()}.jpg"))
                        camera.launch(camUri!!)
                    }
                ) { Text("📷 צילום") }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { gallery.launch("image/*") }) { Text("🖼 בחירה מהגלריה") }
                if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("או להקליד:", fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, label = { Text("המספר") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Chips(listOf("ברקוד רגיל" to "CODE_128", "QR" to "QR_CODE"), format) { format = it }
                Button(enabled = text.isNotBlank(), onClick = { onSaved(text.trim(), format) }) { Text("שמירה") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
