package com.voxpage.shengzhi

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object AudioFileTranscriber {

    const val TARGET_SAMPLE_RATE = 16000
    private const val WINDOW_SAMPLES = 1600 // 100ms at 16kHz
    private const val MIN_SEGMENT_FOR_PAUSE_CUT = TARGET_SAMPLE_RATE * 4  // 4s
    private const val SOFT_MAX_SEGMENT = TARGET_SAMPLE_RATE * 16          // 16s
    private const val HARD_MAX_SEGMENT = TARGET_SAMPLE_RATE * 20          // 20s
    private const val SILENCE_WINDOWS_TO_CUT = 5                          // 500ms pause
    private const val PRE_ROLL_WINDOWS = 3                                // 300ms pre-roll
    private const val SPEECH_RMS_THRESHOLD = 0.011f

    /**
     * 纯离线流式解码任意音频文件（M4A / MP3 / WAV / AAC / OGG / FLAC）并分段送入 SherpaAsrEngine 识别，
     * 每识别完一段立即通过 onSegmentText 回调实时写入正文，不受 Android 版本与音频长度限制。
     */
    fun decodeAndTranscribeFile(
        context: Context,
        uri: Uri,
        asrEngine: SherpaAsrEngine,
        knownDurationMs: Long,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int, currentMs: Long, totalMs: Long) -> Unit,
        onSegmentText: (text: String, segmentStartMs: Long) -> Unit
    ): Int {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var segmentCount = 0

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
                throw IllegalArgumentException("所选文件中未找到音频轨道")
            }

            extractor.selectTrack(trackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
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
            val metaDurationMs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                (trackFormat.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
            val totalDurationMs = maxOf(metaDurationMs, knownDurationMs, 1L)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            // Rolling 100ms window collector + energy-based VAD segmenter
            val windowBuf = FloatArray(WINDOW_SAMPLES)
            var windowFill = 0
            val preRoll = ArrayDeque<FloatArray>(PRE_ROLL_WINDOWS + 1)

            val segBuf = FloatArray(HARD_MAX_SEGMENT + WINDOW_SAMPLES * 2)
            val segWindowRms = FloatArray(260)
            var segLen = 0
            var segWindowCount = 0
            var segHasSpeech = false
            var segStartSample = 0L
            var consecutiveSilentWindows = 0
            var total16kSamples = 0L
            var lastProgressReportMs = -1000L

            // Phase-continuous resampler state
            var resampleCursor = 0.0
            var prevMonoSample = 0f
            var hasPrevMono = false

            fun flushSegment(cutLen: Int) {
                if (cutLen <= 0 || isCancelled()) return
                val slice = segBuf.copyOfRange(0, cutLen)
                val startMs = (segStartSample * 1000L) / TARGET_SAMPLE_RATE
                val text = asrEngine.transcribe(slice)
                if (text.isNotEmpty() && !isCancelled()) {
                    segmentCount++
                    onSegmentText(text, startMs)
                }

                // Shift any tail left after a soft cut
                val remaining = segLen - cutLen
                if (remaining > 0) {
                    System.arraycopy(segBuf, cutLen, segBuf, 0, remaining)
                    segLen = remaining
                    segStartSample += cutLen.toLong()
                    val shiftedWindows = cutLen / WINDOW_SAMPLES
                    val remWindows = (segWindowCount - shiftedWindows).coerceAtLeast(0)
                    if (remWindows > 0) {
                        System.arraycopy(segWindowRms, shiftedWindows, segWindowRms, 0, remWindows)
                    }
                    segWindowCount = remWindows
                    segHasSpeech = true
                    consecutiveSilentWindows = 0
                } else {
                    segLen = 0
                    segWindowCount = 0
                    segHasSpeech = false
                    consecutiveSilentWindows = 0
                }
            }

            fun process100msWindow(win: FloatArray) {
                if (isCancelled()) return
                var sumSq = 0.0
                for (v in win) sumSq += (v * v).toDouble()
                val rms = sqrt(sumSq / win.size).toFloat()
                val isVoice = rms >= SPEECH_RMS_THRESHOLD

                val curMs = (total16kSamples * 1000L) / TARGET_SAMPLE_RATE
                if (curMs - lastProgressReportMs >= 500L) {
                    lastProgressReportMs = curMs
                    val pct = ((curMs * 100L) / totalDurationMs).toInt().coerceIn(0, 99)
                    onProgress(pct, curMs, totalDurationMs)
                }

                if (!segHasSpeech) {
                    if (isVoice) {
                        segHasSpeech = true
                        consecutiveSilentWindows = 0
                        val preSamples = preRoll.size * WINDOW_SAMPLES
                        segStartSample = (total16kSamples - preSamples).coerceAtLeast(0L)
                        while (preRoll.isNotEmpty()) {
                            val pr = preRoll.removeFirst()
                            System.arraycopy(pr, 0, segBuf, segLen, pr.size)
                            segLen += pr.size
                            if (segWindowCount < segWindowRms.size) {
                                segWindowRms[segWindowCount++] = 0f
                            }
                        }
                        System.arraycopy(win, 0, segBuf, segLen, win.size)
                        segLen += win.size
                        if (segWindowCount < segWindowRms.size) {
                            segWindowRms[segWindowCount++] = rms
                        }
                    } else {
                        if (preRoll.size >= PRE_ROLL_WINDOWS) preRoll.removeFirst()
                        preRoll.addLast(win.copyOf())
                    }
                } else {
                    System.arraycopy(win, 0, segBuf, segLen, win.size)
                    segLen += win.size
                    if (segWindowCount < segWindowRms.size) {
                        segWindowRms[segWindowCount++] = rms
                    }

                    if (isVoice) {
                        consecutiveSilentWindows = 0
                    } else {
                        consecutiveSilentWindows++
                    }

                    if (segLen >= MIN_SEGMENT_FOR_PAUSE_CUT && consecutiveSilentWindows >= SILENCE_WINDOWS_TO_CUT) {
                        // Trim excess trailing silence (keep 200ms)
                        val trimTail = ((consecutiveSilentWindows - 2).coerceAtLeast(0)) * WINDOW_SAMPLES
                        val cutLen = (segLen - trimTail).coerceAtLeast(WINDOW_SAMPLES)
                        segLen = cutLen
                        flushSegment(cutLen)
                    } else if (segLen >= SOFT_MAX_SEGMENT) {
                        // Find quietest 100ms window in the last 3 seconds so we don't chop a loud syllable
                        val searchWindows = minOf(30, segWindowCount - 10)
                        if (searchWindows > 0) {
                            var bestIdx = segWindowCount - 1
                            var minRms = Float.MAX_VALUE
                            val startIdx = segWindowCount - searchWindows
                            for (i in startIdx until segWindowCount) {
                                if (segWindowRms[i] < minRms) {
                                    minRms = segWindowRms[i]
                                    bestIdx = i
                                }
                            }
                            if (minRms < SPEECH_RMS_THRESHOLD * 1.8f || segLen >= HARD_MAX_SEGMENT) {
                                val cutLen = ((bestIdx + 1) * WINDOW_SAMPLES).coerceAtMost(segLen)
                                flushSegment(cutLen)
                            }
                        } else if (segLen >= HARD_MAX_SEGMENT) {
                            flushSegment(segLen)
                        }
                    }
                }
                total16kSamples += win.size.toLong()
            }

            fun feed16kSample(sample: Float) {
                windowBuf[windowFill++] = sample
                if (windowFill >= WINDOW_SAMPLES) {
                    process100msWindow(windowBuf)
                    windowFill = 0
                }
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var eosEmptyTries = 0

            while (!outputDone && !isCancelled()) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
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
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val bytes = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.get(bytes)

                            val channels = maxOf(1, srcChannels)
                            val totalShorts = bytes.size / 2
                            val frames = totalShorts / channels
                            if (frames > 0) {
                                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                                val mono = FloatArray(frames)
                                for (f in 0 until frames) {
                                    var sum = 0f
                                    for (c in 0 until channels) {
                                        sum += bb.short.toFloat() / 32768f
                                    }
                                    mono[f] = sum / channels
                                }

                                if (srcSampleRate == TARGET_SAMPLE_RATE || srcSampleRate <= 0) {
                                    for (s in mono) {
                                        feed16kSample(s)
                                        if (isCancelled()) break
                                    }
                                } else {
                                    val ratio = srcSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                                    if (!hasPrevMono) {
                                        prevMonoSample = mono[0]
                                        hasPrevMono = true
                                    }
                                    var pos = resampleCursor
                                    while (pos < frames.toDouble() && !isCancelled()) {
                                        val idx1 = pos.toInt()
                                        val frac = (pos - idx1).toFloat()
                                        val s0 = if (idx1 == 0) prevMonoSample else mono[idx1 - 1]
                                        val s1 = mono[idx1.coerceIn(0, frames - 1)]
                                        feed16kSample(s0 + (s1 - s0) * frac)
                                        pos += ratio
                                    }
                                    resampleCursor = pos - frames.toDouble()
                                    prevMonoSample = mono[frames - 1]
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        eosEmptyTries = 0
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    else -> {
                        if (inputDone && ++eosEmptyTries > 200) {
                            outputDone = true
                        }
                    }
                }
            }

            // Flush final partial window and trailing speech segment
            if (!isCancelled()) {
                if (windowFill > 0 && segHasSpeech) {
                    val toCopy = minOf(windowFill, segBuf.size - segLen)
                    if (toCopy > 0) {
                        System.arraycopy(windowBuf, 0, segBuf, segLen, toCopy)
                        segLen += toCopy
                    }
                }
                if (segHasSpeech && segLen >= TARGET_SAMPLE_RATE / 4) {
                    flushSegment(segLen)
                }
                onProgress(100, totalDurationMs, totalDurationMs)
            }
            return segmentCount
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }
}
