package com.fgm.downloaderng

import org.junit.Test
import org.junit.Assert.*

class InstagramCarouselParserTest {
    private fun page(json: String) = """<html><script type="application/json">$json</script></html>"""

    @Test fun preservesCarouselOrder() {
        val result = InstagramCarouselParser.parse(page("""{"data":{"code":"ABC","carousel_media":[{"id":"1"},{"id":"2"},{"id":"3"}]}}"""), "ABC")
        val children = result!!.getJSONArray("items").getJSONObject(0).getJSONArray("carousel_media")
        assertEquals(3, children.length())
        assertEquals("1", children.getJSONObject(0).getString("id"))
        assertEquals("3", children.getJSONObject(2).getString("id"))
    }

    @Test fun recognizesGraphqlCarousel() {
        val result = InstagramCarouselParser.parse(page("""{"shortcode":"ABC","edge_sidecar_to_children":{"edges":[{"node":{"id":"1"}}]}}"""), "ABC")
        assertNotNull(result)
    }

    @Test fun rejectsWrongPost() {
        assertNull(InstagramCarouselParser.parse(page("""{"code":"OTHER","carousel_media":[]}"""), "ABC"))
    }

    @Test fun rejectsRestrictedPost() {
        assertNull(InstagramCarouselParser.parse(page("""{"code":"ABC","is_age_restricted":true,"carousel_media":[]}"""), "ABC"))
        assertNull(InstagramCarouselParser.parse(page("""{"code":"ABC","is_private":true,"carousel_media":[]}"""), "ABC"))
    }

    @Test fun handlesMissingOrMalformedMetadata() {
        assertNull(InstagramCarouselParser.parse("<html>Login</html>", "ABC"))
        assertNull(InstagramCarouselParser.parse(page("invalid"), "ABC"))
    }
}
