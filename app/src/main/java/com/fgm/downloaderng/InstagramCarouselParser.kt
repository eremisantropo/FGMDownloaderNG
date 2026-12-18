package com.fgm.downloaderng

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal object InstagramCarouselParser {
    data class Media(val position: Int, val url: String?, val video: Boolean)

    private val scripts = Regex(
        """<script\b([^>]*)>(.*?)</script\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val jsonType = Regex("""(?:^|\s)type\s*=\s*["']application/json["']""", RegexOption.IGNORE_CASE)
    private val sjsAttribute = Regex("""(?:^|\s)data-sjs(?:\s*=|\s|$)""", RegexOption.IGNORE_CASE)

    // Instagram's shortcode represents an integer in a URL-safe base-64 alphabet.
    // Compare the exact decimal string; never use a fuzzy substring or an unrelated post.
    private fun decimalMediaId(shortcode: String): String? {
        if (shortcode.length !in 1..64) return null
        val digits = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var value = java.math.BigInteger.ZERO
        for (c in shortcode) {
            val digit = digits.indexOf(c)
            if (digit < 0) return null
            value = value.shiftLeft(6).or(java.math.BigInteger.valueOf(digit.toLong()))
        }
        return value.toString()
    }

    private const val PUBLIC_VARIANT = "if_not_gated_logged_out"

    private fun gatedBranch(key: String): Boolean {
        val normalized = key.lowercase(java.util.Locale.ROOT)
        return normalized != PUBLIC_VARIANT && normalized.startsWith("if_") &&
            (normalized.contains("gated") || normalized.contains("restricted") ||
                normalized.contains("logged_in"))
    }

    private fun restricted(node: JSONObject): Boolean =
        node.optBoolean("is_private") || node.optBoolean("is_age_restricted") ||
            node.optJSONObject("owner")?.optBoolean("is_private") == true ||
            node.optJSONObject("user")?.optBoolean("is_private") == true ||
            node.optBoolean("requires_login") || node.optBoolean("is_gated")

    private fun edges(node: JSONObject) =
        node.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")

    private fun childCount(node: JSONObject): Int =
        maxOf(node.optJSONArray("carousel_media")?.length() ?: 0, edges(node)?.length() ?: 0)

    fun isCollection(node: JSONObject): Boolean = node.optInt("media_type") == 8 ||
        node.optString("__typename") == "GraphSidecar" || node.optJSONArray("carousel_media") != null ||
        node.optJSONObject("edge_sidecar_to_children") != null || node.optInt("carousel_media_count") > 0

    private fun declaredSize(node: JSONObject): Int = maxOf(
        node.optInt("carousel_media_count"),
        node.optJSONObject("edge_sidecar_to_children")?.optInt("count") ?: 0
    )

    fun possiblyMore(root: JSONObject): Boolean = root.optBoolean("possibly_more")

    fun parse(html: String, shortcode: String): JSONObject? {
        var best: JSONObject? = null
        var bestRank = -1
        var expected = 0
        var deny = false
        val mediaId = decimalMediaId(shortcode)
        fun visit(value: Any?, depth: Int, publicVariant: Boolean, requirePublicVariant: Boolean) {
            if (depth > 40) return
            when (value) {
                is JSONObject -> {
                    val textMatch = value.optString("shortcode") == shortcode || value.optString("code") == shortcode
                    // Numeric-only metadata is accepted only from the page's explicit logged-out,
                    // non-gated variant. This is not a request to an authenticated/private API.
                    val numericMatch = publicVariant && mediaId != null &&
                        (value.optString("shortcode").isBlank() || value.optString("shortcode") == shortcode) &&
                        (value.optString("code").isBlank() || value.optString("code") == shortcode) &&
                        (value.optString("pk") == mediaId || value.optString("id") == mediaId)
                    val matches = (!requirePublicVariant || publicVariant) && (textMatch || numericMatch)
                    if (restricted(value)) {
                        if (matches) deny = true
                        return
                    }
                    val collection = isCollection(value)
                    if (matches && (collection || value.has("display_url") || value.has("image_versions2") ||
                                value.has("video_url") || value.has("video_versions"))) {
                        if (collection) expected = maxOf(expected, declaredSize(value), childCount(value))
                        // A preview can precede a richer representation of the very same post.
                        val rank = if (collection) {
                            val probe = JSONObject().put("items", JSONArray().put(value))
                            val available = plan(probe, false).count { it.url != null }
                            1000 + available * 101 + childCount(value).coerceAtMost(100)
                        } else if (firstPublic(value.optJSONArray("video_versions")) != null ||
                            publicUrl(value.optString("video_url")) != null) 1 else 0
                        if (rank > bestRank) {
                            best = value
                            bestRank = rank
                        }
                    }
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (gatedBranch(key)) continue
                        visit(value.opt(key), depth + 1, publicVariant || key == PUBLIC_VARIANT, requirePublicVariant)
                    }
                }
                is JSONArray -> for (i in 0 until value.length())
                    visit(value.opt(i), depth + 1, publicVariant, requirePublicVariant)
            }
        }
        for (match in scripts.findAll(html)) {
            val attributes = match.groupValues[1]
            val legacyJson = jsonType.containsMatchIn(attributes)
            val sjs = sjsAttribute.containsMatchIn(attributes)
            if (!legacyJson && !sjs) continue
            val json = runCatching { JSONTokener(match.groupValues[2]).nextValue() }.getOrNull()
            visit(json, 0, false, !legacyJson)
        }
        if (deny) return null
        val node = best ?: return null
        val more = expected > 100 || node.optJSONObject("edge_sidecar_to_children")
            ?.optJSONObject("page_info")?.optBoolean("has_next_page") == true
        return JSONObject().put("items", JSONArray().put(node))
            .put("expected_count", expected.coerceAtMost(100)).put("possibly_more", more)
    }

    fun plan(root: JSONObject, photosOnly: Boolean, reel: Boolean = false): List<Media> {
        val item = root.optJSONArray("items")?.optJSONObject(0) ?: return emptyList()
        if (restricted(item)) return emptyList()
        val media = item.optJSONArray("carousel_media")
        val edges = edges(item)
        val preferMedia = (media?.length() ?: 0) >= (edges?.length() ?: 0)
        val collection = isCollection(item)
        val size = if (collection) maxOf(childCount(item), root.optInt("expected_count")).coerceIn(0, 100) else 1
        return (0 until size).mapNotNull { i ->
            val node = when {
                collection && preferMedia -> media?.optJSONObject(i)
                collection -> edges?.optJSONObject(i)?.optJSONObject("node")
                else -> item
            }
            if (node == null || restricted(node)) return@mapNotNull Media(i + 1, null, false)
            val bestVideo = firstPublic(node.optJSONArray("video_versions")) ?: publicUrl(node.optString("video_url"))
            val isVideo = (reel && !collection) || node.optBoolean("is_video") || node.optInt("media_type") == 2 ||
                node.optString("__typename") == "GraphVideo" || node.optString("product_type") == "clips" ||
                node.optJSONArray("video_versions") != null || node.optString("video_url").isNotBlank()
            if (photosOnly && isVideo) return@mapNotNull null
            val url = if (isVideo) bestVideo else {
                firstPublic(node.optJSONObject("image_versions2")?.optJSONArray("candidates"))
                    ?: publicUrl(node.optString("display_url"))
            }
            Media(i + 1, url, isVideo)
        }
    }

    private fun publicUrl(url: String): String? = url.takeIf(DownloadPolicy::instagramCdn)

    private fun firstPublic(candidates: JSONArray?): String? {
        if (candidates == null) return null
        var selected: String? = null
        var bestArea = -1L
        for (i in 0 until candidates.length()) {
            val item = candidates.optJSONObject(i) ?: continue
            val url = publicUrl(item.optString("url")) ?: continue
            val area = item.optInt("width").coerceAtLeast(0).toLong() *
                item.optInt("height").coerceAtLeast(0).toLong()
            if (area > bestArea) {
                bestArea = area
                selected = url
            }
        }
        return selected
    }
}
