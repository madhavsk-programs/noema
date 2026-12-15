package app.noema.family.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.noema.family.data.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Two ways to get a photo: the camera app (full size, good for reading prescriptions) or the gallery. */
class PhotoSource(val takePhoto: () -> Unit, val pickPhoto: () -> Unit)

/**
 * Photo capture without the CAMERA permission: the phone's own camera app takes the picture.
 * The result is shrunk to at most [maxSide] px and handed over as JPEG bytes.
 */
@Composable
fun rememberPhotoSource(maxSide: Int = 1600, onJpeg: (ByteArray) -> Unit): PhotoSource {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember { File(context.cacheDir, "photos").apply { mkdirs() }.let { File(it, "shot.jpg") } }
    val uri = remember { FileProvider.getUriForFile(context, context.packageName + ".photos", file) }
    fun deliver(u: Uri) = scope.launch {
        withContext(Dispatchers.Default) { shrink(context, u, maxSide) }?.let(onJpeg)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) deliver(uri) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u -> u?.let(::deliver) }
    return remember { PhotoSource({ camera.launch(uri) }, { gallery.launch("image/*") }) }
}

private fun shrink(context: Context, uri: Uri, maxSide: Int): ByteArray? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val bmp = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
    val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
    ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
}.getOrNull()

private val photoCache = ConcurrentHashMap<String, ImageBitmap>()

/** A family photo stored on the backend (dose proof, symptom, certificate), loaded with the user's login. */
@Composable
fun FamilyPhoto(photoId: String, description: String, modifier: Modifier = Modifier) {
    var img by remember(photoId) { mutableStateOf(photoCache[photoId]) }
    LaunchedEffect(photoId) {
        if (img != null) return@LaunchedEffect
        val api = AppState.api ?: return@LaunchedEffect
        val bytes = runCatching { api.bytes("/v1/babies/${AppState.ui.value.babyId}/photos/$photoId") }.getOrNull() ?: return@LaunchedEffect
        withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }?.let {
            photoCache[photoId] = it
            img = it
        }
    }
    img?.let { Image(it, contentDescription = description, contentScale = ContentScale.Crop, modifier = modifier.clip(RoundedCornerShape(12.dp))) }
}
