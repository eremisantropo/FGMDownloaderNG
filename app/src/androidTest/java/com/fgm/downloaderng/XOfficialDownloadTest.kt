package com.fgm.downloaderng

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XOfficialDownloadTest {
    private val fixture = byteArrayOf(0,0,0,16,102,116,121,112,105,115,111,109,0,0,0,0)

    @Test fun publishesTheExistingBrowserBodyExactlyOnceAndClosesIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var opened = true
        val body = object : ByteArrayInputStream(fixture) {
            override fun close() { opened = false; super.close() }
        }
        val uri = saveXOfficialVideo(context, body, XVideoOffer("video/mp4", "mp4", fixture.size.toLong()))!!
        try {
            assertFalse(opened)
            val actual = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            assertArrayEquals(fixture, actual)
            context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.IS_PENDING), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("video/mp4", cursor.getString(0))
                assertEquals(0, cursor.getInt(1))
            }
        } finally { context.contentResolver.delete(uri, null, null) }
    }

    @Test fun closesAndRejectsTruncatedAndNonVideoBodies() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for ((bytes, length) in listOf(fixture to 90L, ByteArray(16) to 16L)) {
            var closed = false
            val body = object : ByteArrayInputStream(bytes) {
                override fun close() { closed = true; super.close() }
            }
            try {
                saveXOfficialVideo(context, body, XVideoOffer("video/mp4", "mp4", length))
                fail("An incomplete or invalid response must not be published")
            } catch (_: IOException) {
                assertTrue(closed)
            }
        }
    }
}
