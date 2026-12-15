package com.fgm.downloaderng

import java.net.URI

internal enum class XHlsPlanIssue(val label: String) {
    LAYOUT("struttura HLS non supportata: varianti, tracce separate, segmenti parziali o discontinuità"),
    ORIGIN("almeno una risorsa esce dall’origine del manifest"),
    LIMIT("numero di segmenti oltre il limite di questa build")
}

internal data class XHlsPlan(val segments: List<URI>, val init: URI?) {
    val mime: String get() = if (init == null) "video/mp2t" else "video/mp4"
    val extension: String get() = if (init == null) "ts" else "mp4"
}

internal sealed interface XHlsPlanning {
    data class Accepted(val plan: XHlsPlan) : XHlsPlanning
    data class Rejected(val issue: XHlsPlanIssue) : XHlsPlanning
}

internal enum class LabMediaOrigin {
    X, INSTAGRAM;
    fun accepts(url: String): Boolean = when (this) {
        X -> isXDownloadOrigin(url)
        INSTAGRAM -> DownloadPolicy.instagramCdn(url)
    }
}

private val harmlessTags = setOf("#EXTM3U", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION",
    "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS",
    "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-ENDLIST")
private val mapPattern = Regex("""#EXT-X-MAP:URI="([^"]+)"""")
private val noKey = Regex("""#EXT-X-KEY:\s*METHOD=NONE""")

/** Plan a finite, single-rendition, unencrypted VOD. Only same-origin HTTPS URI references. */
internal fun planXHls(inspection: XHlsInspection, manifestUrl: String, origin: LabMediaOrigin = LabMediaOrigin.X): XHlsPlanning {
    fun reject(issue: XHlsPlanIssue) = XHlsPlanning.Rejected(issue)
    if (inspection.report != XHlsReport.VOD) return reject(XHlsPlanIssue.LAYOUT)
    val base = DownloadPolicy.https(manifestUrl)?.takeIf { origin.accepts(it.toString()) }
        ?: return reject(XHlsPlanIssue.ORIGIN)
    fun sameOrigin(reference: String): URI? {
        val next = runCatching { base.resolve(reference).normalize() }.getOrNull() ?: return null
        return DownloadPolicy.https(next.toString())?.takeIf {
            it.host.equals(base.host, true) && it.rawFragment == null
        }
    }

    var init: URI? = null
    var expectSegment = false
    var ended = false
    val segments = mutableListOf<URI>()
    for (line in inspection.lines) {
        if (line.isEmpty() || (line.startsWith("#") && !line.startsWith("#EXT"))) continue
        if (ended) return reject(XHlsPlanIssue.LAYOUT)
        when {
            line == "#EXT-X-ENDLIST" -> {
                if (expectSegment) return reject(XHlsPlanIssue.LAYOUT)
                ended = true
            }
            line.startsWith("#EXTINF:") -> {
                val duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                if (expectSegment || duration == null || !duration.isFinite() || duration < 0) return reject(XHlsPlanIssue.LAYOUT)
                expectSegment = true
            }
            line.startsWith("#EXT-X-MAP:") -> {
                val reference = mapPattern.matchEntire(line)?.groupValues?.get(1) ?: return reject(XHlsPlanIssue.LAYOUT)
                if (init != null || segments.isNotEmpty() || expectSegment) return reject(XHlsPlanIssue.LAYOUT)
                init = sameOrigin(reference) ?: return reject(XHlsPlanIssue.ORIGIN)
            }
            line.startsWith("#EXT-X-KEY:") -> if (!noKey.matches(line)) return reject(XHlsPlanIssue.LAYOUT)
            line.startsWith("#EXT") -> if (line.substringBefore(':') !in harmlessTags) return reject(XHlsPlanIssue.LAYOUT)
            else -> {
                if (!expectSegment) return reject(XHlsPlanIssue.LAYOUT)
                if (segments.size == 512) return reject(XHlsPlanIssue.LIMIT)
                segments.add(sameOrigin(line) ?: return reject(XHlsPlanIssue.ORIGIN))
                expectSegment = false
            }
        }
    }
    if (!ended || segments.isEmpty()) return reject(XHlsPlanIssue.LAYOUT)
    return XHlsPlanning.Accepted(XHlsPlan(segments, init))
}
