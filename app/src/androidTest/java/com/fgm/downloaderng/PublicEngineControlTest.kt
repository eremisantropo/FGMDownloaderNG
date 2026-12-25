package com.fgm.downloaderng

import android.media.MediaExtractor
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yausername.youtubedl_android.YoutubeDL
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PublicEngineControlTest {
    @Test fun historicalLauncherUsesAdaptiveIcon() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.applicationInfo
        assertTrue(info.icon in setOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round))
        assertTrue(context.packageManager.getApplicationIcon(info) is android.graphics.drawable.AdaptiveIconDrawable)
    }

    @Test fun packagedEngineGetsAndPublishesAnOwnedPlayableFile() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val fixture = listOf("init.mp4", "index0.m4s", "index1.m4s").map { part ->
            Base64.decode(instrumentation.context.assets.open("xhls/$part.b64")
                .bufferedReader().use { it.readText() }, Base64.DEFAULT)
        }.fold(byteArrayOf(), ByteArray::plus)
        val version = probeEngineVersion()
        assertNotNull("Packaged yt-dlp must start and return a version", version)
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "\nFGM yt-dlp version: $version\n")
        })
        val dir = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "engine_control_").toFile()
        val network = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val server = Thread {
            try {
                while (!network.isClosed) network.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    val method = input.readLine().orEmpty().substringBefore(' ')
                    while (!input.readLine().isNullOrEmpty()) { }
                    val output = socket.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${fixture.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    if (method != "HEAD") output.write(fixture)
                    output.flush()
                }
            } catch (_: java.io.IOException) { /* closed by the test */ }
        }.apply { isDaemon = true; start() }
        try {
            // Loopback fixture only. Production input still requires HTTPS.
            val request = publicEngineRequest("http://127.0.0.1:${network.localPort}/fixture.mp4", dir)
                .addOption("--socket-timeout", 5).addOption("--retries", 0)
            try {
                YoutubeDL.getInstance().execute(request, "fgm-owned-fixture")
            } catch (e: Exception) {
                fail(classifyEngineIssue(e.message).display(DownloadSite.OTHER))
            }
            val file = dir.listFiles()?.singleOrNull { it.extension == "mp4" } ?: error("No MP4 in engine output")
            assertArrayEquals(fixture, file.readBytes())
            val target = publishDownload(app, file, "FGM_fixture_${System.currentTimeMillis()}.mp4", "video/mp4")!!
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(app, target, null)
                assertTrue(extractor.trackCount > 0)
            } finally {
                extractor.release()
                app.contentResolver.delete(target, null, null)
            }
        } finally {
            network.close()
            server.join(1000)
            dir.deleteRecursively()
        }
    }
}
