package com.fgm.downloaderng

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal object InstagramCarouselParser {
    data class Media(val position: Int, val url: String?, val video: Boolean)

    private val scripts = Regex(
        """<script\b[^>]*\s+type\s*=\s*["']application/json["'][^>]*>(.*?)</script\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private fun restricted(node: JSONObject): Boolean =
        node.optBoolean("is_private") || node.optBoolean("is_age_restricted") ||
            node.optJSONObject("owner")?.optBoolean("is_private") == true

    fun parse(html: String, shortcode: String): JSONObject? {
        fun find(value: Any?, depth: Int): JSONObject? {
            if (depth > 40) return null
            when (value) {
                is JSONObject -> {
                    if (restricted(value)) return null
                    if ((value.optString("shortcode") == shortcode || value.optString("code") == shortcode) &&
                        (value.has("carousel_media") || value.has("edge_sidecar_to_children") ||
                            value.has("display_url") || value.has("image_versions2") ||
                            value.has("video_url") || value.has("video_versions"))
                    ) return value
                    val keys = value.keys()
                    while (keys.hasNext()) find(value.opt(keys.next()), depth + 1)?.let { return it }
                }
                is JSONArray -> for (i in 0 until value.length()) {
                    find(value.opt(i), depth + 1)?.let { return it }
                }
            }
            return null
        }
        for (match in scripts.findAll(html)) {
            val json = runCatching { JSONTokener(match.groupValues[1]).nextValue() }.getOrNull()
            find(json, 0)?.let { return JSONObject().put("items", JSONArray().put(it)) }
        }
        return null
    }

    fun plan(root: JSONObject, photosOnly: Boolean): List<Media> {
        val item = root.optJSONArray("items")?.optJSONObject(0) ?: return emptyList()
        if (restricted(item)) return emptyList()
        val media = item.optJSONArray("carousel_media")
        val edges = item.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        val size = media?.length() ?: edges?.length() ?: 1
        return (0 until size).mapNotNull { i ->
            val node = when {
                media != null -> media.optJSONObject(i)
                edges != null -> edges.optJSONObject(i)?.optJSONObject("node")
                else -> item
            }
            if (node == null || restricted(node)) return@mapNotNull Media(i + 1, null, false)
            val bestVideo = firstPublic(node.optJSONArray("video_versions")) ?: publicUrl(node.optString("video_url"))
            val isVideo = node.optBoolean("is_video") || node.optInt("media_type") == 2 ||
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
        for (i in 0 until candidates.length()) {
            candidates.optJSONObject(i)?.optString("url")?.let(::publicUrl)?.let { return it }
        }
        return null
    }
}
