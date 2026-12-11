package com.abhinavxt.novelforge.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor
import com.abhinavxt.novelforge.data.source.net.WebCookies
import kotlinx.coroutines.launch

/**
 * A browser for one site, so the user can pass a Cloudflare check or log in. The cookies it
 * collects stay in the system WebView store on the device; source requests replay them
 * (CloudflareInterceptor.withWebViewIdentity). JavaScript is on here and nowhere else.
 *
 * Navigation starts only on https; later links must be http(s), and anything else
 * (intent:, market:, mailto:) is handed to the system after the user agrees.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewScreen(
    url: String,
    title: String,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val startUrl = remember(url) { url.takeIf { WebCookies.isHttps(it) } }
    var pageTitle by rememberSaveable { mutableStateOf("") }
    var currentUrl by rememberSaveable { mutableStateOf(startUrl.orEmpty()) }
    var progress by remember { mutableFloatStateOf(0f) }
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var crashed by remember { mutableStateOf(false) }
    var pendingExternal by remember { mutableStateOf<Uri?>(null) }
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }

    fun leave() {
        runCatching { CookieManager.getInstance().flush() }
        onBackClick()
    }

    BackHandler {
        val wv = webViewHolder[0]
        if (wv != null && wv.canGoBack()) wv.goBack() else leave()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            CloudflareInterceptor.forgetFailures()
            webViewHolder[0]?.let {
                it.stopLoading()
                it.destroy()
            }
            webViewHolder[0] = null
        }
    }

    val host = remember(currentUrl) { Uri.parse(currentUrl).host.orEmpty() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(pageTitle.ifBlank { title }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (host.isNotEmpty()) {
                            Text(
                                host,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        val wv = webViewHolder[0]
                        if (wv != null && wv.canGoBack()) wv.goBack() else leave()
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = { webViewHolder[0]?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Open in browser") },
                                onClick = {
                                    menuOpen = false
                                    val target = currentUrl.ifBlank { startUrl.orEmpty() }
                                    if (WebCookies.isHttps(target) || target.startsWith("http://", true)) {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(target))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear cookies for this site") },
                                onClick = {
                                    menuOpen = false
                                    confirmClear = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (progress in 0.01f..0.99f) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            if (startUrl == null || crashed) {
                Box(Modifier.fillMaxSize().padding(32.dp)) {
                    Text(
                        if (crashed) "The page stopped working. Go back and open it again."
                        else "This site can't be opened here: only https addresses are supported.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                @Suppress("DEPRECATION")
                                allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                allowUniversalAccessFromFileURLs = false
                                javaScriptCanOpenWindowsAutomatically = false
                                setSupportMultipleWindows(false)
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                saveFormData = false
                            }
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress / 100f
                                }

                                override fun onReceivedTitle(view: WebView?, t: String?) {
                                    pageTitle = t.orEmpty()
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val uri = request?.url ?: return true
                                    val scheme = uri.scheme?.lowercase()
                                    if (scheme == "https" || scheme == "http") return false
                                    if (request.isForMainFrame) pendingExternal = uri
                                    return true
                                }

                                // A dead renderer would otherwise kill the app: drop the view and show the error.
                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    crashed = true
                                    webViewHolder[0] = null
                                    view?.destroy()
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                                    u?.let { currentUrl = it }
                                }

                                override fun onPageFinished(view: WebView?, u: String?) {
                                    u?.let { currentUrl = it }
                                    runCatching { CookieManager.getInstance().flush() }
                                }
                            }
                            webViewHolder[0] = this
                            loadUrl(startUrl)
                        }
                    },
                )
            }
        }
    }

    pendingExternal?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingExternal = null },
            title = { Text("Open another app?") },
            text = { Text("This page wants to open a link outside the browser.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingExternal = null
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("Open") }
            },
            dismissButton = { TextButton(onClick = { pendingExternal = null }) { Text("Cancel") } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear cookies for this site?") },
            text = { Text("You will be signed out and the browser check will run again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    val h = Uri.parse(currentUrl.ifBlank { startUrl.orEmpty() }).host
                    if (!h.isNullOrEmpty()) WebCookies.clearFor(h)
                    scope.launch { snackbar.showSnackbar("Cookies cleared") }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
