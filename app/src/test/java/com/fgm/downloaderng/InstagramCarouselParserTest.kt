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
    @Test fun prefersKnownCollectionOverEarlierPreviewEvenAcrossScripts() {
        val preview = page("""{"code":"ABC","display_url":"https://s.cdninstagram.com/preview.jpg"}""")
        val unrelated = page("""{"code":"WRONG","carousel_media":[{}, {}, {}, {}]}""")
        val actual = page("""{"code":"ABC","carousel_media_count":4,"carousel_media":[
            {"display_url":"https://s.cdninstagram.com/a.jpg"},
            {"video_url":"https://s.cdninstagram.com/b.mp4"},
            {"display_url":"https://s.cdninstagram.com/c.jpg"}]}""")
        val plan = InstagramCarouselParser.plan(InstagramCarouselParser.parse(preview + unrelated + actual, "ABC")!!, false)
        assertEquals(listOf(1, 2, 3, 4), plan.map { it.position })
        assertEquals(listOf(false, true, false, false), plan.map { it.video })
        assertNull(plan.last().url)
    }

    @Test fun knownSidecarDoesNotBecomeItsCover() {
        val post = page("""{"code":"ABC","media_type":8,"carousel_media_count":2,
            "display_url":"https://s.cdninstagram.com/cover.jpg"}""")
        val plan = InstagramCarouselParser.plan(InstagramCarouselParser.parse(post, "ABC")!!, false)
        assertEquals(listOf(null, null), plan.map { it.url })
    }

    @Test fun knownReelDoesNotBecomeItsCoverAndChoosesBestDeclaredResolution() {
        val cover = page("""{"code":"ABC","display_url":"https://s.cdninstagram.com/cover.jpg"}""")
        val plan = InstagramCarouselParser.plan(InstagramCarouselParser.parse(cover, "ABC")!!, false, reel = true)
        assertTrue(plan.single().video)
        assertNull(plan.single().url)
        val images = page("""{"code":"ABC","image_versions2":{"candidates":[
           {"url":"https://s.cdninstagram.com/small.jpg","width":150,"height":120},
           {"url":"https://s.cdninstagram.com/large.jpg","width":1080,"height":720}]}}""")
        val full = InstagramCarouselParser.plan(InstagramCarouselParser.parse(images, "ABC")!!, false)
        assertTrue(full.single().url!!.endsWith("large.jpg"))
    }

    @Test fun incompleteAndUnverifiedTotalsCannotClaimCompletion() {
        assertTrue(InstagramDownloadEngine.result(2, 3, false).contains("incompleto"))
        assertTrue(InstagramDownloadEngine.result(2, 2, true).contains("totale non verificato"))
        assertTrue(InstagramDownloadEngine.result(3, 3, false).contains("3 di 3 elementi rilevati"))
        val page = page("""{"code":"ABC","edge_sidecar_to_children":{"page_info":{"has_next_page":true},
                         "edges":[{"node":{"display_url":"https://s.cdninstagram.com/a.jpg"}}]}}""")
        assertTrue(InstagramCarouselParser.possiblyMore(InstagramCarouselParser.parse(page, "ABC")!!))
    }
    @Test fun nullCollectionFieldsDoNotBreakOrdinaryPhotosAndRicherSameSizeArrayWins() {
        val single = page("""{"code":"ABC","display_url":"https://s.cdninstagram.com/photo.jpg",
            "carousel_media":null,"carousel_media_count":0,"edge_sidecar_to_children":null}""")
        assertFalse(InstagramCarouselParser.plan(InstagramCarouselParser.parse(single, "ABC")!!, false).single().video)
        assertTrue(InstagramCarouselParser.plan(InstagramCarouselParser.parse(single, "ABC")!!, false).single().url!!.endsWith("photo.jpg"))

        val sparse = page("""{"code":"ABC","carousel_media":[
            {"display_url":"https://s.cdninstagram.com/first.jpg"}, null]}""")
        val exact = page("""{"code":"ABC","carousel_media":[
            {"display_url":"https://s.cdninstagram.com/first.jpg"},
            {"video_url":"https://s.cdninstagram.com/second.mp4"}]}""")
        val both = InstagramCarouselParser.plan(InstagramCarouselParser.parse(sparse + exact, "ABC")!!, false)
        assertEquals(2, both.count { it.url != null })
    }

    @Test fun resolvesPublicSjsCarouselByExactDecimalMediaId() {
        // BAa -> (1 * 64 + 0) * 64 + 26 = 4122
        val html = page("""{"code":"BAa","display_url":"https://s.cdninstagram.com/preview.jpg"}""") +
            """<script data-sjs>{"payload":{"if_not_gated_logged_out":{
              "pk":"4122","carousel_media_count":3,"carousel_media":[
                {"display_url":"https://s.cdninstagram.com/first.jpg"},
                {"media_type":2,"video_url":"https://s.fbcdn.net/movie.mp4"},
                {"display_url":"https://s.cdninstagram.com/third.jpg"}]}}}</script>"""
        val plan = InstagramCarouselParser.plan(InstagramCarouselParser.parse(html, "BAa")!!, false)
        assertEquals(listOf(1, 2, 3), plan.map { it.position })
        assertEquals(listOf(false, true, false), plan.map { it.video })
        assertEquals(listOf("https://s.cdninstagram.com/first.jpg",
            "https://s.fbcdn.net/movie.mp4", "https://s.cdninstagram.com/third.jpg"), plan.map { it.url })
    }

    @Test fun rejectsNumericMetadataWithoutExplicitPublicVariant() {
        assertNull(InstagramCarouselParser.parse(
            """<script data-sjs>{"pk":"4122","display_url":"https://s.cdninstagram.com/a.jpg"}</script>""", "BAa"))
        assertNull(InstagramCarouselParser.parse(
            page("""{"pk":"4122","display_url":"https://s.cdninstagram.com/a.jpg"}"""), "BAa"))
    }

    @Test fun ignoresGatedVariantsAndDifferentNumericPost() {
        val gated = """<script data-sjs>{"if_gated_logged_out":{
            "pk":"4122","display_url":"https://s.cdninstagram.com/restricted.jpg"}}</script>"""
        val wrong = """<script data-sjs>{"if_not_gated_logged_out":{
            "pk":"4123","display_url":"https://s.cdninstagram.com/wrong.jpg"}}</script>"""
        assertNull(InstagramCarouselParser.parse(gated + wrong, "BAa"))
        assertNull(InstagramCarouselParser.parse(page("""{"if_gated_logged_out":{
            "code":"BAa","display_url":"https://s.cdninstagram.com/restricted.jpg"}}"""), "BAa"))
    }

    @Test fun rejectsRestrictedNumericPostEvenWithPublicMarker() {
        val denied = """<script data-sjs>{"if_not_gated_logged_out":{
            "id":4122,"is_age_restricted":true,"display_url":"https://s.cdninstagram.com/restricted.jpg"}}</script>"""
        val earlier = page("""{"code":"BAa","display_url":"https://s.cdninstagram.com/preview.jpg"}""")
        assertNull(InstagramCarouselParser.parse(earlier + denied, "BAa"))
    }
}
