package com.fgm.downloaderng

import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Opt-in, one-pass live check of the exact public fixture link supplied for the project.
 * Separate from the normal offline unit tests. No account data, media URLs or media files
 * are logged; a block or missing metadata is reported as an unverified live result.
 */
class InstagramPublicProbeTest {
    @Test fun resolvesPublicCarouselFromRealPage() {
        assumeTrue("Live public check not enabled", System.getenv("FGM_LIVE_PUBLIC_CHECK") == "1")
        var current = "https://www.instagram.com/share/MI7IyeYsf"
        var post: DownloadPolicy.InstagramPost? = null
        repeat(5) {
            if (post != null) return@repeat
            post = DownloadPolicy.instagramPost(current)
            if (post != null) return@repeat
            assertTrue("Unexpected redirect outside Instagram", DownloadPolicy.isInstagram(current))
            val response = open(current)
            try {
                val status = response.responseCode
                println("Public share response: HTTP $status")
                assertTrue("Public share did not redirect (HTTP $status); no retry", status in setOf(301, 302, 303, 307, 308))
                val next = response.getHeaderField("Location")
                assertNotNull("Public share redirect missing target", next)
                current = URI(current).resolve(next!!).toString()
                assertTrue("Unexpected redirect outside Instagram", DownloadPolicy.isInstagram(current))
            } finally { response.disconnect() }
        }
        val target = post ?: DownloadPolicy.instagramPost(current)
        assertNotNull("No canonical public Instagram post found", target)
        val response = open(target!!.url)
        val html = try {
            val status = response.responseCode
            println("Public post response: HTTP $status")
            assertEquals("Public page unavailable; no retry", 200, status)
            response.inputStream.bufferedReader().use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(8192)
                while (out.length < 4_000_000) {
                    val n = reader.read(buffer, 0, minOf(buffer.size, 4_000_000 - out.length))
                    if (n < 0) break
                    out.append(buffer, 0, n)
                }
                out.toString()
            }
        } finally { response.disconnect() }
        val parsed = InstagramCarouselParser.parse(html, target.code)
        assertNotNull("Public page had no eligible post metadata; real carousel remains unverified", parsed)
        val plan = InstagramCarouselParser.plan(parsed!!, false)
        val available = plan.count { it.url != null }
        println("Public parser: ${plan.size} items, $available available; metadata only, no files downloaded")
        assertTrue("No complete public carousel metadata", plan.size > 1 &&
            available == plan.size && !InstagramCarouselParser.possiblyMore(parsed))
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 15000
        readTimeout = 20000
        setRequestProperty("Accept", "text/html")
    }
}
