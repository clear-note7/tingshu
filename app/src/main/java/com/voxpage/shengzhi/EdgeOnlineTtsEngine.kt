package com.voxpage.shengzhi

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

data class EdgeVoiceOption(
    val displayName: String,
    val shortName: String,
    val locale: String,
    val isFemale: Boolean,
    val isMale: Boolean,
    val isMultiRole: Boolean = false
)

data class EdgePcmAudio(
    val pcm: ShortArray,
    val sampleRate: Int
)

class EdgeOnlineTtsEngine(private val cacheDir: File) {

    private data class EndpointProfile(
        val baseUrl: String,
        val tokenParamName: String,
        val fullVersion: String,
        val majorVersion: String
    )

    companion object {
        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val WIN_EPOCH_SEC = 11644473600L
        private const val MAX_CACHE_ENTRIES = 32

        private const val BING_WSS_BASE = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        private const val EDGE_API_WSS_BASE = "wss://api.msedgeservices.com/tts/cognitiveservices/websocket/v1"

        private val ENDPOINT_PROFILES = listOf(
            EndpointProfile(BING_WSS_BASE, "TrustedClientToken", "143.0.3650.77", "143"),
            EndpointProfile(EDGE_API_WSS_BASE, "TrustedClientToken", "143.0.3650.77", "143"),
            EndpointProfile(BING_WSS_BASE, "TrustedClientToken", "130.0.2849.68", "130"),
            EndpointProfile(BING_WSS_BASE, "TrustedClientToken", "145.0.3800.70", "145")
        )

        const val VOICE_YUNYI = "zh-CN-YunyiMultilingualNeural"
        const val VOICE_XIAOXIAO_MULTI = "zh-CN-XiaoxiaoMultilingualNeural"
        const val VOICE_YUNXI = "zh-CN-YunxiNeural"

        fun toOfficialEdgeVoiceName(shortName: String): String {
            if (shortName.startsWith("Microsoft Server Speech Text to Speech Voice")) {
                return shortName
            }
            val lastDash = shortName.lastIndexOf('-')
            if (lastDash <= 0 || lastDash >= shortName.length - 1) {
                return shortName
            }
            val localePart = shortName.substring(0, lastDash)
            val voicePart = shortName.substring(lastDash + 1)
            return "Microsoft Server Speech Text to Speech Voice ($localePart, $voicePart)"
        }

        fun buildVoiceOptions(): List<EdgeVoiceOption> = listOf(
            EdgeVoiceOption(
                displayName = "ID 1 · 男声 · Yunyi Multilingual (云逸)",
                shortName = VOICE_YUNYI,
                locale = "zh-CN",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "多角色 · 微软真人男女对话 (云逸+晓晓)",
                shortName = VOICE_YUNYI,
                locale = "zh-CN",
                isFemale = false,
                isMale = false,
                isMultiRole = true
            ),
            EdgeVoiceOption(
                displayName = "ID 2 · 女声 · Xiaoxiao Multilingual (晓晓多语言)",
                shortName = VOICE_XIAOXIAO_MULTI,
                locale = "zh-CN",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 3 · 女声 · Xiaoxiao (晓晓 · 温暖播音)",
                shortName = "zh-CN-XiaoxiaoNeural",
                locale = "zh-CN",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 4 · 男声 · Yunxi (云希 · 阳光叙事)",
                shortName = VOICE_YUNXI,
                locale = "zh-CN",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "ID 5 · 男声 · Yunjian (云健 · 浑厚有声书)",
                shortName = "zh-CN-YunjianNeural",
                locale = "zh-CN",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "ID 6 · 男声 · Yunyang (云扬 · 专业新闻)",
                shortName = "zh-CN-YunyangNeural",
                locale = "zh-CN",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "ID 7 · 女声 · Xiaoyi (晓伊 · 灵动少女)",
                shortName = "zh-CN-XiaoyiNeural",
                locale = "zh-CN",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 8 · 男声 · Yunxia (云夏 · 清朗少年)",
                shortName = "zh-CN-YunxiaNeural",
                locale = "zh-CN",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "ID 9 · 女声 · Xiaobei (晓北 · 东北风味)",
                shortName = "zh-CN-liaoning-XiaobeiNeural",
                locale = "zh-CN",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 10 · 女声 · Xiaoni (晓妮 · 陕西风味)",
                shortName = "zh-CN-shaanxi-XiaoniNeural",
                locale = "zh-CN",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 11 · 女声 · HsiaoChen (晓臻 · 台湾温柔)",
                shortName = "zh-TW-HsiaoChenNeural",
                locale = "zh-TW",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 12 · 男声 · YunJhe (云哲 · 台湾温和)",
                shortName = "zh-TW-YunJheNeural",
                locale = "zh-TW",
                isFemale = false,
                isMale = true
            ),
            EdgeVoiceOption(
                displayName = "ID 13 · 女声 · HiuMaan (晓曼 · 粤语)",
                shortName = "zh-HK-HiuMaanNeural",
                locale = "zh-HK",
                isFemale = true,
                isMale = false
            ),
            EdgeVoiceOption(
                displayName = "ID 14 · 男声 · WanLung (云龙 · 粤语)",
                shortName = "zh-HK-WanLungNeural",
                locale = "zh-HK",
                isFemale = false,
                isMale = true
            )
        )
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var clockSkewSec: Long = 0L

    @Volatile
    private var preferredProfileIdx: Int = 0

    private var lastDialogueWasFemale = false

    private val cacheLock = Any()
    private val pcmCache = object : LinkedHashMap<String, EdgePcmAudio>(MAX_CACHE_ENTRIES + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EdgePcmAudio>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    fun resolveMultiRoleVoice(segmentText: String, previousContext: String): Triple<String, String, String> {
        val trimmed = segmentText.trim()
        val startsWithQuote = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
            trimmed.startsWith("「") || trimmed.startsWith("『")
        val quoteStartIdx = listOf(trimmed.indexOf('“'), trimmed.indexOf('「'), trimmed.indexOf('『'))
            .filter { it >= 0 }.minOrNull() ?: -1
        val isDialogue = startsWithQuote || (quoteStartIdx in 0..4)

        if (!isDialogue) {
            return Triple(VOICE_YUNXI, "zh-CN", "旁白 · 云希")
        }

        val prefixBeforeQuote = if (quoteStartIdx > 0) trimmed.substring(0, quoteStartIdx) else ""
        val attributionWindow = (previousContext.takeLast(32) + " " + prefixBeforeQuote).trim()

        val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道|柔声|娘亲|师姐|师妹|皇后|公主")
        val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道|冷哼|师兄|师弟|将军|陛下|大爷|小伙")

        val lastF = femaleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1
        val lastM = maleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1

        val pickFemale = when {
            lastF > lastM -> true
            lastM > lastF -> false
            else -> !lastDialogueWasFemale
        }
        lastDialogueWasFemale = pickFemale

        return if (pickFemale) {
            Triple(VOICE_XIAOXIAO_MULTI, "zh-CN", "女角 · 晓晓")
        } else {
            Triple(VOICE_YUNYI, "zh-CN", "男角 · 云逸")
        }
    }

    suspend fun synthesizeToPcm(
        text: String,
        voiceShortName: String,
        locale: String,
        speed: Float,
        pitch: Float
    ): EdgePcmAudio {
        val cleanText = sanitizeTextForCloud(text)
        if (cleanText.isEmpty()) {
            return EdgePcmAudio(ShortArray(0), 24000)
        }

        val safeSpeed = speed.coerceIn(0.5f, 2.0f)
        val safePitch = pitch.coerceIn(0.5f, 1.8f)
        val cacheKey = "$voiceShortName|${"%.2f".format(Locale.US, safeSpeed)}|${"%.2f".format(Locale.US, safePitch)}|$cleanText"

        synchronized(cacheLock) {
            pcmCache[cacheKey]?.let { return it }
        }

        val mp3Bytes = fetchMp3WithRetry(cleanText, voiceShortName, safeSpeed, safePitch)
        val pcmAudio = decodeMp3ToMonoPcm16(mp3Bytes)

        if (cleanText.length <= 60 && pcmAudio.pcm.isNotEmpty()) {
            synchronized(cacheLock) {
                pcmCache[cacheKey] = pcmAudio
            }
        }
        return pcmAudio
    }

    private suspend fun fetchMp3WithRetry(
        cleanText: String,
        voiceShortName: String,
        speed: Float,
        pitch: Float
    ): ByteArray {
        var lastError: Throwable? = null
        var saw403 = false
        var syncedClockOnce = false
        val ssmlVoice = toOfficialEdgeVoiceName(voiceShortName)

        // Build ordered attempt list starting with the last-known-working profile
        val orderedIndices = (0 until ENDPOINT_PROFILES.size).map {
            (preferredProfileIdx + it) % ENDPOINT_PROFILES.size
        }

        for (profileIdx in orderedIndices) {
            val profile = ENDPOINT_PROFILES[profileIdx]
            var retrySameProfile = true
            while (retrySameProfile) {
                retrySameProfile = false
                try {
                    val bytes = requestEdgeWebSocket(
                        cleanText = cleanText,
                        ssmlVoiceName = ssmlVoice,
                        speed = speed,
                        pitch = pitch,
                        profile = profile
                    )
                    if (bytes.isNotEmpty()) {
                        preferredProfileIdx = profileIdx
                        return bytes
                    }
                    lastError = IllegalStateException("微软云端返回空音频")
                } catch (e: HttpStatusException) {
                    lastError = e
                    if (e.code == 403) {
                        saw403 = true
                        val prevSkew = clockSkewSec
                        val adjusted = if (e.serverDateHeader != null) {
                            adjustClockSkewFromHeader(e.serverDateHeader)
                        } else if (!syncedClockOnce) {
                            syncedClockOnce = true
                            syncClockFromMicrosoftHttp()
                        } else {
                            false
                        }
                        // If server time differed noticeably, immediately retry THIS exact profile once!
                        if (adjusted && abs(clockSkewSec - prevSkew) >= 5L) {
                            retrySameProfile = true
                        }
                    }
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    lastError = t
                }
            }
        }

        if (saw403) {
            throw IllegalStateException(
                "微软云端拒绝 (HTTP 403)：当前代理节点 IP 被微软拦截，请在代理分流里将微软语音域名设为直连或换干净节点重试"
            )
        }
        throw IllegalStateException(
            "连接微软云端语音失败（${lastError?.message ?: "网络不可用"}），请检查网络或代理设置"
        )
    }

    private class HttpStatusException(
        val code: Int,
        val serverDateHeader: String?,
        msg: String
    ) : Exception(msg)

    private fun syncClockFromMicrosoftHttp(): Boolean {
        return try {
            val req = Request.Builder()
                .url("https://speech.platform.bing.com/")
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                val dateHdr = resp.header("Date") ?: return false
                adjustClockSkewFromHeader(dateHdr)
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun requestEdgeWebSocket(
        cleanText: String,
        ssmlVoiceName: String,
        speed: Float,
        pitch: Float,
        profile: EndpointProfile
    ): ByteArray = suspendCancellableCoroutine { cont ->
        val connId = UUID.randomUUID().toString().replace("-", "")
        val secMsGec = generateSecMsGec()
        val secMsGecVersion = "1-${profile.fullVersion}"
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)

        // Exact parameter order matching edge-tts 7.2.x
        val url = "${profile.baseUrl}" +
            "?${profile.tokenParamName}=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=$connId" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$secMsGecVersion"

        // Exact headers matching edge-tts 7.2.x (lowercase muid=, Accept-Encoding, en-US Accept-Language)
        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${profile.majorVersion}.0.0.0 Safari/537.36 Edg/${profile.majorVersion}.0.0.0"
            )
            .header("Accept-Encoding", "gzip, deflate, br, zstd")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val mp3Buffer = ByteArrayOutputStream(32768)
        val settled = AtomicBoolean(false)

        fun finishSuccess(data: ByteArray) {
            if (settled.compareAndSet(false, true) && cont.isActive) {
                cont.resume(data)
            }
        }

        fun finishError(err: Throwable) {
            if (settled.compareAndSet(false, true) && cont.isActive) {
                cont.resumeWithException(err)
            }
        }

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                try {
                    val ts = formatEdgeTimestamp()
                    val configPayload = "X-Timestamp:$ts\r\n" +
                        "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
                    webSocket.send(configPayload)

                    val reqId = UUID.randomUUID().toString().replace("-", "")
                    val ratePct = ((speed - 1.0f) * 100f).toInt().coerceIn(-50, 100)
                    val rateStr = if (ratePct >= 0) "+${ratePct}%" else "${ratePct}%"
                    val pitchHz = ((pitch - 1.0f) * 50f).toInt().coerceIn(-25, 25)
                    val pitchStr = if (pitchHz >= 0) "+${pitchHz}Hz" else "${pitchHz}Hz"
                    val escapedText = escapeXml(cleanText)

                    val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                        "<voice name='$ssmlVoiceName'>" +
                        "<prosody pitch='$pitchStr' rate='$rateStr' volume='+0%'>$escapedText</prosody>" +
                        "</voice></speak>"

                    val ssmlPayload = "X-RequestId:$reqId\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:${ts}Z\r\n" +
                        "Path:ssml\r\n\r\n" +
                        ssml
                    webSocket.send(ssmlPayload)
                } catch (t: Throwable) {
                    webSocket.cancel()
                    finishError(t)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    val data = bytes.toByteArray()
                    if (data.size < 2) return
                    val headerLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                    val payloadStart = 2 + headerLen
                    if (payloadStart <= data.size) {
                        val headerStr = String(data, 2, headerLen, Charsets.UTF_8)
                        if (headerStr.contains("Path:audio") && payloadStart < data.size) {
                            synchronized(mp3Buffer) {
                                mp3Buffer.write(data, payloadStart, data.size - payloadStart)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    webSocket.cancel()
                    finishError(t)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    if (text.contains("Path:turn.end")) {
                        val out = synchronized(mp3Buffer) { mp3Buffer.toByteArray() }
                        finishSuccess(out)
                        webSocket.close(1000, "done")
                    }
                } catch (t: Throwable) {
                    webSocket.cancel()
                    finishError(t)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                try {
                    webSocket.close(1000, null)
                } catch (_: Throwable) {}
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                try {
                    val out = synchronized(mp3Buffer) { mp3Buffer.toByteArray() }
                    if (out.isNotEmpty()) {
                        finishSuccess(out)
                    } else {
                        finishError(IllegalStateException("云端连接提前关闭 ($code)"))
                    }
                } catch (t: Throwable) {
                    finishError(t)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                try {
                    val httpCode = response?.code ?: -1
                    if (httpCode > 0) {
                        val dateHdr = response?.header("Date")
                        finishError(HttpStatusException(httpCode, dateHdr, "HTTP $httpCode"))
                    } else {
                        finishError(t)
                    }
                } catch (err: Throwable) {
                    finishError(err)
                }
            }
        })

        cont.invokeOnCancellation {
            settled.set(true)
            try {
                ws.cancel()
            } catch (_: Throwable) {}
        }
    }

    private fun generateSecMsGec(): String {
        val nowSec = (System.currentTimeMillis() / 1000L) + clockSkewSec
        var ticksSec = nowSec + WIN_EPOCH_SEC
        ticksSec -= (ticksSec % 300L)
        val ticks100ns = ticksSec * 10_000_000L
        val raw = "${ticks100ns}$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.US_ASCII))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02X", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun adjustClockSkewFromHeader(dateHeader: String): Boolean {
        return try {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val serverDate = fmt.parse(dateHeader) ?: return false
            val skew = (serverDate.time - System.currentTimeMillis()) / 1000L
            clockSkewSec = skew
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun formatEdgeTimestamp(): String {
        val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(System.currentTimeMillis() + clockSkewSec * 1000L))
    }

    private fun sanitizeTextForCloud(raw: String): String {
        val cleaned = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code in 0x00..0x08 || code == 0x0B || code == 0x0C || code in 0x0E..0x1F) {
                cleaned.append(' ')
            } else if (code in 0x200B..0x200F || code == 0xFEFF) {
                // Skip zero-width characters
            } else {
                cleaned.append(ch)
            }
        }
        return cleaned.toString()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[ \\t]+"), " ")
            .trim()
    }

    private fun escapeXml(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun decodeMp3ToMonoPcm16(mp3Bytes: ByteArray): EdgePcmAudio {
        if (mp3Bytes.isEmpty()) return EdgePcmAudio(ShortArray(0), 24000)

        val tmpMp3 = File(cacheDir, "edge_${UUID.randomUUID()}.mp3")
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            tmpMp3.writeBytes(mp3Bytes)
            extractor.setDataSource(tmpMp3.absolutePath)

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
                throw IllegalStateException("云端音频解码失败：未找到音轨")
            }

            extractor.selectTrack(trackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                24000
            }
            var channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val pcmByteOut = ByteArrayOutputStream(mp3Bytes.size * 6)
            var inputDone = false
            var outputDone = false
            var idleRounds = 0
            var scratch = ByteArray(16384)

            while (!outputDone && idleRounds < 400) {
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        progressed = true
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val sz = bufferInfo.size
                            if (scratch.size < sz) scratch = ByteArray(sz)
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + sz)
                            outBuf.get(scratch, 0, sz)
                            pcmByteOut.write(scratch, 0, sz)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
                if (progressed) {
                    idleRounds = 0
                } else {
                    idleRounds++
                }
            }

            val rawBytes = pcmByteOut.toByteArray()
            val ch = maxOf(1, channels)
            val frames = (rawBytes.size / 2) / ch
            val mono = ShortArray(frames)
            var p = 0
            if (ch == 1) {
                for (i in 0 until frames) {
                    val lo = rawBytes[p].toInt() and 0xFF
                    val hi = rawBytes[p + 1].toInt()
                    mono[i] = ((hi shl 8) or lo).toShort()
                    p += 2
                }
            } else {
                for (i in 0 until frames) {
                    var sum = 0
                    for (c in 0 until ch) {
                        val lo = rawBytes[p].toInt() and 0xFF
                        val hi = rawBytes[p + 1].toInt()
                        sum += ((hi shl 8) or lo).toShort().toInt()
                        p += 2
                    }
                    mono[i] = (sum / ch).toShort()
                }
            }

            val fade = minOf((sampleRate * 4) / 1000, frames / 4)
            if (fade > 0) {
                for (i in 0 until fade) {
                    val factor = i.toFloat() / fade.toFloat()
                    mono[i] = (mono[i] * factor).toInt().toShort()
                    val tailIdx = frames - 1 - i
                    mono[tailIdx] = (mono[tailIdx] * factor).toInt().toShort()
                }
            }

            return EdgePcmAudio(mono, sampleRate)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            try { tmpMp3.delete() } catch (_: Exception) {}
        }
    }

    fun shutdown() {
        synchronized(cacheLock) {
            pcmCache.clear()
        }
        client.dispatcher.cancelAll()
    }
}
