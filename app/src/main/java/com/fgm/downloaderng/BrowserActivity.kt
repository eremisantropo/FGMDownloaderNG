package com.fgm.downloaderng

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class BrowserActivity : ComponentActivity() {
    companion object {
        const val EXTRA_STREAM = "selected_stream"
        const val EXTRA_DECLARED_PAGE = "declared_page"
        @Volatile internal var pageFixtureForTest: ((String) -> WebResourceResponse?)? = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = intent.getStringExtra("url").orEmpty()
        val startingUrl = if (DownloadPolicy.https(requested) != null) requested else "https://www.google.com"
        val threadsPost = ThreadsPolicy.externalPost(requested)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var address by remember { mutableStateOf(startingUrl) }
                var attachments by remember { mutableStateOf<List<WebMediaOffer>>(emptyList()) }
                var declarations by remember { mutableStateOf<List<WebMediaOffer>>(emptyList()) }
                val detected = (attachments + declarations).distinctBy { it.url }.take(40)
                var readyPage by remember { mutableStateOf<String?>(null) }
                var webRef by remember { mutableStateOf<WebView?>(null) }
                var pageGeneration by remember { mutableIntStateOf(0) }
                var pageStatus by remember { mutableStateOf("Caricamento…") }
                var blockedNavigation by remember { mutableStateOf(false) }
                var offerExternal by remember { mutableStateOf(false) }

                fun blockThreadsNavigation(destination: String, mainFrame: Boolean): Boolean {
                    val choice = ThreadsPolicy.browserNavigation(threadsPost, destination, mainFrame)
                    if (choice == ThreadsPolicy.BrowserNavigation.ALLOW_HTTPS) return false
                    if (mainFrame) {
                        // Invalidate pending scans and previous-document offers before showing a handoff.
                        attachments = emptyList()
                        declarations = emptyList()
                        readyPage = null
                        pageGeneration++
                        blockedNavigation = true
                        offerExternal = choice == ThreadsPolicy.BrowserNavigation.OFFER_EXTERNAL
                        pageStatus = if (offerExternal)
                            "Threads richiede l’apertura esterna. Nessun file offerto."
                        else "Indirizzo non web bloccato. Nessun file offerto."
                    }
                    return true
                }

                fun launchThreadsPost() {
                    val url = ThreadsPolicy.externalPost(threadsPost) ?: return
                    attachments = emptyList()
                    declarations = emptyList()
                    readyPage = null
                    pageGeneration++
                    blockedNavigation = true
                    // A fresh HTTPS ACTION_VIEW only; never parse or run page-supplied intents.
                    val handoff = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                    pageStatus = try {
                        startActivity(handoff)
                        "Apertura Threads richiesta. Nessun file salvato."
                    } catch (_: ActivityNotFoundException) {
                        "Nessuna app in grado di aprire il post Threads."
                    } catch (_: SecurityException) {
                        "Apertura esterna non disponibile."
                    }
                }

                // Dynamic documents can insert/remove explicit download links after onPageFinished.
                // Refresh only the visible page's declared offers; never inspect playback sources or traffic.
                LaunchedEffect(webRef, pageGeneration, readyPage, blockedNavigation) {
                    val web = webRef ?: return@LaunchedEffect
                    val page = readyPage ?: return@LaunchedEffect
                    val generation = pageGeneration
                    if (blockedNavigation) return@LaunchedEffect
                    val script = """
                        JSON.stringify(Array.from(document.querySelectorAll('a[download][href],link[rel~=enclosure][href]'))
                            .slice(0,40).map(e => ({url:e.href,type:e.type||''})))
                    """.trimIndent()
                    while (!blockedNavigation && generation == pageGeneration && readyPage == page && web.url == page) {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            val result = withTimeoutOrNull(3000L) {
                                suspendCancellableCoroutine<String?> { continuation ->
                                    web.evaluateJavascript(script) { value ->
                                        if (continuation.isActive) continuation.resume(value)
                                    }
                                }
                            }
                            if (blockedNavigation || generation != pageGeneration || readyPage != page || web.url != page)
                                break
                            val entries = runCatching {
                                val value = org.json.JSONTokener(result ?: "null").nextValue() as? String
                                value?.let { org.json.JSONArray(it) }
                            }.getOrNull()
                            declarations = if (entries == null) emptyList() else buildList<WebMediaOffer> {
                                for (index in 0 until minOf(entries.length(), 40)) {
                                    val item = entries.optJSONObject(index) ?: continue
                                    val offer = WebMediaPolicy.declared(page, item.optString("url"), item.optString("type"))
                                        ?: continue
                                    if (none { it.url == offer.url }) add(offer)
                                }
                            }
                            pageStatus = "Pagina caricata"
                        }
                        delay(1500L)
                    }
                    if (generation == pageGeneration && readyPage == page && web.url != page) {
                        declarations = emptyList()
                        attachments = emptyList()
                        readyPage = null
                    }
                }

                BackHandler(webRef?.canGoBack() == true) { webRef?.goBack() }

                Scaffold(topBar = {
                    TopAppBar(title = { Text("Browser · Download offerti") })
                }) { inner ->
                    Column(Modifier.fillMaxSize().padding(inner)) {
                        Row(Modifier.fillMaxWidth().padding(8.dp)) {
                            OutlinedTextField(
                                value = address, onValueChange = { address = it },
                                modifier = Modifier.weight(1f), singleLine = true,
                                label = { Text("Indirizzo") }
                            )
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = {
                                DownloadPolicy.https(address.trim())?.let { webRef?.loadUrl(it.toString()) }
                            }) { Text("Vai") }
                            TextButton(onClick = { finish() }) { Text("Chiudi") }
                        }
                        Text(pageStatus, modifier = Modifier.padding(horizontal = 12.dp))
                        if (offerExternal && threadsPost != null) {
                            OutlinedButton(onClick = { launchThreadsPost() },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                                Text("Apri Threads nell’app ufficiale o nel browser")
                            }
                        }
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    webRef = this
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.mediaPlaybackRequiresUserGesture = true
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    webChromeClient = WebChromeClient()
                                    setDownloadListener { url, _, disposition, mime, _ ->
                                        if (!blockedNavigation) WebMediaPolicy.attachment(url, disposition, mime)?.let { offer ->
                                            // The user still chooses the offered file. Do not fetch it here.
                                            if (attachments.none { it.url == offer.url }) attachments = (attachments + offer).takeLast(40)
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val navigation = request ?: return false
                                            return blockThreadsNavigation(navigation.url.toString(), navigation.isForMainFrame)
                                        }
                                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                            val url = request?.url?.toString() ?: return null
                                            val fixture = pageFixtureForTest ?: return null
                                            val address = DownloadPolicy.https(url) ?: return null
                                            if (address.host != "fixture.invalid" &&
                                                !(address.host == "www.threads.com" && threadsPost in setOf(
                                                    "https://www.threads.com/share/FixtureHandoff",
                                                    "https://www.threads.com/@fixture/post/FixtureOffer"))) return null
                                            return fixture(url)
                                        }
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                            if (url != null && blockThreadsNavigation(url, true)) {
                                                view?.stopLoading()
                                                return
                                            }
                                            attachments = emptyList()
                                            declarations = emptyList()
                                            readyPage = null
                                            pageGeneration++
                                            blockedNavigation = false
                                            offerExternal = false
                                            pageStatus = "Caricamento…"
                                        }
                                        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                                            if (request?.isForMainFrame == true) {
                                                if (blockThreadsNavigation(request.url.toString(), true)) return
                                                if (!blockedNavigation) {
                                                    readyPage = null
                                                    declarations = emptyList()
                                                    pageStatus = "Errore pagina: ${error?.description}"
                                                }
                                            }
                                        }
                                        override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                                            if (request?.isForMainFrame == true && !blockedNavigation) {
                                                readyPage = null
                                                declarations = emptyList()
                                                pageStatus = "Errore HTTP ${errorResponse?.statusCode}"
                                            }
                                        }
                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            val web = view ?: return
                                            if (!blockedNavigation && !url.isNullOrBlank() && web.url == url) {
                                                val success = pageStatus == "Caricamento…"
                                                address = url
                                                CookieManager.getInstance().flush()
                                                if (!success) return
                                                if (DownloadPolicy.https(url) == null) {
                                                    pageStatus = "Pagina caricata"
                                                    return
                                                }
                                                pageStatus = "Ricerca file offerti…"
                                                readyPage = url
                                            }
                                        }
                                    }
                                    loadUrl(startingUrl)
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        Text(
                            "File offerti dal sito: ${detected.size} · Seleziona un file autorizzato",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                            items(detected.size) { index ->
                                val stream = detected[index]
                                TextButton(
                                    onClick = {
                                        if (stream.declaredByPage != null && webRef?.url != stream.declaredByPage) {
                                            declarations = emptyList()
                                            return@TextButton
                                        }
                                        setResult(Activity.RESULT_OK,
                                            Intent().putExtra(EXTRA_STREAM, stream.url)
                                                .putExtra(EXTRA_DECLARED_PAGE, stream.declaredByPage))
                                        finish()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("File ${index + 1} · ${WebMediaPolicy.pathKind(stream.url)?.ext?.uppercase().orEmpty()} · ${DownloadPolicy.https(stream.url)?.host.orEmpty()}", maxLines = 2)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        super.onDestroy()
    }
}
