package com.fgm.downloaderng

import android.content.Context
import kotlinx.coroutines.ensureActive
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import kotlin.coroutines.coroutineContext

internal object ThreadsPolicy {
    private val hosts = setOf("threads.com", "www.threads.com", "threads.net", "www.threads.net")
    private val post = Regex("^/@([A-Za-z0-9._]{1,64})/post/([A-Za-z0-9_-]{1,64})/?$")
    private val short = Regex("^/(t|share)/([A-Za-z0-9_-]{1,64})/?$")
    data class Target(val url: String, val code: String, val username: String?, val share: Boolean)

    fun isThreads(url: String): Boolean {
        val host = DownloadPolicy.https(url)?.host?.lowercase(Locale.ROOT) ?: return false
        return host in hosts
    }
    fun target(url: String): Target? {
        val uri = DownloadPolicy.https(url)?.takeIf { isThreads(url) } ?: return null
        val path = uri.rawPath.orEmpty()
        val host = uri.host.lowercase(Locale.ROOT)
        val match = post.matchEntire(path)
        if (match != null) {
            val user = match.groupValues[1]
            val code = match.groupValues[2]
            return Target("https://$host/@$user/post/$code", code, user, false)
        }
        val abbreviated = short.matchEntire(path) ?: return null
        val type = abbreviated.groupValues[1]
        val code = abbreviated.groupValues[2]
        return Target("https://$host/$type/$code" + if (type == "share" && uri.rawQuery != null) "?"+uri.rawQuery else "", code, null, type == "share")
    }
    /** WebView never interprets app-link intents. Only the original user-provided Threads
     * post can be opened, via a separate, explicit Android action. */
    enum class BrowserNavigation { ALLOW_HTTPS, BLOCK, OFFER_EXTERNAL }

    fun browserNavigation(original: String?, destination: String, mainFrame: Boolean): BrowserNavigation {
        if (original == null || target(original) == null) return BrowserNavigation.ALLOW_HTTPS
        if (DownloadPolicy.https(destination) != null) return BrowserNavigation.ALLOW_HTTPS
        val scheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(destination)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        return if (mainFrame && scheme in setOf("intent", "threads"))
            BrowserNavigation.OFFER_EXTERNAL else BrowserNavigation.BLOCK
    }

    /** Do not parse the page's intent URI, package, fallback URL or arbitrary extras. */
    fun externalPost(original: String?): String? = original?.let(::target)?.url

}

/** Normal first-party public page; no special crawler identity, private endpoint or cookie bridge. */
internal class ThreadsDownloadEngine(
    private val context: Context,
    private val report: (String) -> Unit,
    private val progress: (Float) -> Unit,
    private val open: (String) -> HttpURLConnection = ::openAnonymousDownload
) {
    suspend fun download(raw: String, photosOnly: Boolean) {
        val initial = ThreadsPolicy.target(raw) ?: run {
            report("Threads: inserisci il link di un post o una condivisione.")
            return
        }
        var target = initial
        var html: String? = null
        repeat(5) {
            if (html != null) return@repeat
            coroutineContext.ensureActive()
            val conn = open(target.url)
            try {
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "text/html")
                when (val status = conn.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        val next = conn.getHeaderField("Location")?.let {
                            runCatching { URI(target.url).resolve(it).toString() }.getOrNull()
                        }?.let(ThreadsPolicy::target)
                        if (next == null || !target.share && next.code != target.code ||
                            target.username != null && !target.username.equals(next.username, true)) {
                            report("Threads: reindirizzamento a un post non verificato.")
                            return
                        }
                        target = next
                    }
                    200 -> {
                        if (target.share) {
                            report("Threads: il link breve non ha restituito un post verificabile. Aprilo nel browser.")
                            return
                        }
                        val contents = StringBuilder()
                        conn.inputStream.bufferedReader().use { reader ->
                            val buffer = CharArray(8192)
                            while (contents.length < 4_000_000) {
                                coroutineContext.ensureActive()
                                val count = reader.read(buffer, 0, minOf(buffer.size, 4_000_000 - contents.length))
                                if (count < 0) break
                                contents.append(buffer, 0, count)
                            }
                        }
                        html = contents.toString()
                    }
                    else -> {
                        report("Threads: pagina non disponibile senza sessione (HTTP $status).")
                        return
                    }
                }
            } finally { conn.disconnect() }
        }
        val page = html
        if (page == null) {
            report("Threads: troppi reindirizzamenti.")
            return
        }
        val root = InstagramCarouselParser.parse(page, target.code)
        val item = root?.optJSONArray("items")?.optJSONObject(0)
        val username = item?.optJSONObject("user")?.optString("username")
            ?.ifBlank { null } ?: item?.optJSONObject("owner")?.optString("username")?.ifBlank { null }
        if (target.username != null && username != null && !target.username.equals(username, true)) {
            report("Threads: i metadati non corrispondono al post.")
            return
        }
        val plan = root?.let { InstagramCarouselParser.plan(it, photosOnly) }.orEmpty()
        if (plan.isEmpty() || plan.none { it.url != null }) {
            report("Threads: il sito non ha restituito media pubblici del post. Apri il post per eventuali file offerti.")
            return
        }
        val transfer = WebMediaTransfer(context, open)
        var saved = 0
        for ((index, media) in plan.withIndex()) {
            coroutineContext.ensureActive()
            val url = media.url?.takeIf(DownloadPolicy::instagramCdn)
            if (url != null) {
                val name = "Threads_${target.code}_${media.position.toString().padStart(3, '0')}"
                if (transfer.save(WebMediaOffer(url), name, attachmentRequired = false,
                        expectedVideo = media.video, originLock = true) is WebMediaTransfer.Result.Saved) saved++
            }
            progress((index + 1).toFloat() / plan.size)
        }
        report(if (saved == plan.size && root != null && !InstagramCarouselParser.possiblyMore(root))
            "Threads: salvati $saved di ${plan.size} elementi rilevati."
        else "Threads: download incompleto. Salvati $saved di ${plan.size} elementi rilevati.")
    }
}
