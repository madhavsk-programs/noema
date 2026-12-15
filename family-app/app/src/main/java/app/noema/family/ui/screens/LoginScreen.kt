package app.noema.family.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noema.family.R
import app.noema.family.data.AppState
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import app.noema.family.ui.Danger
import app.noema.family.ui.Muted
import app.noema.family.ui.Orange
import app.noema.family.ui.OrangeText
import app.noema.family.ui.botavatars.BotAvatarFace
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import kotlinx.coroutines.launch

@Composable
fun LoginScreen() {
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(AppState.session.server) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun signIn() {
        busy = true
        error = null
        scope.launch {
            runCatching { AppState.login(server, email, password) }
                .onFailure { error = it.message ?: "Could not reach NOEMA" }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(32.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NoemaMascot(
                type = BotAvatarType.CLOVER,
                messages = listOf("Hi! Sign in to check on the nursery.", "Keeping a gentle eye on every nap."),
                state = if (busy) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 60.dp,
                color = Orange,
                face = BotAvatarFace.MOUTH,
                popupBelow = true,
            )
            Text("NOEMA", fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, color = OrangeText)
        }
        Text(stringResource(R.string.tagline), style = MaterialTheme.typography.titleMedium, color = Muted)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(server, { server = it }, label = { Text(stringResource(R.string.server)) },
            supportingText = { Text(stringResource(R.string.server_hint)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.email)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.EmailAddress })
        OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.password)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password })
        BigButton(if (busy) stringResource(R.string.signing_in) else stringResource(R.string.sign_in),
            ::signIn, Modifier.fillMaxWidth(), enabled = !busy && email.isNotBlank() && password.isNotBlank())
        error?.let {
            Text(it, color = Danger, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
