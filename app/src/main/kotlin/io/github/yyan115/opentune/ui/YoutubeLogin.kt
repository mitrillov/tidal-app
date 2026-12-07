package io.github.yyan115.opentune.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.github.yyan115.opentune.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val MUSIC = "https://music.youtube.com/"
private const val SIGN_IN = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F"

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YoutubeLogin(onDismiss: () -> Unit, onSignedIn: (String) -> Unit) {
    var onMusic by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AppDialogWindow(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                    Button(enabled = onMusic, onClick = {
                        val session = youtubeSession(CookieManager.getInstance().getCookie(MUSIC))
                        if (session != null) {
                            onSignedIn(session)
                        } else {
                            failed = true
                        }
                    }) { Text(stringResource(R.string.youtube_finish_sign_in)) }
                }
                if (failed) Text(stringResource(R.string.youtube_login_failed), Modifier.padding(12.dp))
                AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    request.isForMainFrame && !trustedYoutubeLoginUrl(request.url.toString())

                                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                    onMusic = false
                                    failed = false
                                    if (!trustedYoutubeLoginUrl(url)) view.stopLoading()
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    onMusic = url.toHttpUrlOrNull()?.host == "music.youtube.com" && trustedYoutubeLoginUrl(url)
                                }
                            }
                            loadUrl(SIGN_IN)
                        }
                    },
                    onReset = null,
                    onRelease = { view ->
                        view.stopLoading()
                        view.destroy()
                        CookieManager.getInstance().removeAllCookies(null)
                    },
                )
            }
        }
    }
}

internal fun trustedYoutubeLoginUrl(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        url.host in setOf("music.youtube.com", "www.youtube.com", "accounts.google.com", "gds.google.com", "myaccount.google.com")
}

internal fun youtubeSession(header: String?): String? {
    val cookies = header.orEmpty().split(';').mapNotNull { pair ->
        val name = pair.substringBefore('=').trim()
        val value = pair.substringAfter('=', "").trim()
        val sessionCookie = name in setOf("LOGIN_INFO", "SID", "HSID", "SSID", "APISID", "SAPISID") ||
            name.matches(Regex("__Secure-[13]P(APISID|SID|SIDTS|SIDCC)"))
        if (sessionCookie && value.isNotEmpty() && value.none(Char::isISOControl)) name to value else null
    }.toMap()
    if ("LOGIN_INFO" !in cookies || cookies.keys.none { it in setOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID") }) return null
    return cookies.entries.joinToString("\n", prefix = "# Netscape HTTP Cookie File\n", postfix = "\n") { (name, value) ->
        ".youtube.com\tTRUE\t/\tTRUE\t0\t$name\t$value"
    }
}
