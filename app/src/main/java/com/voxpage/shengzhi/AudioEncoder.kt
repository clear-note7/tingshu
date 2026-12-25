package com.voxpage.shengzhi

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioEncoder {

    private data class PcmWavMeta(
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long
    )

    private fun readWavMeta(file: File): PcmWavMeta {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            var channels = 1
            var sampleRate = 44100
            var bits = 16
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(chunkHeader)
                val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (id == "fmt " && size >= 16) {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int
                    bb.short
                    bits = bb.short.toInt() and 0xFFFF
                    val rem = size - 16
                    if (rem > 0) raf.seek(raf.filePointer + rem)
                } else if (id == "data") {
                    dataOffset = raf.filePointer
                    dataSize = minOf(size, raf.length() - dataOffset)
                    break
                } else {
                    val skip = size + (size % 2)
                    if (raf.filePointer + skip > raf.length()) break
                    raf.seek(raf.filePointer + skip)
                }
            }
            if (dataOffset < 0 || dataSize <= 0) {
                throw IllegalStateException("WAV 数据无效，无法编码 M4A")
            }
            return PcmWavMeta(channels, sampleRate, bits, dataOffset, dataSize)
        }
    }

    /**
     * 纯离线将 16-bit PCM WAV 编码为指定采样率（44100/48000Hz）与比特率（128/192/256/320kbps）的 M4A (AAC-LC) 文件
     */
    fun encodeWavToM4a(
        wavFile: File,
        m4aFile: File,
        sampleRate: Int,
        bitrateKbps: Int
    ) {
        val meta = readWavMeta(wavFile)
        val channels = meta.channels.coerceIn(1, 2)
        val actualRate = if (meta.sampleRate > 0) meta.sampleRate else sampleRate
        val bitRateBps = bitrateKbps * 1000

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            actualRate,
            channels
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(m4aFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIndex = -1

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val bytesPerFrame = channels * 2
            var totalFramesFed = 0L
            var inputDone = false
            var outputDone = false

            RandomAccessFile(wavFile, "r").use { raf ->
                raf.seek(meta.dataOffset)
                var remaining = meta.dataSize
                val readBuf = ByteArray(8192)

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            if (remaining <= 0) {
                                val ptsUs = (totalFramesFed * 1_000_000L) / actualRate
                                codec.queueInputBuffer(
                                    inIdx, 0, 0, ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val maxRead = minOf(readBuf.size.toLong(), inBuf.capacity().toLong(), remaining).toInt()
                                val alignedRead = (maxRead / bytesPerFrame) * bytesPerFrame
                                val toRead = if (alignedRead > 0) alignedRead else maxRead
                                val read = raf.read(readBuf, 0, toRead)
                                if (read <= 0) {
                                    val ptsUs = (totalFramesFed * 1_000_000L) / actualRate
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, ptsUs,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    inBuf.put(readBuf, 0, read)
                                    val ptsUs = (totalFramesFed * 1_000_000L) / actualRate
                                    codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                    remaining -= read
                                    totalFramesFed += (read / bytesPerFrame)
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw IllegalStateException("AAC 编码输出格式意外变更")
                            }
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0 &&
                                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                muxerStarted
                            ) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try {
                if (muxerStarted) muxer.stop()
            } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
