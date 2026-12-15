package com.fgm.downloaderng

import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XHlsTransferTest {
    @Test fun anOfferedClearVodProducesAPlayableMp4InAndroidDownloads() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext
        val manifest = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:1.0,
            index0.m4s
            #EXTINF:1.0,
            index1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val offer = planXHls(readXHls(manifest.byteInputStream()), "https://video.twimg.com/lab/index.m3u8")
            as XHlsPlanning.Accepted
        val seen = mutableListOf<String>()
        val destination = saveXHls(app, offer.plan) { uri ->
            val part = uri.path.substringAfterLast('/')
            seen.add(part)
            val text = instrument.context.assets.open("xhls/$part.b64").bufferedReader().use { it.readText() }
            Base64.decode(text, Base64.DEFAULT).inputStream()
        }!!
        val extractor = MediaExtractor()
        try {
            assertEquals(listOf("init.mp4", "index0.m4s", "index1.m4s"), seen)
            assertEquals("video/mp4", app.contentResolver.getType(destination))
            extractor.setDataSource(app, destination, null)
            assertTrue(extractor.trackCount > 0)
            assertEquals("video/avc", extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(0)
            assertTrue(extractor.readSampleData(java.nio.ByteBuffer.allocate(16_384), 0) > 0)
        } finally {
            extractor.release()
            app.contentResolver.delete(destination, null, null)
        }
    }
}
