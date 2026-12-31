package com.voxpage.shengzhi

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object TtsAudioExporter {

    fun splitTextIntoChunks(text: String, maxLen: Int = 1200): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        val paragraphs = cleaned.split(Regex("\n+"))
        val current = StringBuilder()

        fun flush() {
            val s = current.toString().trim()
            if (s.isNotEmpty()) result.add(s)
            current.clear()
        }

        for (para in paragraphs) {
            val p = para.trim()
            if (p.isEmpty()) continue
            if (p.length <= maxLen) {
                if (current.length + p.length + 1 > maxLen) {
                    flush()
                }
                if (current.isNotEmpty()) current.append('\n')
                current.append(p)
            } else {
                flush()
                val sentences = p.split(Regex("(?<=[。！？；.!?;])"))
                for (sent in sentences) {
                    if (sent.length > maxLen) {
                        flush()
                        var start = 0
                        while (start < sent.length) {
                            val end = minOf(start + maxLen, sent.length)
                            result.add(sent.substring(start, end))
                            start = end
                        }
                    } else {
                        if (current.length + sent.length > maxLen) {
                            flush()
                        }
                        current.append(sent)
                    }
                }
                flush()
            }
        }
        flush()
        return result
    }

    // ==================== Microsoft Edge Online Cloud Engine Exporters ====================

    data class EdgeChunkVoiceParams(
        val voiceShortName: String,
        val locale: String,
        val speed: Float,
        val pitch: Float
    )

    suspend fun exportEdgeToWav(
        context: Context,
        edgeEngine: EdgeOnlineTtsEngine,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int?,
        resolveChunk: (chunk: String, prevChunk: String) -> EdgeChunkVoiceParams,
        onProgress: (current: Int, total: Int) -> Unit
    ) {
        val chunks = splitTextIntoChunks(text, 220)
        if (chunks.isEmpty()) throw IllegalArgumentException("没有可转换的文字内容")

        val tempDir = File(context.cacheDir, "edge_wav_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                withContext(Dispatchers.Main) { onProgress(index + 1, chunks.size) }
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                val p = resolveChunk(chunk, prevChunk)
                val prepared = withContext(Dispatchers.IO) {
                    val audio = edgeEngine.synthesizeToPcm(chunk, p.voiceShortName, p.locale, p.speed, p.pitch)
                    val rawFile = File(tempDir, "chunk_$index.wav")
                    writeShortPcmToWav(audio.pcm, audio.sampleRate, rawFile)
                    if (targetSampleRate != null && targetSampleRate != audio.sampleRate) {
                        resampleWavPcm16(rawFile, File(tempDir, "chunk_rs_$index.wav"), targetSampleRate)
                    } else {
                        rawFile
                    }
                }
                tempFiles.add(prepared)
            }

            withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 WAV 文件")
                out.use { WavMerger.mergeWavFiles(tempFiles, it) }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    suspend fun exportEdgeToM4a(
        context: Context,
        edgeEngine: EdgeOnlineTtsEngine,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int,
        bitrateKbps: Int,
        resolveChunk: (chunk: String, prevChunk: String) -> EdgeChunkVoiceParams,
        onProgress: (current: Int, total: Int, phase: String) -> Unit
    ) {
        val chunks = splitTextIntoChunks(text, 220)
        if (chunks.isEmpty()) throw IllegalArgumentException("没有可转换的文字内容")

        val tempDir = File(context.cacheDir, "edge_m4a_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                withContext(Dispatchers.Main) { onProgress(index + 1, chunks.size, "云端合成中") }
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                val p = resolveChunk(chunk, prevChunk)
                val prepared = withContext(Dispatchers.IO) {
                    val audio = edgeEngine.synthesizeToPcm(chunk, p.voiceShortName, p.locale, p.speed, p.pitch)
                    val rawFile = File(tempDir, "chunk_$index.wav")
                    writeShortPcmToWav(audio.pcm, audio.sampleRate, rawFile)
                    if (targetSampleRate != audio.sampleRate) {
                        resampleWavPcm16(rawFile, File(tempDir, "chunk_rs_$index.wav"), targetSampleRate)
                    } else {
                        rawFile
                    }
                }
                tempFiles.add(prepared)
            }

            withContext(Dispatchers.Main) {
                onProgress(chunks.size, chunks.size, "编码 ${bitrateKbps}kbps")
            }

            withContext(Dispatchers.IO) {
                val mergedWav = File(tempDir, "merged.wav")
                mergedWav.outputStream().use { WavMerger.mergeWavFiles(tempFiles, it) }

                val encodedM4a = File(tempDir, "output.m4a")
                AudioEncoder.encodeWavToM4a(
                    wavFile = mergedWav,
                    m4aFile = encodedM4a,
                    sampleRate = targetSampleRate,
                    bitrateKbps = bitrateKbps
                )

                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 M4A 文件")
                out.use { dst ->
                    encodedM4a.inputStream().use { src -> src.copyTo(dst) }
                    dst.flush()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun writeShortPcmToWav(samples: ShortArray, sampleRate: Int, outFile: File) {
        val dataSize = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)

        val pcmBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            pcmBuf.putShort(s)
        }
        outFile.outputStream().use { fos ->
            fos.write(header.array())
            fos.write(pcmBuf.array())
        }
    }

    // ==================== Sherpa-ONNX Built-in Neural Engine Exporters ====================

    suspend fun exportSherpaToWav(
        context: Context,
        sherpa: SherpaTtsEngine,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int?,
        resolveChunk: (chunk: String, prevChunk: String) -> Pair<Int, Float>,
        onProgress: (current: Int, total: Int) -> Unit
    ) {
        val chunks = splitTextIntoChunks(text, 240)
        if (chunks.isEmpty()) throw IllegalArgumentException("没有可转换的文字内容")

        val tempDir = File(context.cacheDir, "sherpa_wav_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                withContext(Dispatchers.Main) { onProgress(index + 1, chunks.size) }
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                val (sid, speed) = resolveChunk(chunk, prevChunk)
                val prepared = withContext(Dispatchers.Default) {
                    val generated = sherpa.generate(chunk, sid, speed)
                    val rawFile = File(tempDir, "chunk_$index.wav")
                    writeFloatPcmToWav(generated.samples, generated.sampleRate, rawFile)
                    if (targetSampleRate != null && targetSampleRate != generated.sampleRate) {
                        resampleWavPcm16(rawFile, File(tempDir, "chunk_rs_$index.wav"), targetSampleRate)
                    } else {
                        rawFile
                    }
                }
                tempFiles.add(prepared)
            }

            withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 WAV 文件")
                out.use { WavMerger.mergeWavFiles(tempFiles, it) }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    suspend fun exportSherpaToM4a(
        context: Context,
        sherpa: SherpaTtsEngine,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int,
        bitrateKbps: Int,
        resolveChunk: (chunk: String, prevChunk: String) -> Pair<Int, Float>,
        onProgress: (current: Int, total: Int, phase: String) -> Unit
    ) {
        val chunks = splitTextIntoChunks(text, 240)
        if (chunks.isEmpty()) throw IllegalArgumentException("没有可转换的文字内容")

        val tempDir = File(context.cacheDir, "sherpa_m4a_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                withContext(Dispatchers.Main) { onProgress(index + 1, chunks.size, "神经网络合成中") }
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                val (sid, speed) = resolveChunk(chunk, prevChunk)
                val prepared = withContext(Dispatchers.Default) {
                    val generated = sherpa.generate(chunk, sid, speed)
                    val rawFile = File(tempDir, "chunk_$index.wav")
                    writeFloatPcmToWav(generated.samples, generated.sampleRate, rawFile)
                    if (targetSampleRate != generated.sampleRate) {
                        resampleWavPcm16(rawFile, File(tempDir, "chunk_rs_$index.wav"), targetSampleRate)
                    } else {
                        rawFile
                    }
                }
                tempFiles.add(prepared)
            }

            withContext(Dispatchers.Main) {
                onProgress(chunks.size, chunks.size, "编码 ${bitrateKbps}kbps")
            }

            withContext(Dispatchers.IO) {
                val mergedWav = File(tempDir, "merged.wav")
                mergedWav.outputStream().use { WavMerger.mergeWavFiles(tempFiles, it) }

                val encodedM4a = File(tempDir, "output.m4a")
                AudioEncoder.encodeWavToM4a(
                    wavFile = mergedWav,
                    m4aFile = encodedM4a,
                    sampleRate = targetSampleRate,
                    bitrateKbps = bitrateKbps
                )

                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 M4A 文件")
                out.use { dst ->
                    encodedM4a.inputStream().use { src -> src.copyTo(dst) }
                    dst.flush()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun writeFloatPcmToWav(samples: FloatArray, sampleRate: Int, outFile: File) {
        val dataSize = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)

        val pcmBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = s.coerceIn(-1.0f, 1.0f)
            pcmBuf.putShort((clamped * 32767.0f).toInt().toShort())
        }
        outFile.outputStream().use { fos ->
            fos.write(header.array())
            fos.write(pcmBuf.array())
        }
    }

    // ==================== Android System / MultiTTS Exporters ====================

    suspend fun exportToWav(
        context: Context,
        tts: TextToSpeech,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int? = null,
        configureChunk: ((tts: TextToSpeech, chunk: String, prevChunk: String) -> Unit)? = null,
        onProgress: (current: Int, total: Int) -> Unit
    ) {
        val chunkMaxLen = if (configureChunk != null) 220 else 1200
        val chunks = splitTextIntoChunks(text, chunkMaxLen)
        if (chunks.isEmpty()) {
            throw IllegalArgumentException("没有可转换的文字内容")
        }

        val tempDir = File(context.cacheDir, "tts_export_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                withContext(Dispatchers.Main) {
                    onProgress(index + 1, chunks.size)
                    configureChunk?.invoke(tts, chunk, prevChunk)
                }
                val chunkFile = File(tempDir, "chunk_$index.wav")
                synthesizeSingleChunk(tts, chunk, chunkFile)
                val preparedFile = if (targetSampleRate != null) {
                    resampleWavPcm16(chunkFile, File(tempDir, "chunk_rs_$index.wav"), targetSampleRate)
                } else {
                    chunkFile
                }
                tempFiles.add(preparedFile)
            }

            withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 WAV 文件")
                out.use { WavMerger.mergeWavFiles(tempFiles, it) }
            }
        } finally {
            tts.setOnUtteranceProgressListener(null)
            tempDir.deleteRecursively()
        }
    }

    suspend fun exportToM4a(
        context: Context,
        tts: TextToSpeech,
        text: String,
        outputUri: Uri,
        targetSampleRate: Int,
        bitrateKbps: Int,
        configureChunk: ((tts: TextToSpeech, chunk: String, prevChunk: String) -> Unit)? = null,
        onProgress: (current: Int, total: Int, phase: String) -> Unit
    ) {
        val chunkMaxLen = if (configureChunk != null) 220 else 1200
        val chunks = splitTextIntoChunks(text, chunkMaxLen)
        if (chunks.isEmpty()) {
            throw IllegalArgumentException("没有可转换的文字内容")
        }

        val tempDir = File(context.cacheDir, "tts_m4a_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                val prevChunk = if (index > 0) chunks[index - 1] else ""
                withContext(Dispatchers.Main) {
                    onProgress(index + 1, chunks.size, "合成中")
                    configureChunk?.invoke(tts, chunk, prevChunk)
                }
                val chunkFile = File(tempDir, "chunk_$index.wav")
                synthesizeSingleChunk(tts, chunk, chunkFile)
                val preparedFile = resampleWavPcm16(
                    chunkFile,
                    File(tempDir, "chunk_rs_$index.wav"),
                    targetSampleRate
                )
                tempFiles.add(preparedFile)
            }

            withContext(Dispatchers.Main) {
                onProgress(chunks.size, chunks.size, "编码 ${bitrateKbps}kbps")
            }

            withContext(Dispatchers.IO) {
                val mergedWav = File(tempDir, "merged.wav")
                mergedWav.outputStream().use { WavMerger.mergeWavFiles(tempFiles, it) }

                val encodedM4a = File(tempDir, "output.m4a")
                AudioEncoder.encodeWavToM4a(
                    wavFile = mergedWav,
                    m4aFile = encodedM4a,
                    sampleRate = targetSampleRate,
                    bitrateKbps = bitrateKbps
                )

                val out = context.contentResolver.openOutputStream(outputUri)
                    ?: throw IllegalStateException("无法创建目标 M4A 文件")
                out.use { dst ->
                    encodedM4a.inputStream().use { src ->
                        src.copyTo(dst)
                    }
                    dst.flush()
                }
            }
        } finally {
            tts.setOnUtteranceProgressListener(null)
            tempDir.deleteRecursively()
        }
    }

    private fun resampleWavPcm16(src: File, dst: File, targetRate: Int): File {
        if (!src.exists() || src.length() < 44) return src
        RandomAccessFile(src, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            var channels = 1
            var srcRate = 22050
            var bits = 16
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(chunkHeader)
                val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (id == "fmt " && size >= 16) {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short
                    channels = bb.short.toInt() and 0xFFFF
                    srcRate = bb.int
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
            if (dataOffset < 0 || dataSize <= 0 || bits != 16 || srcRate <= 0 || srcRate == targetRate) {
                return src
            }

            val pcm = ByteArray(dataSize.toInt())
            raf.seek(dataOffset)
            raf.readFully(pcm)

            val ch = maxOf(1, channels)
            val frames = pcm.size / (2 * ch)
            if (frames <= 1) return src

            val srcBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val ratio = srcRate.toDouble() / targetRate.toDouble()
            val outFrames = maxOf(1, (frames / ratio).toInt())
            val outDataSize = outFrames * ch * 2

            val outHeader = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            outHeader.put("RIFF".toByteArray(Charsets.US_ASCII))
            outHeader.putInt(36 + outDataSize)
            outHeader.put("WAVE".toByteArray(Charsets.US_ASCII))
            outHeader.put("fmt ".toByteArray(Charsets.US_ASCII))
            outHeader.putInt(16)
            outHeader.putShort(1)
            outHeader.putShort(ch.toShort())
            outHeader.putInt(targetRate)
            outHeader.putInt(targetRate * ch * 2)
            outHeader.putShort((ch * 2).toShort())
            outHeader.putShort(16)
            outHeader.put("data".toByteArray(Charsets.US_ASCII))
            outHeader.putInt(outDataSize)

            // 4-point Catmull-Rom cubic interpolation for hi-fi 44.1kHz / 48kHz upsampling
            val outBuf = ByteBuffer.allocate(outDataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until outFrames) {
                val srcPos = i * ratio
                val i1 = srcPos.toInt().coerceIn(0, frames - 1)
                val i0 = maxOf(0, i1 - 1)
                val i2 = minOf(frames - 1, i1 + 1)
                val i3 = minOf(frames - 1, i1 + 2)
                val t = srcPos - i1
                val t2 = t * t
                val t3 = t2 * t
                for (c in 0 until ch) {
                    val p0 = srcBuf.get(i0 * ch + c).toDouble()
                    val p1 = srcBuf.get(i1 * ch + c).toDouble()
                    val p2 = srcBuf.get(i2 * ch + c).toDouble()
                    val p3 = srcBuf.get(i3 * ch + c).toDouble()
                    val interp = 0.5 * (
                        (2.0 * p1) +
                        (-p0 + p2) * t +
                        (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 +
                        (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
                    )
                    val v = interp.toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                    outBuf.putShort(v)
                }
            }

            dst.outputStream().use { fos ->
                fos.write(outHeader.array())
                fos.write(outBuf.array())
            }
            return dst
        }
    }

    private suspend fun synthesizeSingleChunk(
        tts: TextToSpeech,
        text: String,
        targetFile: File
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val utteranceId = "vox_${UUID.randomUUID()}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}

            override fun onDone(id: String?) {
                if (id == utteranceId && cont.isActive) {
                    cont.resume(Unit)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("TTS 音频合成失败，请确认手机已安装中文语音引擎"))
                }
            }

            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("TTS 音频合成错误 (code=$errorCode)"))
                }
            }
        })

        val params = Bundle()
        val status = tts.synthesizeToFile(text, params, targetFile, utteranceId)
        if (status != TextToSpeech.SUCCESS && cont.isActive) {
            cont.resumeWithException(IllegalStateException("无法启动系统语音合成引擎"))
        }

        cont.invokeOnCancellation {
            tts.stop()
        }
    }
}
