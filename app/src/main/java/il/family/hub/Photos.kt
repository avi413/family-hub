package il.family.hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Photos in the family chat. The free plan has no file storage, so a photo is made small (1600 px, JPEG) and kept like a
 * voice message: base64 in `voice/{id}` with mime image/jpeg (≤ 1 MB per document; the existing rule, no rules change).
 */
object Photos {
    const val MAX_BYTES = 600_000

    fun cached(ctx: Context, id: String) = File(ctx.cacheDir, "photo_$id.jpg")

    /** The picked image, turned upright, at most 1600 px and small enough for one document. */
    fun shrink(ctx: Context, uri: Uri): ByteArray? = try {
        val r = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        var bmp = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        if (bmp != null) {
            val turn = r.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            val big = maxOf(bmp.width, bmp.height)
            val scale = if (big > 1600) 1600f / big else 1f
            if (turn != 0f || scale != 1f) {
                val m = Matrix().apply { postScale(scale, scale); postRotate(turn) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
        }
        bmp?.let { b ->
            var q = 80
            var out: ByteArray
            do {
                out = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                q -= 10
            } while (out.size > MAX_BYTES && q >= 30)
            out.takeIf { it.size <= MAX_BYTES }
        }
    } catch (_: Exception) { null }

    /** The photo as a local file: from the cache, else downloaded once. */
    suspend fun file(ctx: Context, id: String): File? {
        val f = cached(ctx, id)
        if (f.exists() && f.length() > 0) return f
        val fam = Sync.familyRef(ctx) ?: return null
        return try {
            val data = fam.collection("voice").document(id).get().await().getString("data") ?: return null
            f.apply { writeBytes(Base64.decode(data, Base64.DEFAULT)) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** The raw bytes of an attachment in voice/{id}. */
    suspend fun blob(fam: com.google.firebase.firestore.DocumentReference, id: String): ByteArray? =
        fam.collection("voice").document(id).get().await().getString("data")?.let { Base64.decode(it, Base64.DEFAULT) }

    fun bitmap(f: File, maxSide: Int): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } catch (_: Exception) { null }
}

/** A photo in a chat bubble; a tap shows it on the whole screen. */
@Composable
fun PhotoView(id: String) {
    val ctx = LocalContext.current
    var img by remember(id) { mutableStateOf<ImageBitmap?>(null) }
    var big by remember(id) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    var open by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        val f = withContext(Dispatchers.IO) { Photos.file(ctx, id) }
        img = f?.let { withContext(Dispatchers.IO) { Photos.bitmap(it, 600) } }
        failed = img == null
    }
    val shape = RoundedCornerShape(12.dp)
    when {
        img != null -> Image(
            img!!, contentDescription = "תמונה", contentScale = ContentScale.Crop,
            modifier = Modifier.widthIn(max = 260.dp).heightIn(max = 320.dp).clip(shape).clickable { open = true }
        )
        failed -> Text("📷 התמונה לא נטענה (צריך אינטרנט)")
        else -> Box(Modifier.size(160.dp).clip(shape).background(Color(0x22000000)), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
    if (open) {
        LaunchedEffect(id) { big = withContext(Dispatchers.IO) { Photos.file(ctx, id)?.let { Photos.bitmap(it, 2000) } } }
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { open = false }, contentAlignment = Alignment.Center) {
                (big ?: img)?.let { Image(it, contentDescription = "תמונה", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().padding(4.dp)) }
            }
        }
    }
}
