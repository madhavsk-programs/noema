package app.noema.family.ui.screens

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.Cream
import app.noema.family.ui.Danger
import app.noema.family.ui.Orange
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.SecondaryButton
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.net.URLEncoder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(
    title: String,
    onBack: () -> Unit,
    mascot: (@Composable () -> Unit)? = null,
) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
    actions = {
        mascot?.let { Box(Modifier.padding(end = 10.dp)) { it() } }
    },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = Cream),
)

/** Plays one event clip (opened from an alert). */
@Composable
fun ClipScreen(clipId: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.watch_clip), onBack) {
            NoemaMascot(
                type = BotAvatarType.GHOST,
                messages = listOf("Captured from a room alert.", "Tap the video to pause or scrub."),
                size = 34.dp,
            )
        }
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(Color.Black)) {
            ClipPlayer(JSONObject().put("clip_id", clipId), 0)
        }
    }
}

/** Shows a QR code the room phone scans to pair (code valid for 10 minutes, single use). */
@Composable
fun PairScreen(onBack: () -> Unit) {
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        runCatching { AppState.api!!.pairingCode(AppState.ui.value.babyId) }
            .onSuccess { code = it.optString("code") }
            .onFailure { error = it.message }
    }
    val server = AppState.session.server
    val payload = code?.let { "noema://pair?code=$it&server=" + URLEncoder.encode(server, "UTF-8") }
    val qr = remember(payload) { payload?.let { qrBitmap(it) } }

    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.add_room_phone), onBack) {
            NoemaMascot(
                type = BotAvatarType.DROID,
                messages = listOf("Scan with the nursery phone to pair.", "Each pairing code stays valid for 10 min."),
                size = 34.dp,
                color = Orange,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.pair_steps), style = MaterialTheme.typography.bodyLarge)
            qr?.let {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(it.asImageBitmap(), contentDescription = stringResource(R.string.pair_qr_description, code ?: ""),
                        modifier = Modifier.size(260.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp))
                }
            }
            code?.let {
                // Spaced so screen readers read it letter by letter.
                Text(it, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 8.sp,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = it.toCharArray().joinToString(" ") })
                Text(stringResource(R.string.or_type_code, server), style = MaterialTheme.typography.bodyLarge)
            }
            error?.let { Text(it, color = Danger) }
            SecondaryButton(stringResource(R.string.new_code), { attempt++ }, Modifier.fillMaxWidth())
            BigButton(stringResource(R.string.done), onBack, Modifier.fillMaxWidth())
        }
    }
}

private fun qrBitmap(text: String, size: Int = 512): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) AColor.BLACK else AColor.WHITE }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}
