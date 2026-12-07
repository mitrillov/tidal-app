package io.github.yyan115.opentune.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.media3.common.util.UnstableApi
@Composable
internal fun StreamingAccounts(arcod: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as OpenTuneApp
    val scope = rememberCoroutineScope()
    var signedIn by remember(arcod) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    fun update(action: suspend () -> Boolean) {
        busy = true
        failed = false
        scope.launch {
            try {
                signedIn = withContext(Dispatchers.IO) { action() }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(arcod) {
        signedIn = withContext(Dispatchers.IO) {
            if (arcod) app.sessions.arcodToken() != null else app.sessions.youtubeCookies() != null
        }
        busy = false
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) update {
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = ByteArray(256_001)
                var size = 0
                while (size < bytes.size) {
                    val read = input.read(bytes, size, bytes.size - size)
                    if (read < 0) break
                    size += read
                }
                require(size < bytes.size)
                String(bytes, 0, size, Charsets.UTF_8)
            } ?: error("No cookies file")
            val cookies = text.lineSequence().filter { line ->
                val domain = line.removePrefix("#HttpOnly_").substringBefore('\t').trimStart('.')
                line.count { it == '\t' } == 6 && (domain == "youtube.com" || domain.endsWith(".youtube.com"))
            }.toList()
            require(cookies.isNotEmpty())
            app.sessions.setYoutubeCookies(cookies.joinToString("\n", prefix = "# Netscape HTTP Cookie File\n", postfix = "\n"))
            true
        }
    }
    AppDialog(onDismissRequest = onClose,
        title = { Text(stringResource(if (arcod) R.string.arcod_account else R.string.youtube_account)) },
        text = { Column {
            Text(stringResource(when {
                signedIn -> R.string.settings_connected
                arcod -> R.string.arcod_guest_text
                else -> R.string.youtube_guest_text
            }))
            if (arcod && !signedIn) {
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text(stringResource(R.string.streaming_email)) }, singleLine = true)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.streaming_password)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
            }
            if (!arcod && !signedIn) {
                androidx.compose.material3.TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/"))) }
                }) { Text(stringResource(R.string.youtube_open)) }
            }
            if (failed) Text(stringResource(if (arcod) R.string.arcod_login_failed else R.string.youtube_cookie_failed))
        } },
        confirmButton = {
            DialogConfirm(enabled = !busy && (signedIn || !arcod || (email.isNotBlank() && password.isNotBlank())), onClick = {
                when {
                    signedIn -> update {
                        if (arcod) app.sessions.setArcodToken(null) else app.sessions.setYoutubeCookies(null)
                        false
                    }
                    arcod -> {
                        val address = email.trim()
                        val secret = password
                        password = ""
                        update { app.sessions.setArcodToken(app.arcod.login(address, secret)); true }
                    }
                    else -> import.launch(arrayOf("text/plain", "application/octet-stream"))
                }
            }) { Text(stringResource(when {
                signedIn -> R.string.signout_confirm
                arcod -> R.string.streaming_sign_in
                else -> R.string.youtube_import
            })) }
        })
}
