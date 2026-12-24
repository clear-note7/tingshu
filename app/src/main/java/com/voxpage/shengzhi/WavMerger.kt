package com.voxpage.shengzhi

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavMerger {

    private data class WavChunkInfo(
        val file: File,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long
    )

    private fun parseWav(file: File): WavChunkInfo? {
        if (!file.exists() || file.length() < 44) return null
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val wave = String(header, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") return null

            var channels = 1
            var sampleRate = 22050
            var bitsPerSample = 16
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(chunkHeader)
                val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .int.toLong() and 0xFFFFFFFFL

                if (id == "fmt " && size >= 16) {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short // audioFormat
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitsPerSample = bb.short.toInt() and 0xFFFF
                    val remaining = size - 16
                    if (remaining > 0) {
                        raf.seek(raf.filePointer + remaining)
                    }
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

            if (dataOffset < 0 || dataSize <= 0) return null
            return WavChunkInfo(file, channels, sampleRate, bitsPerSample, dataOffset, dataSize)
        }
    }

    fun mergeWavFiles(files: List<File>, output: OutputStream) {
        val infos = files.mapNotNull { parseWav(it) }
        if (infos.isEmpty()) {
            throw IllegalStateException("未能生成有效音频数据，请检查系统语音引擎")
        }

        val first = infos.first()
        val totalDataSize = infos.sumOf { it.dataSize }
        val byteRate = first.sampleRate * first.channels * (first.bitsPerSample / 8)
        val blockAlign = first.channels * (first.bitsPerSample / 8)

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt((36 + totalDataSize).toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(first.channels.toShort())
        header.putInt(first.sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(first.bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataSize.toInt())

        output.write(header.array())

        val buffer = ByteArray(16384)
        for (info in infos) {
            RandomAccessFile(info.file, "r").use { raf ->
                raf.seek(info.dataOffset)
                var remaining = info.dataSize
                while (remaining > 0) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    remaining -= read
                }
            }
        }
        output.flush()
    }
}
