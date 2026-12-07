package io.github.yyan115.opentune.ui

import android.webkit.CookieManager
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
internal fun StreamingAccounts(arcod: Boolean, onAccountChanged: (Boolean) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as OpenTuneApp
    val scope = rememberCoroutineScope()
    var signedIn by remember(arcod) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var youtubeLogin by remember { mutableStateOf(false) }

    fun update(action: suspend () -> Boolean) {
        busy = true
        failed = false
        scope.launch {
            try {
                signedIn = withContext(Dispatchers.IO) { action() }
                onAccountChanged(signedIn)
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
    if (youtubeLogin) {
        YoutubeLogin(onDismiss = { youtubeLogin = false }) { cookies ->
            youtubeLogin = false
            update {
                app.sessions.setYoutubeCookies(cookies)
                true
            }
        }
        return
    }
    AppDialog(onDismissRequest = onClose,
        title = { Text(stringResource(if (arcod) R.string.arcod_account else R.string.youtube_account)) },
        text = { Column {
            Text(stringResource(when {
                signedIn && arcod -> R.string.arcod_connected
                signedIn -> R.string.youtube_connected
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
            if (failed) Text(stringResource(if (arcod) R.string.arcod_login_failed else R.string.youtube_login_failed))
        } },
        confirmButton = {
            DialogConfirm(enabled = !busy && (signedIn || !arcod || (email.isNotBlank() && password.isNotBlank())), onClick = {
                when {
                    signedIn -> {
                        if (!arcod) CookieManager.getInstance().removeAllCookies(null)
                        update {
                            if (arcod) app.sessions.setArcodToken(null) else app.sessions.setYoutubeCookies(null)
                            false
                        }
                    }
                    arcod -> {
                        val address = email.trim()
                        val secret = password
                        password = ""
                        update { app.sessions.setArcodToken(app.arcod.login(address, secret)); true }
                    }
                    else -> youtubeLogin = true
                }
            }) { Text(stringResource(when {
                signedIn -> R.string.signout_confirm
                else -> R.string.streaming_sign_in
            })) }
        })
}
