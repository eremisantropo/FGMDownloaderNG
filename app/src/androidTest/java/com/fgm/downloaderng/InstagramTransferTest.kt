package com.fgm.downloaderng

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstagramTransferTest {
    @Test fun savesMixedFixtureInOrderThroughAndroidMediaStore() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val code = "DotFixture" + System.currentTimeMillis()
            val photo1 = "https://fixture.cdninstagram.com/photo1"
            val video = "https://fixture.cdninstagram.com/video"
            val photo2 = "https://fixture.cdninstagram.com/photo2"
            val assets = linkedMapOf(
                photo1 to ("image/png" to byteArrayOf(1, 2, 3)),
                video to ("video/mp4" to byteArrayOf(4, 5, 6)),
                photo2 to ("image/jpeg" to byteArrayOf(7, 8, 9))
            )
            val html = """<script type="application/json">{"code":"$code","carousel_media":[
                {"display_url":"$photo1"},
                {"is_video":true,"video_url":"$video"},
                {"display_url":"$photo2"}
            ]}</script>"""
            val plan = InstagramCarouselParser.plan(InstagramCarouselParser.parse(html, code)!!, false)
            val requested = mutableListOf<String>()
            val transfer = InstagramTransfer(context) { url, file ->
                requested.add(url)
                val (mime, bytes) = assets.getValue(url)
                file.writeBytes(bytes)
                mime
            }
            val rows = transfer.save(code, plan)
            try {
                assertEquals(assets.keys.toList(), requested)
                assertEquals(3, rows.size)
                val extensions = listOf("png", "mp4", "jpg")
                rows.forEachIndexed { index, uri ->
                    val (mime, bytes) = assets.values.elementAt(index)
                    context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.MIME_TYPE, MediaStore.Downloads.IS_PENDING), null, null, null)!!.use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("IG_${code}_00${index + 1}.${extensions[index]}", cursor.getString(0))
                        assertEquals(mime, cursor.getString(1))
                        assertEquals(0, cursor.getInt(2))
                    }
                    val actual = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    assertArrayEquals(bytes, actual)
                }
            } finally {
                rows.forEach { context.contentResolver.delete(it, null, null) }
            }
        }
    }
}
