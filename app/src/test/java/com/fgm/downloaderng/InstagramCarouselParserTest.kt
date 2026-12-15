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

    @Test fun plansMixedCarouselAndKeepsOriginalPositionsInPhotosOnly() {
        val html = page("""{"shortcode":"ABC","edge_sidecar_to_children":{"edges":[
          {"node":{"display_url":"https://s.cdninstagram.com/first.jpg"}},
          {"node":{"is_video":true,"display_url":"https://s.cdninstagram.com/preview.jpg","video_url":"https://s.fbcdn.net/movie.mp4"}},
          {"node":{"display_url":"https://s.cdninstagram.com/third.webp"}}
        ]}}""")
        val root = InstagramCarouselParser.parse(html, "ABC")!!
        val mixed = InstagramCarouselParser.plan(root, false)
        assertEquals(listOf(1, 2, 3), mixed.map { it.position })
        assertEquals(listOf(false, true, false), mixed.map { it.video })
        assertEquals("https://s.fbcdn.net/movie.mp4", mixed[1].url)
        assertEquals(listOf(1, 3), InstagramCarouselParser.plan(root, true).map { it.position })
    }

    @Test fun missingVideoDoesNotBecomeAThumbnailAndUnsafeCandidateIsSkipped() {
        val root = InstagramCarouselParser.parse(page("""{"code":"ABC","carousel_media":[
          {"media_type":2,"image_versions2":{"candidates":[{"url":"https://s.cdninstagram.com/preview.jpg"}]}},
          null,
          {"image_versions2":{"candidates":[{"url":"https://cdninstagram.com.evil.example/fake.jpg"},{"url":"https://s.cdninstagram.com/real.jpg"}]}}
        ]}"""), "ABC")!!
        val mixed = InstagramCarouselParser.plan(root, false)
        assertEquals(listOf(1, 2, 3), mixed.map { it.position })
        assertTrue(mixed[0].video)
        assertNull(mixed[0].url)
        assertNull(mixed[1].url)
        assertEquals("https://s.cdninstagram.com/real.jpg", mixed[2].url)
    }

    @Test fun handlesSinglePhotoAndRejectsNestedPrivatePost() {
        val single = InstagramCarouselParser.parse(page(
            """{"code":"ABC","display_url":"https://s.cdninstagram.com/single.jpg"}"""), "ABC")!!
        assertEquals("https://s.cdninstagram.com/single.jpg", InstagramCarouselParser.plan(single, true).single().url)
        assertNull(InstagramCarouselParser.parse(page(
            """{"is_private":true,"data":{"code":"ABC","display_url":"https://s.cdninstagram.com/single.jpg"}}"""), "ABC"))
    }

    @Test fun handlesMissingOrMalformedMetadata() {
        assertNull(InstagramCarouselParser.parse("<html>Login</html>", "ABC"))
        assertNull(InstagramCarouselParser.parse(page("invalid"), "ABC"))
    }
}
