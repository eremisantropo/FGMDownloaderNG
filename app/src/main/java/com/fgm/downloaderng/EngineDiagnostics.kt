package com.fgm.downloaderng

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.Locale

internal enum class DownloadSite(val display: String) {
    YOUTUBE("YouTube"), FACEBOOK("Facebook"), X("X"), INSTAGRAM("Instagram"), THREADS("Threads"), OTHER("Video")
}
internal fun downloadSite(url: String): DownloadSite {
    val h = DownloadPolicy.https(url)?.host?.lowercase(Locale.ROOT) ?: return DownloadSite.OTHER
    fun belongs(domain: String) = h == domain || h.endsWith(".$domain")
    return when {
        belongs("youtube.com") || h == "youtu.be" || belongs("youtube-nocookie.com") -> DownloadSite.YOUTUBE
        belongs("facebook.com") || h == "fb.watch" || belongs("fb.com") -> DownloadSite.FACEBOOK
        belongs("x.com") || belongs("twitter.com") -> DownloadSite.X
        belongs("instagram.com") -> DownloadSite.INSTAGRAM
        ThreadsPolicy.isThreads(url) -> DownloadSite.THREADS
        else -> DownloadSite.OTHER
    }
}

internal enum class EngineFailure(val label: String) {
    SITE_CHECK("accesso: il sito richiede una verifica anti-automazione"),
    IG_NO_VIDEO("estrazione: yt-dlp non ha trovato un video nel post"),
    IG_THROTTLED("accesso: Instagram segnala un limite alle richieste anonime"),
    IG_EMPTY("estrazione: Instagram ha restituito dati multimediali vuoti nella richiesta anonima"),
    IG_AMBIGUOUS("accesso: Instagram non ha fornito i dati; yt-dlp non distingue tra accesso richiesto, limite e post non disponibile"),
    AGE_REQUIRED("accesso: il motore segnala una verifica dell’età"),
    AUTH("accesso: il sito richiede una sessione nel contesto della richiesta"),
    UNAVAILABLE("accesso: video privato, rimosso o non disponibile"),
    PROTECTION("accesso: il motore segnala protezione DRM"),
    JS("estrazione: runtime JavaScript o componente EJS non operativo"),
    FORMAT("estrazione: nessun formato richiesto disponibile"),
    UNSUPPORTED("estrazione: URL o sito non riconosciuto"),
    EXTRACTOR("estrazione: il motore non ha ricavato i dati del video"),
    TRANSFER_HTTP("trasferimento: il server del video ha rifiutato la richiesta"),
    SITE_HTTP("accesso: il server ha rifiutato la richiesta, fase non determinata"),
    NETWORK("rete: connessione, DNS, certificato o tempo di attesa"),
    MUX("conversione: errore durante l’unione audio/video con FFmpeg"),
    ENGINE("motore: il processo locale non si è avviato correttamente"),
    NO_ERROR_DETAILS("motore: uscita con errore senza dettagli da yt-dlp"),
    NO_FILE("nessun file multimediale valido prodotto"),
    STORAGE("salvataggio: il file è stato prodotto ma non pubblicato in Download"),
    UNKNOWN("motore: yt-dlp ha restituito un errore non riconosciuto")
}
internal data class EngineIssue(val failure: EngineFailure, val http: Int? = null) {
    fun display(site: DownloadSite): String =
        "${site.display} · ${failure.label}" + (http?.let { " (HTTP $it)" } ?: "")
}

/** A normal browser visit may discover an independently, explicitly offered file.
 * Never retry or alter a denied resource, and do not route named platforms or DRM/age checks here. */
internal fun genericBrowserFallback(url: String, issue: EngineIssue): String? {
    if (DownloadPolicy.https(url) == null || downloadSite(url) != DownloadSite.OTHER) return null
    return url.takeIf {
        issue.failure in setOf(EngineFailure.FORMAT, EngineFailure.UNSUPPORTED,
            EngineFailure.EXTRACTOR, EngineFailure.NO_FILE) ||
            issue.failure in setOf(EngineFailure.SITE_HTTP, EngineFailure.TRANSFER_HTTP) &&
                issue.http == 403
    }
}

/** Library stderr may contain credentials, URLs, paths and filenames. Return only fixed labels and numeric HTTP codes. */
internal fun classifyEngineIssue(raw: String?, processFailed: Boolean = true): EngineIssue {
    val text = raw.orEmpty().takeLast(96_000).lowercase(Locale.ROOT)
    val errorLines = text.lineSequence().filter { it.trimStart().startsWith("error:") }.joinToString("\n")
    val error = errorLines.ifEmpty { text }
    fun has(vararg patterns: String) = patterns.any(error::contains)
    fun any(vararg patterns: String) = patterns.any(text::contains)
    val status = Regex("""http(?: error| status(?: code)?)?\s*[:=]?\s*(40[134]|410|429|5[0-9]{2})\b""")
        .findAll(error).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
    val failure = when {
        text.isBlank() -> if (processFailed) EngineFailure.NO_ERROR_DETAILS else EngineFailure.NO_FILE
        has("confirm you’re not a bot", "confirm you're not a bot", "captcha", "automated queries", "unusual traffic") -> EngineFailure.SITE_CHECK
        any("have exceeded the rate-limit for accessing posts anonymously") && (
            has("instagram sent an empty media response", "instagram returned an empty media response",
                "requested content is not available, rate-limit reached or login required",
                "there is no video in this post") || !processFailed
            ) -> EngineFailure.IG_THROTTLED
        has("there is no video in this post") -> EngineFailure.IG_NO_VIDEO
        has("instagram sent an empty media response", "instagram returned an empty media response") -> EngineFailure.IG_EMPTY
        has("requested content is not available, rate-limit reached or login required") -> EngineFailure.IG_AMBIGUOUS
        has("drm protected", "drm-protected", "protected by drm") -> EngineFailure.PROTECTION
        has("confirm your age", "verify your age", "age-restricted", "age restricted", "age verification required") -> EngineFailure.AGE_REQUIRED
        has("login required", "requires login", "sign in to view", "log in to watch", "authentication required") ||
            status == 401 -> EngineFailure.AUTH
        has("private video", "video is private", "video unavailable", "video is unavailable", "video has been removed") -> EngineFailure.UNAVAILABLE
        has("ffmpeg not found", "ffmpeg exited", "postprocessing:", "merging formats into one file", "ffprobe and ffmpeg not found") -> EngineFailure.MUX
        has("no supported javascript runtime", "no javascript runtime", "ejs scripts", "challenge solving failed",
            "failed to execute quickjs") -> EngineFailure.JS
        status != null && has("unable to download video data", "unable to download fragment", "unable to download audio data") -> EngineFailure.TRANSFER_HTTP
        status != null -> EngineFailure.SITE_HTTP
        has("requested format is not available", "no video formats found") ->
            if (any("no supported javascript runtime could be found", "challenge solving failed", "ejs solver"))
                EngineFailure.JS else EngineFailure.FORMAT
        has("unsupported url", "no suitable extractor") -> EngineFailure.UNSUPPORTED
        has("unable to extract", "cannot parse", "unable to parse") -> EngineFailure.EXTRACTOR
        has("timed out", "certificate verify failed", "unable to resolve", "connection refused", "temporary failure in name resolution") -> EngineFailure.NETWORK
        has("cannot run program", "permission denied", "exec format error", "process id already exists") -> EngineFailure.ENGINE
        else -> if (processFailed) EngineFailure.UNKNOWN else EngineFailure.NO_FILE
    }
    return EngineIssue(failure, status)
}

private val engineVersion = Regex("""^\d{4}\.\d{2}\.\d{2}(?:\.\d+)?(?:[+-][A-Za-z0-9._-]{1,32})?$""")
internal fun sanitizedEngineVersion(raw: String): String? =
    raw.lineSequence().map(String::trim).firstOrNull(engineVersion::matches)

internal fun probeEngineVersion(): String? {
    val request = YoutubeDLRequest(emptyList<String>()).apply { addOption("--version") }
    val response = YoutubeDL.getInstance().execute(request, "fgm-version-${System.nanoTime()}")
    return sanitizedEngineVersion(response.out)
}

internal fun publicEngineRequest(url: String, directory: File): YoutubeDLRequest = YoutubeDLRequest(url).apply {
    if (DownloadPolicy.isInstagram(url)) {
        addOption("-o", File(directory, "%(playlist_index)03d_%(id)s.%(ext)s").absolutePath)
        addOption("--yes-playlist")
        addOption("--ignore-errors")
    } else {
        addOption("-o", File(directory, "%(title).100s_%(id)s.%(ext)s").absolutePath)
        addOption("--no-playlist")
    }
    addOption("--restrict-filenames")
    addOption("-f", "bv*+ba/b")
    addOption("--merge-output-format", "mp4")
}
