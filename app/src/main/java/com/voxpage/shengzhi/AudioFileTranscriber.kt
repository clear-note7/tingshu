package com.voxpage.shengzhi

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.speech.RecognizerIntent
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import kotlin.math.abs

object AudioFileTranscriber {

    const val TARGET_SAMPLE_RATE = 16000
    private const val SILENCE_FRAME_SAMPLES = 320 // 20ms @ 16kHz
    private const val SILENCE_AVG_ABS_THRESHOLD = 180
    private const val MAX_CONSECUTIVE_SILENCE_FRAMES = 12 // Keep up to 240ms natural pause, skip excess dead air

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /**
     * 创建供 SpeechRecognizer (Android 13+) 使用的高速音频流识别 Intent，
     * 后台高优先级线程解码 + 静音压缩 + 16kHz 单声道 PCM 缓冲推送。
     */
    fun createAudioStreamIntent(
        context: Context,
        audioUri: Uri,
        onProgress: ((percent: Int, currentMs: Int, totalMs: Int) -> Unit)? = null,
        onDecodeError: (String) -> Unit
    ): Pair<Intent, Thread> {
        val pipes = ParcelFileDescriptor.createPipe()
        val readPfd = pipes[0]
        val writePfd = pipes[1]

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readPfd)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, TARGET_SAMPLE_RATE)
            }
        }

        val decodeThread = Thread {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            } catch (_: Exception) {}
            try {
                BufferedOutputStream(FileOutputStream(writePfd.fileDescriptor), 32768).use { out ->
                    decodeTo16kMonoPcmFast(context, audioUri, out, onProgress)
                }
            } catch (e: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    onDecodeError(e.message ?: "音频解码中断")
                }
            } finally {
                try { writePfd.close() } catch (_: Exception) {}
                try { readPfd.close() } catch (_: Exception) {}
            }
        }
        decodeThread.name = "VoxPage-AudioDecode"

        return Pair(intent, decodeThread)
    }

    private fun decodeTo16kMonoPcmFast(
        context: Context,
        uri: Uri,
        out: OutputStream,
        onProgress: ((percent: Int, currentMs: Int, totalMs: Int) -> Unit)?
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || trackFormat == null) {
                throw IllegalArgumentException("文件中未找到音频轨道")
            }

            extractor.selectTrack(trackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            val totalDurationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            val totalMs = (totalDurationUs / 1000L).toInt().coerceAtLeast(0)

            var srcSampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var srcChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastReportedPct = -1

            // Reusable scratch buffers to eliminate per-frame GC allocations
            var rawChunk = ByteArray(16384)
            var monoBuf = ShortArray(8192)
            var resampledBuf = ShortArray(8192)
            var outBytes = ByteArray(16384)

            // Silence compressor state
            var consecutiveSilenceFrames = 0
            var hasSeenSpeech = false

            while (!outputDone && !Thread.currentThread().isInterrupted) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(1_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val ptsUs = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                            extractor.advance()
                            if (totalDurationUs > 0L && onProgress != null) {
                                val pct = ((ptsUs * 100L) / totalDurationUs).toInt().coerceIn(0, 100)
                                if (pct != lastReportedPct && (pct - lastReportedPct >= 3 || pct == 100)) {
                                    lastReportedPct = pct
                                    onProgress(pct, (ptsUs / 1000L).toInt().coerceAtLeast(0), totalMs)
                                }
                            }
                        }
                    }
                }

                // Drain all ready output buffers immediately without waiting
                while (!outputDone && !Thread.currentThread().isInterrupted) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 1_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                val size = bufferInfo.size
                                if (rawChunk.size < size) rawChunk = ByteArray(size)
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + size)
                                outBuf.get(rawChunk, 0, size)

                                val channels = maxOf(1, srcChannels)
                                val frames = (size / 2) / channels
                                if (frames > 0) {
                                    if (monoBuf.size < frames) monoBuf = ShortArray(frames)
                                    // Fast little-endian downmix to mono
                                    var bytePos = 0
                                    if (channels == 1) {
                                        for (i in 0 until frames) {
                                            val lo = rawChunk[bytePos].toInt() and 0xFF
                                            val hi = rawChunk[bytePos + 1].toInt()
                                            monoBuf[i] = ((hi shl 8) or lo).toShort()
                                            bytePos += 2
                                        }
                                    } else {
                                        for (i in 0 until frames) {
                                            var sum = 0
                                            for (c in 0 until channels) {
                                                val lo = rawChunk[bytePos].toInt() and 0xFF
                                                val hi = rawChunk[bytePos + 1].toInt()
                                                sum += ((hi shl 8) or lo).toShort().toInt()
                                                bytePos += 2
                                            }
                                            monoBuf[i] = (sum / channels).toShort()
                                        }
                                    }

                                    // Fast linear resample to 16kHz
                                    val outFrames: Int
                                    val pcmSource: ShortArray
                                    if (srcSampleRate == TARGET_SAMPLE_RATE || srcSampleRate <= 0) {
                                        outFrames = frames
                                        pcmSource = monoBuf
                                    } else {
                                        val ratio = srcSampleRate.toFloat() / TARGET_SAMPLE_RATE.toFloat()
                                        outFrames = maxOf(1, (frames / ratio).toInt())
                                        if (resampledBuf.size < outFrames) resampledBuf = ShortArray(outFrames)
                                        val maxIdx = frames - 1
                                        for (i in 0 until outFrames) {
                                            val srcPos = i * ratio
                                            val idx0 = srcPos.toInt().coerceIn(0, maxIdx)
                                            val idx1 = if (idx0 < maxIdx) idx0 + 1 else maxIdx
                                            val frac = srcPos - idx0
                                            val s0 = monoBuf[idx0].toInt()
                                            val s1 = monoBuf[idx1].toInt()
                                            resampledBuf[i] = (s0 + ((s1 - s0) * frac).toInt()).toShort()
                                        }
                                        pcmSource = resampledBuf
                                    }

                                    // Smart silence compression in 20ms windows so recognizer skips long dead air
                                    var pos = 0
                                    while (pos < outFrames) {
                                        val win = minOf(SILENCE_FRAME_SAMPLES, outFrames - pos)
                                        var sumAbs = 0L
                                        for (k in 0 until win) {
                                            sumAbs += abs(pcmSource[pos + k].toInt())
                                        }
                                        val avgAbs = sumAbs / win
                                        val isQuiet = avgAbs < SILENCE_AVG_ABS_THRESHOLD
                                        val shouldEmit: Boolean
                                        if (isQuiet) {
                                            consecutiveSilenceFrames++
                                            // Skip leading silence completely; after speech starts, keep short 240ms natural pauses
                                            shouldEmit = hasSeenSpeech && consecutiveSilenceFrames <= MAX_CONSECUTIVE_SILENCE_FRAMES
                                        } else {
                                            hasSeenSpeech = true
                                            consecutiveSilenceFrames = 0
                                            shouldEmit = true
                                        }

                                        if (shouldEmit) {
                                            val byteCount = win * 2
                                            if (outBytes.size < byteCount) outBytes = ByteArray(byteCount)
                                            var o = 0
                                            for (k in 0 until win) {
                                                val s = pcmSource[pos + k].toInt()
                                                outBytes[o++] = (s and 0xFF).toByte()
                                                outBytes[o++] = ((s shr 8) and 0xFF).toByte()
                                            }
                                            out.write(outBytes, 0, byteCount)
                                        }
                                        pos += win
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        else -> break
                    }
                }
            }
            out.flush()
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }
}
