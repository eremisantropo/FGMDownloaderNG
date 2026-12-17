package com.fgm.downloaderng

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.sin

/** Enabled only on the emulator workflow. It renders and plays only synthetic media. */
class RecFixtureActivity : Activity() {
    internal var result = Int.MIN_VALUE
    private var tone: AudioTrack? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(Button(this).apply {
            text = "REC test consent"
            setOnClickListener {
                requestConsent()
            }
        })
        root.addView(object : View(this) {
            var step = 0
            override fun onDraw(canvas: Canvas) {
                val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.MAGENTA)
                canvas.drawColor(colors[(step++ / 12) % colors.size])
                postInvalidateDelayed(33)
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        val rate = 48000
        val pcm = ShortArray(rate) { (sin(2 * Math.PI * 440 * it / rate) * 7000).toInt().toShort() }
        tone = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2)
            .build().apply { write(pcm, 0, pcm.size); setLoopPoints(0, pcm.size, -1); play() }
    }

    internal fun requestConsent() {
        @Suppress("DEPRECATION")
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 5)
    }

    @Deprecated("MediaProjection result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 5) return
        result = resultCode
        if (resultCode != RESULT_OK || data == null || !RecCaptureService.reserve()) return
        val rect = windowManager.currentWindowMetrics.bounds
        startForegroundService(Intent(this, RecCaptureService::class.java).apply {
            action = RecCaptureService.START
            putExtra(RecCaptureService.TOKEN, data)
            putExtra(RecCaptureService.WIDTH, rect.width())
            putExtra(RecCaptureService.HEIGHT, rect.height())
            putExtra(RecCaptureService.AUDIO, true)
        })
    }

    override fun onDestroy() {
        RecCaptureService.requestStop(true)
        tone?.release()
        super.onDestroy()
    }
}
