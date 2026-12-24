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
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object TtsAudioExporter {

    fun splitTextIntoChunks(text: String, maxLen: Int = 1200): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        val paragraphs = cleaned.split(Regex("\\n+"))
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

    suspend fun exportToWav(
        context: Context,
        tts: TextToSpeech,
        text: String,
        outputUri: Uri,
        onProgress: (current: Int, total: Int) -> Unit
    ) {
        val chunks = splitTextIntoChunks(text)
        if (chunks.isEmpty()) {
            throw IllegalArgumentException("没有可转换的文字内容")
        }

        val tempDir = File(context.cacheDir, "tts_export_${UUID.randomUUID()}")
        tempDir.mkdirs()
        val tempFiles = mutableListOf<File>()

        try {
            chunks.forEachIndexed { index, chunk ->
                withContext(Dispatchers.Main) {
                    onProgress(index + 1, chunks.size)
                }
                val chunkFile = File(tempDir, "chunk_$index.wav")
                synthesizeSingleChunk(tts, chunk, chunkFile)
                tempFiles.add(chunkFile)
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
