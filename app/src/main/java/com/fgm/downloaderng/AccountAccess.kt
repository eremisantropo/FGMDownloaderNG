package com.fgm.downloaderng

import java.util.Locale

/** Sanitized navigation only. Neither the engine nor this routing object handles credentials. */
enum class AccountProvider(val label: String) {
    INSTAGRAM("Instagram"), X("X"), YOUTUBE("YouTube")
}
enum class AccountReason { AGE, SIGN_IN, UNCONFIRMED }
data class AccountAction(val provider: AccountProvider, val url: String, val reason: AccountReason) {
    val button: String get() = when (reason) {
        AccountReason.AGE -> "Verifica su ${provider.label}"
        AccountReason.SIGN_IN -> "Accedi su ${provider.label}"
        AccountReason.UNCONFIRMED -> "Apri post su ${provider.label}"
    }
}

private val xStatus = Regex("^/(?:[A-Za-z0-9_]{1,50}|i/web)/status/([0-9]{1,24})(?:/video/[1-9][0-9]*)?/?$")
private val ytId = Regex("[A-Za-z0-9_-]{11}")
private val ytPath = Regex("^/(?:shorts|live|embed)/([A-Za-z0-9_-]{11})/?$")
internal fun canonicalAccountPost(raw: String, platform: AccountProvider): String? {
    val uri = DownloadPolicy.https(raw) ?: return null
    val host = uri.host.lowercase(Locale.ROOT)
    val path = uri.rawPath.orEmpty()
    return when (platform) {
        AccountProvider.INSTAGRAM -> DownloadPolicy.instagramPost(raw)?.url
        AccountProvider.X -> {
            if (DownloadPolicy.accountUrl(raw, false) == null) return null
            val id = xStatus.matchEntire(path)?.groupValues?.get(1) ?: return null
            val owner = path.split('/').getOrNull(1).orEmpty()
            if (owner == "i") "https://x.com/i/web/status/$id" else "https://x.com/$owner/status/$id"
        }
        AccountProvider.YOUTUBE -> {
            val id = when (host) {
                "youtu.be" -> path.trim('/').takeIf(ytId::matches)
                "youtube.com", "www.youtube.com", "m.youtube.com" -> if (path == "/watch") {
                    uri.rawQuery.orEmpty().split('&').filter { it.startsWith("v=") }
                        .singleOrNull()?.substring(2)?.takeIf(ytId::matches)
                } else ytPath.matchEntire(path)?.groupValues?.get(1)
                else -> null
            }
            id?.let { "https://www.youtube.com/watch?v=$it" }
        }
    }
}

internal fun sameAccountPost(first: String, second: String, provider: AccountProvider): Boolean =
    when (provider) {
        AccountProvider.X -> first.substringAfterLast('/') == second.substringAfterLast('/')
        AccountProvider.INSTAGRAM -> first.trimEnd('/').substringAfterLast('/') == second.trimEnd('/').substringAfterLast('/')
        AccountProvider.YOUTUBE -> first == second
    }

internal fun accountAction(url: String, issue: EngineIssue): AccountAction? {
    val provider = when (downloadSite(url)) {
        DownloadSite.INSTAGRAM -> AccountProvider.INSTAGRAM
        DownloadSite.X -> AccountProvider.X
        DownloadSite.YOUTUBE -> AccountProvider.YOUTUBE
        else -> return null
    }
    val reason = when (issue.failure) {
        EngineFailure.AGE_REQUIRED -> AccountReason.AGE
        EngineFailure.AUTH -> AccountReason.SIGN_IN
        EngineFailure.IG_AMBIGUOUS, EngineFailure.IG_EMPTY, EngineFailure.UNKNOWN,
        EngineFailure.NO_FILE, EngineFailure.IG_NO_VIDEO, EngineFailure.NO_ERROR_DETAILS ->
            if (provider != AccountProvider.YOUTUBE) AccountReason.UNCONFIRMED else return null
        EngineFailure.SITE_HTTP -> if (provider != AccountProvider.YOUTUBE && issue.http == 403)
            AccountReason.UNCONFIRMED else return null
        else -> return null
    }
    return canonicalAccountPost(url, provider)?.let { AccountAction(provider, it, reason) }
}

internal data class SessionVideo(val mime: String, val length: Long?) {
    val extension get() = if (mime == "video/mp4") "mp4" else "webm"
    fun validSignature(prefix: ByteArray): Boolean = prefix.size >= 12 && if (mime == "video/mp4")
        prefix.copyOfRange(4, 8).contentEquals("ftyp".encodeToByteArray())
    else prefix.copyOfRange(0, 4).contentEquals(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()))
}

/** Consumes only a response already handed to the app by the browser; it issues no network request. */
internal fun sessionVideo(provider: AccountProvider, displayed: String?, requested: String?,
                          uri: String, status: Int, headers: Map<String, String>, fixture: Boolean = false,
                          postDocument: String? = null): SessionVideo? {
    val blob = uri.startsWith("blob:")
    fun header(name: String) = headers.entries.singleOrNull { it.key.equals(name, true) }?.value
    if (headers.keys.any { it.equals("Content-Range", true) }) return null
    val expectedStatus = when {
        !blob -> status == 200
        fixture -> status == 0 || status == 200
        else -> status == 0 // browser-local blob, not a network response
    }
    if (!expectedStatus) return null
    if (!fixture) {
        if (displayed == null || requested != null && !sameAccountPost(displayed, requested, provider)) return null
        if (blob) {
            // Only the browser's real external download from the requested post, never an inline blob.
            val doc = postDocument?.let(DownloadPolicy::https) ?: return null
            val blobUrl = DownloadPolicy.https(uri.removePrefix("blob:")) ?: return null
            if (provider == AccountProvider.YOUTUBE || requested == null ||
                canonicalAccountPost(doc.toString(), provider)?.let { sameAccountPost(it, requested, provider) } != true ||
                !doc.host.equals(blobUrl.host, true) || doc.port != blobUrl.port ||
                blobUrl.rawQuery != null || blobUrl.rawFragment != null ||
                !Regex("/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}").matches(blobUrl.rawPath.orEmpty()) ||
                !DownloadPolicy.isAttachment(header("Content-Disposition").orEmpty())) return null
        } else {
            val host = DownloadPolicy.https(uri)?.host?.lowercase(Locale.ROOT) ?: return null
            val originOk = when (provider) {
                AccountProvider.INSTAGRAM -> DownloadPolicy.isInstagram(uri) || DownloadPolicy.instagramCdn(uri)
                AccountProvider.X -> DownloadPolicy.accountUrl(uri, false) != null || host == "video.twimg.com"
                AccountProvider.YOUTUBE -> false // official external browser, no stream or session bridge
            }
            if (!originOk) return null
        }
    }
    val declared = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    val mime = DownloadPolicy.videoMime(declared) ?: if (declared == "application/octet-stream") {
        val disposition = header("Content-Disposition") ?: return null
        if (!DownloadPolicy.isAttachment(disposition)) return null
        val name = Regex("""(?:^|;)\s*filename\s*=\s*(?:"([^";]+)"|([^";]+))""", RegexOption.IGNORE_CASE)
            .find(disposition)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }
            ?.trim()?.lowercase(Locale.ROOT)
        when {
            name?.endsWith(".mp4") == true -> "video/mp4"
            name?.endsWith(".webm") == true -> "video/webm"
            else -> return null
        }
    } else return null
    val length = header("Content-Length")?.let { it.trim().toLongOrNull()?.takeIf { n -> n in 1..SESSION_VIDEO_LIMIT } ?: return null }
    return SessionVideo(mime, length)
}

internal const val BROWSER_TRANSFER_OUTCOME = "browserTransferOutcome"

internal enum class BrowserTransferOutcome(val message: String) {
    NO_OFFER("Il browser non ha consegnato un file da salvare durante questa visita."),
    UNSUPPORTED("Il browser ha consegnato una risposta non utilizzabile come file video."),
    OFFERED("Il browser ha consegnato un file, ma il salvataggio non è stato confermato."),
    SAVING("Salvataggio avviato. Controlla la cartella Download."),
    FAILED("Il trasferimento o la verifica del file non sono riusciti."),
    SAVED("File video salvato in Download/FGMDownloaderNG.")
}

internal const val SESSION_VIDEO_LIMIT = 1024L * 1024L * 1024L

/** A second explicit Scarica authorizes one complete attachment in the same post's browser. */
internal fun canSaveRequestedAttachment(entry: String?, samePost: Boolean, http: Int,
                                        disposition: String?, notStarted: Boolean): Boolean =
    entry == "retry" && samePost && http == 200 && notStarted && DownloadPolicy.isAttachment(disposition)
