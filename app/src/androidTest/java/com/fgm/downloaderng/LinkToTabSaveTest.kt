package com.fgm.downloaderng

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Real Compose input → foreground DownloadService → retained Gecko activity → native response delegate
 * → Android MediaStore. Replace only remote replies, never use a real account or vendor content.
 */
@RunWith(AndroidJUnit4::class)
class LinkToTabSaveTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun ordinaryXLinkStartsTheTabAndSavesWithoutLegacyDialog() =
        verify("https://x.com/fgm_fixture/status/123456789", false, "Scarica video",
            "https://video.twimg.com/fixture.mp4", "X_", EngineFailure.AUTH)

    @Test fun ordinaryInstagramReelStartsTheTabAndSavesWithoutLegacyDialog() =
        verify("https://www.instagram.com/reel/FGMFixture/", true, "Scarica foto e video",
            "https://fixture.cdninstagram.com/fixture.mp4", "IG_Reel_", EngineFailure.IG_EMPTY)

    private fun verify(url: String, instagram: Boolean, label: String, mediaUrl: String, prefix: String, reason: EngineFailure) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val resolver = instrument.targetContext.contentResolver
        val seen = CopyOnWriteArrayList<String>()
        val fixture = listOf("init.mp4", "index0.m4s", "index1.m4s").map { part ->
            Base64.decode(instrument.context.assets.open("xhls/$part.b64")
                .bufferedReader().use { it.readText() }, Base64.DEFAULT)
        }.fold(byteArrayOf(), ByteArray::plus)
        fun savedFiles(): Set<Uri> {
            val files = mutableSetOf<Uri>()
            resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("$prefix%"), null)?.use { cursor ->
                while (cursor.moveToNext()) files.add(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)))
            }
            return files
        }

        val before = savedFiles()
        DownloadService.publicRouteBackend = object : PublicRouteBackend {
            override fun publicReelMetadata(post: DownloadPolicy.InstagramPost): org.json.JSONObject? {
                seen.add("metadata:${post.url}")
                return null
            }
            override fun download(url: String, directory: File): YoutubeDLResponse {
                seen.add("engine:$url")
                throw YoutubeDLException(when (reason) {
                    EngineFailure.AUTH -> "ERROR: Sign in to confirm your age"
                    else -> "ERROR: Instagram sent an empty media response"
                })
            }
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(url)
            compose.onNodeWithText(label).performClick()
            var geckoActivity: GeckoLoginActivity? = null
            compose.waitUntil(20_000) {
                instrument.runOnMainSync {
                    geckoActivity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<GeckoLoginActivity>().firstOrNull()
                }
                geckoActivity != null
            }
            assertTrue(seen.contains("engine:$url"))
            assertEquals(instagram, seen.any { it.startsWith("metadata:") })
            instrument.runOnMainSync {
                val activity = requireNotNull(geckoActivity)
                assertEquals(url, activity.intent.getStringExtra("url"))
                assertEquals(true, activity.intent.getBooleanExtra(GeckoLoginActivity.EXTRA_SAVE_FROM_TAB, false))
                assertEquals(instagram, activity.intent.getBooleanExtra("instagram", false))
                fun scan(view: View): Sequence<View> = sequence {
                    yield(view)
                    if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(scan(view.getChildAt(index)))
                }
                val views = scan(activity.window.decorView).toList()
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "Salvataggio nel tab attivo" })
                assertFalse(views.filterIsInstance<TextView>().any { it.text.toString() == "Download X" })
                val native = views.filterIsInstance<GeckoView>().single().session!!
                native.navigationDelegate!!.onLocationChange(native, url, emptyList(), true)
                val response = WebResponse.Builder(mediaUrl)
                    .statusCode(200)
                    .header("Content-Type", "video/mp4")
                    .body(fixture.inputStream())
                    .build()
                native.contentDelegate!!.onExternalResponse(native, response)
            }
            compose.waitUntil(20_000) { (savedFiles() - before).isNotEmpty() }
            val saved = (savedFiles() - before).single()
            assertArrayEquals(fixture, resolver.openInputStream(saved)!!.use { it.readBytes() })
        } finally {
            DownloadService.publicRouteBackend = null
            for (file in savedFiles() - before) resolver.delete(file, null, null)
            instrument.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<GeckoLoginActivity>().forEach { it.finish() }
            }
        }
    }
}
