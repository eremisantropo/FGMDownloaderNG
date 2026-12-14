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
            ACTION_VIDEO, ACTION_IMAGES -> {
                if (currentJob?.isActive == true) return START_NOT_STICKY
                val rawUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
                if (!rawUrl.startsWith("https://")) {
                    log("Inserisci un link HTTPS valido")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForeground(23, buildNotification())
                state.value = state.value.copy(running = true, progress = 0f)
                val isVideo = intent.action == ACTION_VIDEO
                currentJob = serviceScope.launch {
                    try {
                        if (isInstagram(rawUrl)) {
                            val resolved = resolveInstagramShare(rawUrl)
                            val count = downloadInstagramMedia(resolved, isVideo)
                            if (count == 0) {
                                if (isVideo) {
                                    log("Nessun elemento Instagram trovato; provo il motore video")
                                    downloadVideo(resolved)
                                } else {
                                    log("Nessuna immagine Instagram disponibile. Nessun download video avviato.")
                                }
                            }
                        } else if (isVideo) downloadVideo(rawUrl) else downloadImage(rawUrl)
                    } catch (e: CancellationException) {
                        log("Operazione annullata")
                    } catch (e: Exception) {
                        log("Errore: ${e.message ?: e.javaClass.simpleName}")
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

    private fun isInstagram(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        return host == "instagram.com" || host.endsWith(".instagram.com")
    }

    private fun resolveInstagramShare(url: String): String {
        var current = url
        repeat(8) {
            val uri = URI(current)
            if (!isInstagram(current) || uri.scheme != "https") return url
            if (Regex("^/(?:p|reel|tv)/[A-Za-z0-9_-]+").containsMatchIn(uri.path.orEmpty())) return current
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
                val cookies = android.webkit.CookieManager.getInstance().getCookie(current).orEmpty()
                if (cookies.isNotBlank()) setRequestProperty("Cookie", cookies)
            }
            try {
                if (connection.responseCode !in 300..399) return current
                val location = connection.getHeaderField("Location") ?: return current
                val next = uri.resolve(location).toString()
                if (!isInstagram(next) || URI(next).scheme != "https") return current
                current = next
            } finally { connection.disconnect() }
        }
        return current
    }

    // Public page metadata fallback: no authentication or private API requests.
    private fun publicInstagramMetadata(shortcode: String): org.json.JSONObject? {
        val connection = (URL("https://www.instagram.com/p/$shortcode/").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", "text/html")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
        }
        try {
            if (connection.responseCode != 200) return null
            val html = connection.inputStream.bufferedReader().use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(8192)
                while (out.length < 4000000) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    out.append(buffer, 0, n)
                }
                out.toString()
            }
            fun find(value: Any?, depth: Int): org.json.JSONObject? {
                if (depth > 40) return null
                when (value) {
                    is org.json.JSONObject -> {
                        if ((value.optString("shortcode") == shortcode || value.optString("code") == shortcode) &&
                            (value.has("carousel_media") || value.has("edge_sidecar_to_children")) &&
                            !value.optBoolean("is_private") && !value.optBoolean("is_age_restricted")) return value
                        val keys = value.keys()
                        while (keys.hasNext()) find(value.opt(keys.next()), depth + 1)?.let { return it }
                    }
                    is org.json.JSONArray -> for (i in 0 until value.length()) {
                        find(value.opt(i), depth + 1)?.let { return it }
                    }
                }
                return null
            }
            val scripts = Regex("""<script\b[^>]*type\s*=\s*["']application/json["'][^>]*>(.*?)</script>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            for (match in scripts.findAll(html)) {
                val json = runCatching { org.json.JSONTokener(match.groupValues[1]).nextValue() }.getOrNull()
                find(json, 0)?.let { return org.json.JSONObject().put("items", org.json.JSONArray().put(it)) }
            }
            return null
        } catch (e: Exception) {
            log("Instagram: metadati pubblici non disponibili")
            return null
        } finally { connection.disconnect() }
    }

    private suspend fun downloadInstagramMedia(url: String, isVideo: Boolean): Int = withContext(Dispatchers.IO) {
        val path = URI(url).path.orEmpty()
        val shortcode = Regex("^/(?:p|reel|tv)/([A-Za-z0-9_-]+)").find(path)?.groupValues?.get(1)
            ?: return@withContext 0
        val cookies = android.webkit.CookieManager.getInstance()
            .getCookie("https://www.instagram.com/").orEmpty()
        val connection = (URL("https://www.instagram.com/p/$shortcode/?__a=1&__d=dis").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android 13; Mobile) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
            setRequestProperty("Accept", "application/json")
            if (cookies.isNotBlank()) setRequestProperty("Cookie", cookies)
            val csrf = cookies.split(";").map { it.trim() }.firstOrNull { it.startsWith("csrftoken=") }?.substringAfter("=")
            if (!csrf.isNullOrBlank()) setRequestProperty("X-CSRFToken", csrf)
            setRequestProperty("Referer", "https://www.instagram.com/")
        }
        val root = try {
            if (connection.responseCode !in 200..299) {
                log("Instagram: risposta HTTP ${connection.responseCode}")
                publicInstagramMetadata(shortcode) ?: return@withContext 0
            } else org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Instagram: risposta multimediale non disponibile; verifico metadati pubblici")
            publicInstagramMetadata(shortcode) ?: return@withContext 0
        } finally { connection.disconnect() }
        val item = root.optJSONArray("items")?.optJSONObject(0)
            ?: root.optJSONObject("graphql")?.optJSONObject("shortcode_media")
            ?: return@withContext 0
        val children = item.optJSONArray("carousel_media")
        val edges = item.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        val nodes = when {
            children != null -> (0 until children.length()).mapNotNull { children.optJSONObject(it) }
            edges != null -> (0 until edges.length()).mapNotNull { edges.optJSONObject(it)?.optJSONObject("node") }
            else -> listOf(item)
        }
        if (nodes.isEmpty()) return@withContext 0
        var saved = 0
        val dir = File(cacheDir, "ig_" + System.currentTimeMillis()).apply { mkdirs() }
        try {
            for ((index, node) in nodes.withIndex()) {
                coroutineContext.ensureActive()
                val video = node.optJSONArray("video_versions")?.optJSONObject(0)?.optString("url").orEmpty()
                    .ifBlank { node.optString("video_url") }
                val photo = node.optJSONObject("image_versions2")?.optJSONArray("candidates")?.optJSONObject(0)?.optString("url").orEmpty()
                    .ifBlank { node.optString("display_url") }
                val media = if (isVideo) video.ifBlank { photo } else if (video.isBlank()) photo else ""
                if (!media.startsWith("https://")) continue
                val host = URI(media).host.orEmpty().lowercase()
                if (!(host.endsWith(".cdninstagram.com") || host.endsWith(".fbcdn.net"))) continue
                val request = (URL(media).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                try {
                    if (request.responseCode !in 200..299) continue
                    val mime = request.contentType.orEmpty().substringBefore(';').trim().lowercase()
                    val ext = when (mime) {
                        "video/mp4" -> "mp4"
                        "image/jpeg" -> "jpg"
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        else -> continue
                    }
                    val file = File(dir, "IG_" + shortcode + "_" + (index + 1).toString().padStart(3, '0') + "." + ext)
                    request.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    coroutineContext.ensureActive()
                    if (export(file, mime)) saved++
                    state.value = state.value.copy(progress = (index + 1f) / nodes.size)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { log("Elemento Instagram " + (index + 1) + " non scaricato") }
                finally { request.disconnect() }
            }
            if (saved > 0) log("Instagram: salvati $saved di ${nodes.size} elementi")
            else log("Instagram: nessun elemento salvato")
            saved
        } finally { dir.deleteRecursively() }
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
            val cookieFile = File(dir, "session.txt")
            val host = URI(url).host.orEmpty().lowercase()
            if (host == "instagram.com" || host.endsWith(".instagram.com")) {
                val cookies = android.webkit.CookieManager.getInstance()
                    .getCookie("https://www.instagram.com/").orEmpty()
                val rows = cookies.split(";").mapNotNull { item ->
                    val name = item.substringBefore("=").trim()
                    val value = item.substringAfter("=", "").trim()
                    if (!name.matches(Regex("[A-Za-z0-9_.-]+")) ||
                        value.isEmpty() || value.any { it == '\t' || it == '\n' || it == '\r' }) null
                    else listOf("www.instagram.com", "FALSE", "/", "TRUE", "0", name, value).joinToString("\t")
                }
                if (rows.isNotEmpty()) {
                    cookieFile.writeText("# Netscape HTTP Cookie File\n" + rows.joinToString("\n") + "\n")
                    log("Sessione Instagram del browser disponibile")
                }
            }
            val request = YoutubeDLRequest(url).apply {
                if (cookieFile.exists()) addOption("--cookies", cookieFile.absolutePath)
                if (isInstagram(url)) {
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
            put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/FGMDownloaderNG")
        }
        val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return false
        return try {
            contentResolver.openOutputStream(target)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Destinazione non disponibile")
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
