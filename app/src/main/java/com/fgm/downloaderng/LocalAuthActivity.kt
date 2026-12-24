package com.fgm.downloaderng

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.media.MediaMetadataRetriever
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated experiment. Session is created only in this app; no external browsers,
 * cookie files, Javascript credential bridge, or credential-bearing CLI flags.
 */
class LocalAuthActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var message: TextView
    private lateinit var download: Button
    private val worker = AtomicReference<Process?>(null)
    private val stopped = AtomicBoolean(false)
    private var running = false
    private var target: LocalAuthTarget? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = localAuthTarget(intent.getStringExtra("url").orEmpty())
        val selected = target
        val label = selected?.provider?.label ?: "video"
        val post = selected?.postLabel ?: "post"

        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        message = TextView(this).apply {
            text = "Sessione locale · $label\nAccedi normalmente, completa le verifiche e apri il $post autorizzato."
            setPadding(16, 12, 16, 8)
        }
        layout.addView(message)
        layout.addView(Button(this).apply {
            text = "Accedi a $label"
            isEnabled = selected != null
            setOnClickListener { selected?.let { web.loadUrl(it.login) } }
        })
        layout.addView(Button(this).apply {
            text = "Apri $post"
            isEnabled = target != null
            setOnClickListener { target?.let { web.loadUrl(it.url) } }
        })
        download = Button(this).apply {
            text = "Scarica $post autorizzato"
            isEnabled = false
            setOnClickListener {
                AlertDialog.Builder(this@LocalAuthActivity)
                    .setMessage("Confermi di avere il permesso di scaricare questo $post e di aver completato le eventuali verifiche del sito?")
                    .setNegativeButton("Annulla", null)
                    .setPositiveButton("Scarica") { _, _ -> beginDownload() }
                    .show()
            }
        }
        layout.addView(download)
        layout.addView(Button(this).apply {
            text = "Interrompi"
            setOnClickListener { stopped.set(true); worker.get()?.destroyForcibly() }
        })
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.isForMainFrame && selected?.canNavigate(request.url.toString()) != true
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    download.isEnabled = false
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (selected?.ownsOrigin(url) == true) persistSession()
                    download.isEnabled = !running && selected?.matches(url) == true &&
                        
                        WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)
                }
            }
        }
        layout.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
            message.text = "WebView non compatibile con la gestione sicura della sessione."
            return
        }
        if (selected == null) {
            message.text = "Incolla prima un link Reel Instagram o post X nella schermata principale."
            return
        }
        web.loadUrl(selected.url)
    }

    private fun beginDownload() {
        val selected = target ?: return
        val link = selected.url
        if (running || !selected.matches(web.url.orEmpty()) ||
            !FGMApp.engineReady || DownloadService.state.value.running) {
            message.text = "Post o motore non pronto. Apri il post e riprova."
            return
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) return
        // Restrict reuse to cookies applicable at the HTTPS origin root; never broaden a post-only scope.
        // Values are never logged, persisted, returned in intents or passed as CLI arguments.
        val manager = CookieManager.getInstance()
        val records = try {
            CookieManagerCompat.getCookieInfo(manager, selected.origin).distinct()
        } catch (_: Exception) {
            message.text = "Sessione non disponibile."
            return
        }
        if (records.isEmpty() || records.size > 128 || records.sumOf { it.length } > 100_000) {
            message.text = "Sessione non disponibile. Accedi al sito."
            return
        }
        val request = JSONObject().put("url", link).put("session", JSONArray(records))
        if (selected.provider == AccountProvider.X) {
            // The upstream X extractor checks its login at this first-party API
            // context. Ask WebView for exactly that URL; never copy page-origin
            // cookies, infer a wider domain, or read a separate browser.
            val apiRecords = try {
                CookieManagerCompat.getCookieInfo(manager, "https://api.x.com/1.1/").distinct()
            } catch (_: Exception) {
                message.text = "Sessione X non disponibile per l'origine API."
                return
            }
            if (apiRecords.size > 128 || records.sumOf { it.length } + apiRecords.sumOf { it.length } > 100_000) {
                message.text = "Dati della sessione X non validi."
                return
            }
            request.put("api_session", JSONArray(apiRecords))
        }
        val payload = request.toString()
        running = true
        stopped.set(false)
        download.isEnabled = false
        message.text = "Motore locale in esecuzione. Resta in questa schermata."
        Thread {
            val result = try { runEngine(payload, selected.provider) } catch (_: Exception) { "Motore locale non riuscito." }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    running = false
                    message.text = result
                    val state = DownloadService.state
                    val line = "${selected.provider.label} · sessione locale: $result"
                    while (true) {
                        val previous = state.value
                        if (state.compareAndSet(previous, previous.copy(logs = (previous.logs + line).takeLast(120)))) break
                    }
                    download.isEnabled = selected.matches(web.url.orEmpty())
                }
            }
        }.start()
    }

    private fun runEngine(payload: String, provider: AccountProvider): String {
        val dir = File(cacheDir, "local_video_" + java.util.UUID.randomUUID()).apply { mkdir() }
        try {
            val root = File(noBackupFilesDir, "youtubedl-android")
            // Runtime layout is pinned by the project's youtubedl-android 0.18.1 dependency.
            val python = File(applicationInfo.nativeLibraryDir, "libpython.so")
            val packageDir = File(root, "packages/python/usr")
            val ytdlp = File(root, "yt-dlp/yt-dlp")
            if (!python.isFile || !packageDir.isDirectory || !ytdlp.isFile) return "Runtime video non pronto."
            val script = File(dir, "local_auth.py")
            assets.open("local_auth.py").use { input -> script.outputStream().use { input.copyTo(it) } }
            val builder = ProcessBuilder(python.absolutePath, script.absolutePath, ytdlp.absolutePath, dir.absolutePath)
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null"))
            builder.environment().apply {
                this["LD_LIBRARY_PATH"] = File(packageDir, "lib").absolutePath
                this["SSL_CERT_FILE"] = File(packageDir, "etc/tls/cert.pem").absolutePath
                this["PYTHONHOME"] = packageDir.absolutePath
                this["HOME"] = packageDir.absolutePath
                this["TMPDIR"] = dir.absolutePath
            }
            if (stopped.get()) return "Interrotto."
            val process = builder.start()
            worker.set(process)
            try {
                if (stopped.get()) return "Interrotto."
                process.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (!process.waitFor(150, TimeUnit.SECONDS)) return "Tempo limite raggiunto."
                if (stopped.get()) return "Interrotto."
                when (process.exitValue()) {
                    0 -> Unit
                    2 -> return "Richiesta o dati di sessione non validi."
                    3 -> return "Sessione locale assente o scaduta. Accedi sul sito."
                    4 -> return "Motore locale: errore di esecuzione non classificato."
                    5 -> return "Il motore segnala accesso o verifiche richieste. Completa le verifiche sul sito."
                    6 -> return "Il server ha rifiutato la richiesta (403). La validità della sessione lato server non è confermata."
                    7 -> return "Nessun formato MP4 diretto compatibile trovato dall'estrattore."
                    8 -> return "Il motore segnala una protezione DRM."
                    9 -> return "Trasferimento del video non riuscito."
                    10 -> return "Risorsa non disponibile (404/410). Potrebbe essere scaduta."
                    11 -> return "Sessione X non disponibile per l'origine API. Accedi normalmente sul sito."
                    12 -> return "I due contesti della sessione X non coincidono. Accedi normalmente sul sito."
                    else -> return "Motore locale: terminazione inattesa."
                }
            } finally {
                worker.compareAndSet(process, null)
                if (process.isAlive) process.destroyForcibly()
            }
            val file = dir.listFiles()?.singleOrNull { it.isFile && it.extension == "mp4" }
                ?: return "Il motore non ha prodotto un MP4 singolo."
            if (file.length() !in 12..SESSION_VIDEO_LIMIT) return "File non valido."
            val metadata = MediaMetadataRetriever()
            val valid = try {
                metadata.setDataSource(file.absolutePath)
                val hasVideo = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                if (!hasVideo || duration <= 0) false
                else if (provider == AccountProvider.INSTAGRAM) true // Preserve the phone-verified Instagram path.
                else {
                    val frame = metadata.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
                    if (frame == null) false else {
                        frame.recycle()
                        true
                    }
                }
            } catch (_: Exception) { false } finally { metadata.release() }
            if (!valid || stopped.get()) return "Video non valido o interrotto."
            val prefix = if (provider == AccountProvider.INSTAGRAM) "IG_" else "X_"
            return if (publishDownload(this, file, prefix + System.currentTimeMillis() + ".mp4", "video/mp4") != null)
                "MP4 salvato in Download/FGMDownloaderNG." else "Salvataggio non riuscito."
        } finally { dir.deleteRecursively() }
    }

    private fun persistSession() {
        // Android stores its own WebView cookies, including their expiry. Never store passwords.
        Thread { runCatching { CookieManager.getInstance().flush() } }.start()
    }

    override fun onStop() {
        persistSession()
        super.onStop()
    }

    override fun onDestroy() {
        stopped.set(true)
        worker.getAndSet(null)?.destroyForcibly()
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
