package com.fgm.downloaderng

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Optional capture of this app's capturable media playback only. No microphone fallback. */
internal class RecPlaybackAudio(context: Context, projection: MediaProjection) {
    companion object {
        private const val RATE = 48_000
        private const val AAC = "audio/mp4a-latm"
        private const val CHANNELS = AudioFormat.CHANNEL_IN_MONO
        private const val PCM = AudioFormat.ENCODING_PCM_16BIT
    }

    private val app = context.applicationContext
    private val stop = AtomicBoolean()
    private val worker = Thread({ capture(projection) }, "fgm-rec-aac")
    private val lock = Any()
    private var candidate: File? = null
    private var abandoned = false
    @Volatile var firstSampleNs: Long = 0
        private set

    fun start() = worker.start()

    fun finish(): File? {
        stop.set(true)
        worker.join(3000)
        return synchronized(lock) {
            if (worker.isAlive) {
                abandoned = true
                candidate?.delete()
                candidate = null
                null
            } else candidate.also { candidate = null }
        }
    }

    private fun capture(projection: MediaProjection) {
        var record: AudioRecord? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var audio: File? = null
        var muxing = false
        var publishedToCaller = false
        try {
            val conf = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUid(app.applicationInfo.uid)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            val min = AudioRecord.getMinBufferSize(RATE, CHANNELS, PCM)
            check(min > 0)
            val pcmFormat = AudioFormat.Builder().setEncoding(PCM).setSampleRate(RATE).setChannelMask(CHANNELS).build()
            val input = AudioRecord.Builder().setAudioFormat(pcmFormat).setBufferSizeInBytes(maxOf(min * 2, 8192))
                .setAudioPlaybackCaptureConfig(conf).build().also { record = it }
            check(input.state == AudioRecord.STATE_INITIALIZED)
            val format = MediaFormat.createAudioFormat(AAC, RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
            }
            val enc = MediaCodec.createEncoderByType(AAC).also { encoder = it }
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val stage = File.createTempFile("fgm_rec_sound_", ".m4a", app.cacheDir).also { audio = it }
            val out = MediaMuxer(stage.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val samples = ShortArray(1024)
            val pcm = ByteBuffer.allocate(samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var count = 0L
            var heard = false
            var eosSubmitted = false
            var stopAt: Long? = null
            var firstPts: Long? = null
            while (true) {
                val stopping = stop.get()
                val now = SystemClock.elapsedRealtime()
                if (stopping && stopAt == null) stopAt = now + 1400
                if (stopAt != null && now >= stopAt) break
                if (!eosSubmitted) {
                    val idx = enc.dequeueInputBuffer(1000)
                    if (idx >= 0) {
                        val buf = checkNotNull(enc.getInputBuffer(idx))
                        buf.clear()
                        val size = if (stopping) 0 else input.read(samples, samples.size, AudioRecord.READ_NON_BLOCKING)
                        check(size >= 0)
                        if (size > 0) {
                            if (firstSampleNs == 0L) firstSampleNs = System.nanoTime() - size.toLong() * 1_000_000_000L / RATE
                            pcm.clear()
                            for (i in 0 until size) {
                                if (samples[i].toInt() !in -16..16) heard = true
                                pcm.putShort(samples[i])
                            }
                            pcm.flip()
                            buf.put(pcm)
                        }
                        val flags = if (stopping) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        enc.queueInputBuffer(idx, 0, size * 2, count * 1_000_000L / RATE, flags)
                        count += size
                        if (stopping) eosSubmitted = true
                        if (size == 0 && !stopping) Thread.sleep(8)
                    }
                }
                val idx = enc.dequeueOutputBuffer(info, 2000)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(!muxing)
                    track = out.addTrack(enc.outputFormat)
                    out.start()
                    muxing = true
                } else if (idx >= 0) {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(muxing)
                            val bytes = checkNotNull(enc.getOutputBuffer(idx))
                            bytes.position(info.offset)
                            bytes.limit(info.offset + info.size)
                            val first = firstPts ?: info.presentationTimeUs.also { firstPts = it }
                            info.presentationTimeUs -= first
                            out.writeSampleData(track, bytes, info)
                        }
                    } finally { enc.releaseOutputBuffer(idx, false) }
                    if (eos) break
                }
            }
            if (muxing) {
                muxing = false
                out.stop()
            }
            if (heard && count >= RATE / 2 && stage.length() > 512) {
                synchronized(lock) {
                    if (!abandoned) {
                        publishedToCaller = true
                        candidate = stage
                    }
                }
            }
        } catch (_: Exception) {
            // Capture disabled or source sends no usable audio. Video remains eligible.
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxing) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (!publishedToCaller) audio?.delete()
        }
    }
}

/** Copy H.264 and an optional AAC track into one MP4 without re-encoding. */
internal fun mergeRecAudio(video: File, audio: File, target: File, offsetUs: Long): Boolean {
    val ve = MediaExtractor()
    val ae = MediaExtractor()
    var muxer: MediaMuxer? = null
    var started = false
    return try {
        ve.setDataSource(video.absolutePath)
        ae.setDataSource(audio.absolutePath)
        val vi = (0 until ve.trackCount).first { ve.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "video/avc" }
        val ai = (0 until ae.trackCount).first { ae.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
        val vf = ve.getTrackFormat(vi)
        val duration = vf.getLong(MediaFormat.KEY_DURATION)
        val out = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
        val vt = out.addTrack(vf)
        val at = out.addTrack(ae.getTrackFormat(ai))
        ve.selectTrack(vi)
        ae.selectTrack(ai)
        out.start()
        started = true
        val buf = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var audioCount = 0
        while (true) {
            val vTime = ve.sampleTime
            val aTime = ae.sampleTime
            val shifted = aTime + offsetUs
            if (aTime >= 0 && shifted < 0) { ae.advance(); continue }
            val audioReady = aTime >= 0 && shifted < duration
            if (vTime < 0 && !audioReady) break
            val isAudio = audioReady && (vTime < 0 || shifted <= vTime)
            val stream = if (isAudio) ae else ve
            buf.clear()
            val n = stream.readSampleData(buf, 0)
            check(n in 1..buf.capacity())
            info.set(0, n, if (isAudio) shifted else vTime,
                if (stream.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            out.writeSampleData(if (isAudio) at else vt, buf, info)
            if (isAudio) audioCount++
            stream.advance()
        }
        started = false
        out.stop()
        audioCount > 0
    } catch (_: Exception) {
        false
    } finally {
        if (started) runCatching { muxer?.stop() }
        runCatching { muxer?.release() }
        ve.release()
        ae.release()
    }
}
