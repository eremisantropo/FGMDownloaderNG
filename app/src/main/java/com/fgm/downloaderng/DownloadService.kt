package com.fgm.downloaderng

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.coroutines.coroutineContext

data class DownloadUiState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val message: String = "Pronto",
    val logs: List<String> = emptyList()
)

class DownloadService : Service() {
    companion object {
        const val ACTION_VIDEO = "com.fgm.downloaderng.DOWNLOAD_VIDEO"
        const val ACTION_IMAGES = "com.fgm.downloaderng.DOWNLOAD_IMAGES"
        const val ACTION_OFFERED_VIDEO = "com.fgm.downloaderng.DOWNLOAD_OFFERED_VIDEO"
        const val ACTION_STOP = "com.fgm.downloaderng.STOP"
        const val EXTRA_URL = "url"
        const val EXTRA_BROWSER_FALLBACK = "allow_browser_fallback"
        internal val pendingBrowserFallback = MutableStateFlow<BrowserFallback?>(null)
        @Volatile internal var publicRouteBackend: PublicRouteBackend? = null
        private const val PROCESS_ID = "fgm-ng-download"
        val state = MutableStateFlow(DownloadUiState())

        private fun log(message: String) {
            state.value = state.value.let { previous ->
                previous.copy(message = message.lineSequence().firstOrNull().orEmpty().take(180), logs = (previous.logs + message).takeLast(120))
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("fgm_ng_download", "Download FGM NG", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                runCatching { YoutubeDL.getInstance().destroyProcessById(PROCESS_ID) }
                currentJob?.cancel()
                log("Download interrotto")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_VIDEO, ACTION_IMAGES, ACTION_OFFERED_VIDEO -> {
                if (currentJob?.isActive == true) return START_NOT_STICKY
                pendingBrowserFallback.value = null
                val allowBrowserFallback = intent.getBooleanExtra(EXTRA_BROWSER_FALLBACK, false)
                val rawUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
                if (DownloadPolicy.https(rawUrl) == null) {
                    log("Inserisci un link HTTPS valido")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForeground(23, buildNotification())
                state.value = state.value.copy(running = true, progress = 0f)
                val isVideo = intent.action == ACTION_VIDEO
                currentJob = serviceScope.launch {
                    try {
                        when {
                            intent.action == ACTION_OFFERED_VIDEO -> downloadOfferedVideo(rawUrl)
                            DownloadPolicy.isInstagram(rawUrl) -> {
                                val post = resolveInstagramShare(rawUrl)
                                val root = post?.let { publicInstagramMetadata(it) }
                                if (post != null && root != null) {
                                    downloadInstagramMedia(post, root, photosOnly = !isVideo)
                                } else if (isVideo && post != null && post.kind != "p") {
                                    log("Provo il motore video senza sessione sul reel o video pubblico")
                                    downloadVideo(post.url, allowBrowserFallback)
                                } else if (!isVideo) {
                                    log("Nessuna immagine Instagram disponibile. Nessun download video avviato.")
                                } else {
                                    log("Instagram non ha pubblicato i dati del carosello in questa risposta. Nessun elemento scaricato.")
                                }
                            }
                            isVideo -> downloadVideo(rawUrl, allowBrowserFallback)
                            else -> downloadImage(rawUrl)
                        }
                    } catch (e: CancellationException) {
                        log("Operazione annullata")
                    } catch (_: InstagramRateLimited) {
                        log("Instagram limita temporaneamente le richieste (HTTP 429). Riprova più tardi.")
                    } catch (_: java.net.SocketTimeoutException) {
                        log("Il sito non ha risposto in tempo. Riprova.")
                    } catch (_: Exception) {
                        log("Download non riuscito. Verifica che il link offra un file pubblico e riprova.")
                    } finally {
                        state.value = state.value.copy(running = false)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val intent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, "fgm_ng_download")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("FGMDownloader NG")
            .setContentText("Download in corso")
            .setContentIntent(intent)
            .setOngoing(true)
            .build()
    }

    private suspend fun resolveInstagramShare(url: String): DownloadPolicy.InstagramPost? {
        var current = DownloadPolicy.normalizedInstagramVideo(url) ?: return null
        repeat(5) {
            coroutineContext.ensureActive()
            DownloadPolicy.instagramPost(current)?.let { return it }
            val uri = DownloadPolicy.https(current) ?: return null
            if (!DownloadPolicy.isInstagram(current) || !uri.rawPath.orEmpty().startsWith("/share/")) return null
            val connection = anonymousConnection(current)
            try {
                val status = connection.responseCode
                if (status == 429) throw InstagramRateLimited()
                if (status !in setOf(301, 302, 303, 307, 308)) return null
                val location = connection.getHeaderField("Location") ?: return null
                val next = uri.resolve(location).toString()
                if (!DownloadPolicy.isInstagram(next)) return null
                current = DownloadPolicy.normalizedInstagramVideo(next) ?: return null
            } finally { connection.disconnect() }
        }
        return DownloadPolicy.instagramPost(current)
    }

    private fun anonymousConnection(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 15000
        readTimeout = 20000
    }

    // Public page metadata fallback: no authentication or private API requests.
    private suspend fun publicInstagramMetadata(post: DownloadPolicy.InstagramPost): org.json.JSONObject? {
        publicRouteBackend?.let { return it.publicReelMetadata(post) }
        val connection = anonymousConnection(post.url).apply {
            setRequestProperty("Accept", "text/html")
        }
        try {
            if (connection.responseCode != 200) {
                if (connection.responseCode == 429) throw InstagramRateLimited()
                log("Instagram: pagina pubblica HTTP ${connection.responseCode}")
                return null
            }
            val html = connection.inputStream.bufferedReader().use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(8192)
                while (out.length < 4_000_000) {
                    coroutineContext.ensureActive()
                    val n = reader.read(buffer, 0, minOf(buffer.size, 4_000_000 - out.length))
                    if (n < 0) break
                    out.append(buffer, 0, n)
                }
                out.toString()
            }
            val result = InstagramCarouselParser.parse(html, post.code)
            val item = if (post.kind == "reel") "del Reel" else "del post"
            log(if (result != null) "Instagram · pagina pubblica: metadati $item trovati"
                else "Instagram · HTTP 200: nessun dato multimediale $item nella pagina pubblica")
            return result
        } catch (e: Exception) {
            if (e is InstagramRateLimited || e is CancellationException) throw e
            log("Instagram: metadati pubblici non disponibili")
            return null
        } finally { connection.disconnect() }
    }

    private class InstagramRateLimited : Exception()

    private suspend fun downloadInstagramMedia(
        post: DownloadPolicy.InstagramPost, root: org.json.JSONObject, photosOnly: Boolean
    ) {
        val plan = InstagramCarouselParser.plan(root, photosOnly)
        if (plan.isEmpty()) {
            log(if (photosOnly) "Nessuna immagine Instagram disponibile. Nessun download video avviato."
                else "Il carosello non contiene elementi scaricabili.")
            return
        }
        val transfer = InstagramTransfer(this) { url, destination ->
            val request = anonymousConnection(url)
            try {
                if (request.responseCode != 200) null
                else {
                    val mime = request.contentType.orEmpty().substringBefore(';').trim().lowercase()
                    if (mime !in setOf("video/mp4", "image/jpeg", "image/png", "image/webp")) null
                    else mime.also { copyFile(request, destination) }
                }
            } finally { request.disconnect() }
        }
        val saved = transfer.save(post.code, plan) { done, total ->
            state.value = state.value.copy(progress = done.toFloat() / total)
        }
        log("Instagram: salvati ${saved.size} di ${plan.size} elementi richiesti. " +
            if (saved.size < plan.size) "Uno o più elementi non erano disponibili." else "Ordine indicato nei nomi dei file.")
    }

    private suspend fun copyFile(request: HttpURLConnection, file: File) {
        request.inputStream.use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
            }
        }
        coroutineContext.ensureActive()
    }

    private suspend fun downloadOfferedVideo(url: String) {
        val request = anonymousConnection(url)
        val dir = File(cacheDir, "direct_" + System.currentTimeMillis()).apply { mkdirs() }
        try {
            val status = request.responseCode
            if (status != 200) {
                log("Il sito non offre più questo file al download (HTTP $status).")
                return
            }
            val mime = DownloadPolicy.videoMime(request.contentType)
            if (mime == null || !DownloadPolicy.isAttachment(request.getHeaderField("Content-Disposition"))) {
                log("Il server non offre un allegato video scaricabile senza sessione.")
                return
            }
            val ext = if (mime == "video/mp4") "mp4" else "webm"
            val file = File(dir, "video_${System.currentTimeMillis()}.$ext")
            copyFile(request, file)
            log(if (file.length() > 0 && export(file, mime)) "Video salvato in Download/FGMDownloaderNG"
                else "Nessun file video salvato.")
        } finally {
            request.disconnect()
            dir.deleteRecursively()
        }
    }

    private suspend fun downloadVideo(url: String, allowBrowserFallback: Boolean) = withContext(Dispatchers.IO) {
        val site = downloadSite(url)
        val routeBackend = publicRouteBackend
        if (routeBackend == null && !FGMApp.engineReady) {
            log(EngineIssue(EngineFailure.ENGINE).display(site))
            return@withContext
        }
        val dir = File(cacheDir, "fgm_job_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val prefs = getSharedPreferences("engine_updates", MODE_PRIVATE)
            val lastUpdate = prefs.getLong("last_success", 0L)
            if (routeBackend == null && System.currentTimeMillis() - lastUpdate > 24L * 60 * 60 * 1000) {
                log("Controllo aggiornamento yt-dlp…")
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel._NIGHTLY)
                    prefs.edit().putLong("last_success", System.currentTimeMillis()).apply()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    log("Aggiornamento yt-dlp non riuscito; uso la versione installata.")
                }
                coroutineContext.ensureActive()
            }
            if (routeBackend == null && (site == DownloadSite.YOUTUBE || site == DownloadSite.FACEBOOK || site == DownloadSite.INSTAGRAM)) {
                val version = runCatching { probeEngineVersion() }.getOrNull()
                val native = applicationInfo.nativeLibraryDir
                val qjs = File(native, "libqjs.so").canExecute()
                val ffmpeg = File(native, "libffmpeg.so").canExecute()
                log("${site.display} · yt-dlp ${version ?: "versione non rilevata"}; " +
                    "QuickJS ${if (qjs) "presente" else "non rilevato"}; FFmpeg ${if (ffmpeg) "presente" else "non rilevato"}.")
            }
            log("${site.display} · analisi e download senza sessione del browser…")
            val result = try {
                routeBackend?.download(url, dir) ?: YoutubeDL.getInstance().execute(publicEngineRequest(url, dir), PROCESS_ID) { progress, _, _ ->
                    if (progress in 0f..100f) state.value = state.value.copy(
                        progress = progress / 100f,
                        message = "Download video: ${progress.toInt()}%"
                    )
                }
            } catch (e: com.yausername.youtubedl_android.YoutubeDLException) {
                coroutineContext.ensureActive()
                val issue = classifyEngineIssue(e.message)
                log(issue.display(site))
                val next = if (allowBrowserFallback) browserFallback(url, issue, System.nanoTime()) else null
                if (next != null) {
                    log("Proseguo sul post nel browser dell’app, senza trasferire i cookie al motore anonimo.")
                    pendingBrowserFallback.value = next
                } else if (site == DownloadSite.INSTAGRAM && issue.failure in setOf(EngineFailure.IG_EMPTY, EngineFailure.IG_AMBIGUOUS,
                        EngineFailure.AUTH, EngineFailure.TRANSFER_HTTP, EngineFailure.SITE_HTTP)) {
                    log("Se il Reel è accessibile al tuo account, puoi aprirlo in Firefox. Il motore anonimo non usa quella sessione.")
                }
                return@withContext
            }
            coroutineContext.ensureActive()
            val found = dir.listFiles()?.filter { it.isFile && it.length() > 0 }?.sortedBy { it.name } ?: emptyList()
            var saved = 0
            var candidates = 0
            found.forEach { file ->
                coroutineContext.ensureActive()
                val mime = when (file.extension.lowercase()) {
                    "mp4" -> "video/mp4"
                    "webm" -> "video/webm"
                    "mkv" -> "video/x-matroska"
                    "m4a" -> "audio/mp4"
                    else -> ""
                }
                if (mime.isNotEmpty()) {
                    candidates++
                    if (runCatching { export(file, mime) }.getOrDefault(false)) saved++
                }
            }
            if (saved > 0) log("Salvati $saved file in Download/FGMDownloaderNG")
            else {
                val issue = if (candidates > 0) EngineIssue(EngineFailure.STORAGE)
                else classifyEngineIssue(result.err).let {
                    if (it.failure == EngineFailure.UNKNOWN) EngineIssue(EngineFailure.NO_FILE) else it
                }
                log(issue.display(site))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun downloadImage(url: String) = withContext(Dispatchers.IO) {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        if (!Regex("""\.(png|jpe?g|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
            log("Per le immagini dirette inserisci un URL JPG, PNG o WebP.")
            return@withContext
        }
        log("Download immagine…")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
        }
        try {
            if (connection.responseCode !in 200..299) {
                log("Il server ha risposto: HTTP ${connection.responseCode}")
                return@withContext
            }
            val mime = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
            if (mime !in setOf("image/jpeg", "image/png", "image/webp")) {
                log("Risposta non riconosciuta come immagine: $mime")
                return@withContext
            }
            val ext = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "foto_${System.currentTimeMillis()}.$ext")
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/FGMDownloaderNG")
            }
            val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Memoria Downloads non accessibile")
            try {
                contentResolver.openOutputStream(target)?.use { out ->
                    connection.inputStream.use { input -> input.copyTo(out) }
                } ?: throw IllegalStateException("Impossibile scrivere il file")
                log("Foto salvata in Download/FGMDownloaderNG")
            } catch (e: Exception) {
                contentResolver.delete(target, null, null)
                throw e
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun export(source: File, mime: String): Boolean =
        publishDownload(this, source, source.name, mime) != null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
