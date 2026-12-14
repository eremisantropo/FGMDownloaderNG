package com.fgm.downloaderng

internal object InstagramCarouselParser {
    fun parse(html: String, shortcode: String): org.json.JSONObject? {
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
    }
}
