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
import com.yausername.youtubedl_android.YoutubeDLRequest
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
                                    downloadVideo(post.url)
                                } else if (!isVideo) {
                                    log("Nessuna immagine Instagram disponibile. Nessun download video avviato.")
                                } else {
                                    log("Instagram non ha pubblicato i dati del carosello in questa risposta. Nessun elemento scaricato.")
                                }
                            }
                            isVideo -> downloadVideo(rawUrl)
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
        var current = url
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
                current = next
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
            log(if (result != null) "Instagram: carosello trovato nella pagina pubblica"
                else "Instagram: pagina pubblica senza metadati del carosello")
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
        var saved = 0
        val dir = File(cacheDir, "ig_" + System.currentTimeMillis()).apply { mkdirs() }
        try {
            for ((index, item) in plan.withIndex()) {
                try {
                    coroutineContext.ensureActive()
                    val url = item.url ?: continue
                    val request = anonymousConnection(url)
                    try {
                        if (request.responseCode != 200) continue
                        val mime = request.contentType.orEmpty().substringBefore(';').trim().lowercase()
                        val ext = if (item.video) {
                            if (mime == "video/mp4") "mp4" else continue
                        } else when (mime) {
                            "image/jpeg" -> "jpg"
                            "image/png" -> "png"
                            "image/webp" -> "webp"
                            else -> continue
                        }
                        val file = File(dir, "IG_" + post.code + "_" + item.position.toString().padStart(3, '0') + "." + ext)
                        copyFile(request, file)
                        if (file.length() > 0 && export(file, mime)) saved++
                    } finally { request.disconnect() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    log("Elemento Instagram ${item.position} non scaricato")
                } finally {
                    state.value = state.value.copy(progress = (index + 1f) / plan.size)
                }
            }
            log("Instagram: salvati $saved di ${plan.size} elementi richiesti. " +
                if (saved < plan.size) "Uno o più elementi non erano disponibili." else "Ordine indicato nei nomi dei file.")
        } finally { dir.deleteRecursively() }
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

    private suspend fun downloadVideo(url: String) = withContext(Dispatchers.IO) {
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
            log("Analisi e download video…")
            val request = YoutubeDLRequest(url).apply {
                if (DownloadPolicy.isInstagram(url)) {
                    addOption("-o", File(dir, "%(playlist_index)03d_%(id)s.%(ext)s").absolutePath)
                    addOption("--yes-playlist")
                    addOption("--ignore-errors")
                } else {
                    addOption("-o", File(dir, "%(title).100s_%(id)s.%(ext)s").absolutePath)
                    addOption("--no-playlist")
                }
                addOption("--restrict-filenames")
                addOption("-f", "bv*+ba/b")
                addOption("--merge-output-format", "mp4")
            }
            YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, _, _ ->
                state.value = state.value.copy(
                    progress = (progress / 100f).coerceIn(0f, 1f),
                    message = "Download video: ${progress.toInt()}%"
                )
            }
            coroutineContext.ensureActive()
            val found = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
            var saved = 0
            found.forEach { file ->
                coroutineContext.ensureActive()
                val mime = when (file.extension.lowercase()) {
                    "mp4" -> "video/mp4"
                    "webm" -> "video/webm"
                    "mkv" -> "video/x-matroska"
                    "m4a" -> "audio/mp4"
                    else -> ""
                }
                if (mime.isNotEmpty() && export(file, mime)) saved++
            }
            log(if (saved > 0) "Salvati $saved file in Download/FGMDownloaderNG"
                else "Nessun file video prodotto dal sito")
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

    private fun export(source: File, mime: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
            put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/FGMDownloaderNG")
        }
        val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return false
        return try {
            contentResolver.openOutputStream(target)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Destinazione non disponibile")
            contentResolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            contentResolver.delete(target, null, null)
            throw e
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
