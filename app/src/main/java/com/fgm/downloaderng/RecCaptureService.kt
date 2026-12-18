package com.fgm.downloaderng

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Experimental Android 14+ app-window recording. No network, microphone or session access. */
class RecCaptureService : Service() {
    companion object {
        const val START = "fgm.rec.START"
        private const val STOP = "fgm.rec.STOP"
        const val TOKEN = "rec.token"
        const val WIDTH = "rec.width"
        const val HEIGHT = "rec.height"
        const val AUDIO = "rec.audio"
        const val PREFIX = "rec.prefix"
        private const val CHANNEL = "rec-lab"
        private const val NOTIF = 701
        private const val MIME = "video/avc"
        private const val MP4 = "video/mp4"
        private const val LIMIT_MS = 180_000L
        private val reserved = AtomicBoolean()
        private val stopping = AtomicBoolean()
        private val discard = AtomicBoolean()

        @Synchronized fun reserve(): Boolean {
            if (reserved.get()) return false
            stopping.set(false)
            discard.set(false)
            reserved.set(true)
            return true
        }

        fun isReserved(): Boolean = reserved.get()

        @Synchronized fun releaseReservation() { reserved.set(false) }

        @Synchronized fun requestStop(drop: Boolean) {
            if (!reserved.get()) return
            if (drop) discard.set(true)
            stopping.set(true)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var workerStarted = false
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            requestStop(false)
            if (!workerStarted) stopSelf()
            return START_NOT_STICKY
        }
        if (workerStarted) return START_NOT_STICKY
        if (intent?.action != START || Build.VERSION.SDK_INT < 34 || !packageName.endsWith(".reclab") ||
            !reserved.get()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val token = intent.getParcelableExtra(TOKEN, Intent::class.java)
        val rawWidth = intent.getIntExtra(WIDTH, 0)
        val rawHeight = intent.getIntExtra(HEIGHT, 0)
        try {
            check(token != null && rawWidth >= 64 && rawHeight >= 64 && !stopping.get())
            val notifications = getSystemService(NotificationManager::class.java)
            check(notifications.areNotificationsEnabled())
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Registrazione REC",
                NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 0, Intent(this, RecCaptureService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE)
            val note = Notification.Builder(this, CHANNEL)
                .setContentTitle("REC Lab: registrazione attiva")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOnlyAlertOnce(true).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Ferma e salva", stop).build())
                .build()
            startForeground(NOTIF, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, token) ?: error("Projection not granted")
            val sound = intent.getBooleanExtra(AUDIO, false) &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val prefix = if (intent.getStringExtra(PREFIX) == "Instagram") "Instagram" else "X"
            workerStarted = true
            Thread({ record(projection, rawWidth, rawHeight, sound, prefix) }, "fgm-rec-video").start()
        } catch (_: Exception) {
            releaseReservation()
            Toast.makeText(this, "REC non avviato. Controlla il consenso e le notifiche.", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun record(projection: MediaProjection, width: Int, height: Int, sound: Boolean, prefix: String) {
        var file: File? = null
        var display: VirtualDisplay? = null
        var codec: MediaCodec? = null
        var surface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxing = false
        var written = 0
        var saved = false
        var soundSaved = false
        var firstVideoNs = 0L
        var audio: RecPlaybackAudio? = null
        var audioFile: File? = null
        var combined: File? = null
        val callback = object : MediaProjection.Callback() {
            override fun onStop() { requestStop(false) }
        }
        try {
            projection.registerCallback(callback, ui)
            check(!stopping.get())
            val scale = minOf(1.0, 1280.0 / maxOf(width, height))
            // Use one canvas for the whole clip. Android fits the shared window; no crop.
            fun aligned(value: Int) = (((value * scale).toInt() / 16) * 16).coerceAtLeast(64)
            val w = aligned(width)
            val h = aligned(height)
            val format = MediaFormat.createVideoFormat(MIME, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val encoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .sortedByDescending { it.isHardwareAccelerated }.firstOrNull {
                it.isEncoder &&
                    runCatching { it.getCapabilitiesForType(MIME).isFormatSupported(format) }.getOrDefault(false)
            } ?: error("No compatible surface H.264 encoder")
            val avc = MediaCodec.createByCodecName(encoder.name).also { codec = it }
            avc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = avc.createInputSurface().also { surface = it }
            avc.start()
            val clip = File.createTempFile("fgm_rec_", ".mp4", cacheDir).also { file = it }
            val output = MediaMuxer(clip.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            display = projection.createVirtualDisplay("FGM REC", w, h, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, ui)
            checkNotNull(display)
            if (sound) audio = RecPlaybackAudio(applicationContext, projection).also { it.start() }
            val info = MediaCodec.BufferInfo()
            var track = -1
            var startPts: Long? = null
            var drainUntil: Long? = null
            val start = SystemClock.elapsedRealtime()
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (discard.get()) break
                if (drainUntil == null && (stopping.get() || now - start >= LIMIT_MS)) {
                    display?.release()
                    display = null
                    avc.signalEndOfInputStream()
                    drainUntil = now + 2500
                }
                if (drainUntil != null && now >= drainUntil) break
                val index = avc.dequeueOutputBuffer(info, 20_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(!muxing)
                    track = output.addTrack(avc.outputFormat)
                    output.start()
                    muxing = true
                } else if (index >= 0) {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(muxing)
                            val bytes = checkNotNull(avc.getOutputBuffer(index))
                            bytes.position(info.offset)
                            bytes.limit(info.offset + info.size)
                            val first = startPts ?: info.presentationTimeUs.also {
                                startPts = it
                                val now = System.nanoTime()
                                val surfaceClock = it * 1000
                                firstVideoNs = if (kotlin.math.abs(now - surfaceClock) < 3_000_000_000L)
                                    surfaceClock else now
                            }
                            info.presentationTimeUs -= first
                            output.writeSampleData(track, bytes, info)
                            written++
                        }
                    } finally { avc.releaseOutputBuffer(index, false) }
                    if (eos) break
                }
            }
            if (muxing) {
                muxing = false
                output.stop()
            }
            output.release()
            muxer = null
            val playback = audio
            audioFile = playback?.finish()
            audio = null
            if (!discard.get() && written > 1 && validClip(clip)) {
                val soundFile = audioFile
                val outputFile = if (soundFile != null && playback != null && firstVideoNs > 0) {
                    val muxed = File.createTempFile("fgm_rec_mux_", ".mp4", cacheDir).also { combined = it }
                    val offset = (playback.firstSampleNs - firstVideoNs) / 1000L
                    if (kotlin.math.abs(offset) <= 3_000_000L && mergeRecAudio(clip, soundFile, muxed, offset) &&
                        validClip(muxed)) { soundSaved = true; muxed } else clip
                } else clip
                if (!discard.get()) saved = publishDownload(applicationContext, outputFile, "${prefix}_REC_${System.currentTimeMillis()}.mp4", MP4) != null
            }
        } catch (_: Exception) {
            // Denial, secure/empty output, encoder or storage error: never try a different capture method.
        } finally {
            runCatching { audio?.finish()?.delete() }
            runCatching { display?.release() }
            runCatching { projection.unregisterCallback(callback) }
            runCatching { projection.stop() }
            if (muxing) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { surface?.release() }
            file?.delete()
            audioFile?.delete()
            combined?.delete()
            ui.post {
                workerStarted = false
                releaseReservation()
                stopForeground(STOP_FOREGROUND_REMOVE)
                val message = when {
                    !saved -> "Nessun file REC salvato."
                    sound && !soundSaved -> "MP4 salvato senza audio interno."
                    else -> "MP4 salvato in Download/FGMDownloaderNG."
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }
    }

    // Reject corrupt, tiny or fully black output. This is not a DRM detector;
    // Android always retains control of which surfaces can be captured.
    private fun validClip(file: File): Boolean {
        if (file.length() < 1024) return false
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: return false
            if (duration < 1000) return false
            return listOf(250L, 500L, 750L).any { offset ->
                val frame: Bitmap = retriever.getScaledFrameAtTime(duration * offset,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 64, 64) ?: return@any false
                try { (0 until 64 step 4).any { y -> (0 until 64 step 4).any { x ->
                    frame.getPixel(x, y) and 0x00ffffff > 0x00101010
                } } } finally { frame.recycle() }
            }
        } finally { retriever.release() }
    }

    override fun onDestroy() {
        if (workerStarted) requestStop(true)
        super.onDestroy()
    }
}
