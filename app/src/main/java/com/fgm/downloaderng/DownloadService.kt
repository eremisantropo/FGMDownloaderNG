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
import com.yausername.youtubedl_android.YoutubeDLException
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
    val logs: List<String> = emptyList(),
    val accountAction: AccountAction? = null,
    val requestId: Long = 0L,
    val webFallbackUrl: String? = null,
    val webSessionRetryUrl: String? = null,
    val webSessionRetryPage: String? = null
)

class DownloadService : Service() {
    companion object {
        const val ACTION_VIDEO = "com.fgm.downloaderng.DOWNLOAD_VIDEO"
        const val ACTION_IMAGES = "com.fgm.downloaderng.DOWNLOAD_IMAGES"
        const val ACTION_OFFERED_VIDEO = "com.fgm.downloaderng.DOWNLOAD_OFFERED_VIDEO"
        const val ACTION_OFFERED_WITH_SESSION = "com.fgm.downloaderng.DOWNLOAD_OFFERED_WITH_SESSION"
        const val ACTION_STOP = "com.fgm.downloaderng.STOP"
        const val EXTRA_URL = "url"
        const val EXTRA_DECLARED_PAGE = "declaredPage"
        const val EXTRA_REQUEST_ID = "requestId"
        // Android integration tests substitute remote replies; not configurable in production.
        @Volatile internal var instagramConnectionForTest: ((String) -> HttpURLConnection)? = null
        @Volatile internal var webConnectionForTest: ((String) -> HttpURLConnection)? = null
        @Volatile internal var genericVideoIssueForTest: ((String) -> EngineIssue?)? = null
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
            ACTION_VIDEO, ACTION_IMAGES, ACTION_OFFERED_VIDEO, ACTION_OFFERED_WITH_SESSION -> {
                if (currentJob?.isActive == true) return START_NOT_STICKY
                val rawUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
                if (DownloadPolicy.https(rawUrl) == null) {
                    log("Inserisci un link HTTPS valido")
                    stopSelf()
                    return START_NOT_STICKY
                }
                val sessionRetry = intent.action == ACTION_OFFERED_WITH_SESSION
                val offered = WebMediaOffer(rawUrl, intent.getStringExtra(EXTRA_DECLARED_PAGE))
                if (sessionRetry && (!BrowserOfferSession.eligible(offered) ||
                        state.value.webSessionRetryUrl != offered.url ||
                        state.value.webSessionRetryPage != offered.declaredByPage ||
                        state.value.requestId != intent.getLongExtra(EXTRA_REQUEST_ID, 0L))) {
                    startForeground(23, buildNotification())
                    log("Offerta con sessione non confermata o scaduta.")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForeground(23, buildNotification())
                state.value = state.value.copy(running = true, progress = 0f, accountAction = null,
                    requestId = intent.getLongExtra(EXTRA_REQUEST_ID, 0L), webFallbackUrl = null,
                    webSessionRetryUrl = null, webSessionRetryPage = null)
                val isVideo = intent.action == ACTION_VIDEO
                currentJob = serviceScope.launch {
                    try {
                        when {
                            sessionRetry -> downloadWebMediaWithSession(offered)
                            intent.action == ACTION_OFFERED_VIDEO -> downloadWebMedia(offered, attachment = true)
                            DownloadPolicy.isInstagram(rawUrl) -> InstagramDownloadEngine(
                                this@DownloadService, ::log,
                                { done -> state.value = state.value.copy(progress = done) },
                                ::downloadVideo, instagramConnectionForTest ?: ::openAnonymousDownload,
                                { url, http ->
                                    val kind = if (http == 401) EngineFailure.AUTH else EngineFailure.SITE_HTTP
                                    state.value = state.value.copy(accountAction = accountAction(url, EngineIssue(kind, http)))
                                }
                            ).download(rawUrl, photosOnly = !isVideo)
                            ThreadsPolicy.isThreads(rawUrl) -> ThreadsDownloadEngine(
                                this@DownloadService, ::log,
                                { done -> state.value = state.value.copy(progress = done) },
                                webConnectionForTest ?: ::openAnonymousDownload
                            ).download(rawUrl, photosOnly = !isVideo)
                            isVideo -> downloadVideo(rawUrl)
                            else -> downloadImage(rawUrl)
                        }
                    } catch (e: CancellationException) {
                        log("Operazione annullata")
                    } catch (_: java.net.SocketTimeoutException) {
                        log("Il sito non ha risposto in tempo. Riprova.")
                    } catch (_: Exception) {
                        log("Download non riuscito. Verifica che il link offra un file pubblico e riprova.")
                    } finally {
                        // Finish the old foreground request before exposing the next action.
                        // A newer start id must not be stopped by this request's cleanup.
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                        currentJob = null
                        state.value = state.value.copy(running = false)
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

    private suspend fun downloadWebMedia(offer: WebMediaOffer, attachment: Boolean, expectVideo: Boolean? = null) {
        log("Download del file multimediale…")
        val transfer = WebMediaTransfer(this, webConnectionForTest ?: ::openAnonymousDownload)
        when (val result = transfer.save(offer, "Web_${System.currentTimeMillis()}", attachment,
                expectedVideo = expectVideo)) {
            is WebMediaTransfer.Result.Saved -> log("File salvato in Download/FGMDownloaderNG")
            is WebMediaTransfer.Result.Rejected -> {
                log(result.message)
                // A 403, missing formats, an absent offer or protected media never opens this branch.
                if (result.httpStatus == 401 && result.failedUrl == offer.url && BrowserOfferSession.eligible(offer)) {
                    state.value = state.value.copy(webSessionRetryUrl = offer.url, webSessionRetryPage = offer.declaredByPage)
                    log("Il file offerto richiede accesso. Puoi confermare la sessione del browser per questo file.")
                }
            }
        }
    }

    private suspend fun downloadWebMediaWithSession(offer: WebMediaOffer) {
        if (!BrowserOfferSession.eligible(offer)) {
            log("Offerta con sessione non valida.")
            return
        }
        // Only this app's existing WebView session, only after the user chose this particular offer.
        // No cookie value goes through an Intent, logs, storage, another browser, or an external extractor.
        val cookie = withContext(Dispatchers.Main.immediate) {
            android.webkit.CookieManager.getInstance().getCookie(offer.url)
        }
        if (cookie.isNullOrBlank() || cookie.length > 32_768 || cookie.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            log("Sessione del browser non disponibile. Riapri il sito e accedi normalmente.")
            return
        }
        log("Download del file offerto con la sessione confermata…")
        val open = BrowserOfferSession.singleRequest(offer, cookie, webConnectionForTest ?: ::openAnonymousDownload)
        val transfer = WebMediaTransfer(this, open)
        when (val result = transfer.save(offer, "Web_${System.currentTimeMillis()}", attachmentRequired = true,
                expectedVideo = true, originLock = true)) {
            is WebMediaTransfer.Result.Saved -> log("File salvato in Download/FGMDownloaderNG")
            is WebMediaTransfer.Result.Rejected -> log(result.message)
        }
    }

    private fun reportVideoIssue(url: String, site: DownloadSite, issue: EngineIssue, version: String?) {
        log(issue.display(site) + (version?.let { " · yt-dlp $it" } ?: ""))
        val fallback = genericBrowserFallback(url, issue)
        state.value = state.value.copy(accountAction = accountAction(url, issue), webFallbackUrl = fallback)
        if (fallback != null) log("Motore web: apro la pagina per eventuali file offerti dal sito.")
    }

    private suspend fun downloadVideo(url: String) = withContext(Dispatchers.IO) {
        val site = downloadSite(url)
        // The isolated test intercepts only its reserved .invalid website; production never installs this hook.
        if (site == DownloadSite.OTHER && DownloadPolicy.https(url)?.host == "fixture.invalid") {
            genericVideoIssueForTest?.invoke(url)?.let { issue ->
                reportVideoIssue(url, site, issue, null)
                return@withContext
            }
        }
        if (!FGMApp.engineReady) {
            log("Motore video non pronto: ${FGMApp.engineError}")
            return@withContext
        }
        val dir = File(cacheDir, "fgm_job_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val prefs = getSharedPreferences("engine_updates", MODE_PRIVATE)
            val lastUpdate = prefs.getLong("last_success", 0L)
            if (System.currentTimeMillis() - lastUpdate > 24L * 60 * 60 * 1000) {
                log("Aggiornamento motore yt-dlp…")
                try {
                    val status = YoutubeDL.getInstance().updateYoutubeDL(
                        applicationContext, YoutubeDL.UpdateChannel._NIGHTLY
                    )
                    prefs.edit().putLong("last_success", System.currentTimeMillis()).apply()
                    log("Aggiornamento motore: $status")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Aggiornamento non riuscito; provo con il motore installato")
                }
                coroutineContext.ensureActive()
            }
            log("${site.display} · analisi e download senza sessione del browser…")
            fun reportEngineIssue(issue: EngineIssue) {
                val version = runCatching { probeEngineVersion() }.getOrNull()
                reportVideoIssue(url, site, issue, version)
            }
            val result = try {
                YoutubeDL.getInstance().execute(publicEngineRequest(url, dir), PROCESS_ID) { progress, _, _ ->
                    state.value = state.value.copy(
                        progress = (progress / 100f).coerceIn(0f, 1f),
                        message = "Download video: ${progress.toInt()}%"
                    )
                }
            } catch (e: YoutubeDLException) {
                coroutineContext.ensureActive()
                reportEngineIssue(classifyEngineIssue(e.message))
                return@withContext
            }
            coroutineContext.ensureActive()
            val found = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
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
                    if (export(file, mime)) saved++
                }
            }
            if (saved > 0) log("Salvati $saved file in Download/FGMDownloaderNG")
            else reportEngineIssue(if (candidates > 0) EngineIssue(EngineFailure.STORAGE)
                else classifyEngineIssue(result.err, processFailed = false))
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
