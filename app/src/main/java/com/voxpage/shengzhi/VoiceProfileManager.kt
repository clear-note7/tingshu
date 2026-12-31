package com.voxpage.shengzhi

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

enum class VoiceGender {
    NEUTRAL, FEMALE, MALE
}

enum class EmotionStyle(
    val displayName: String,
    val rateDelta: Float,
    val pitchDelta: Float
) {
    NEUTRAL("自然旁白", 0.00f, 0.00f),
    GENTLE("温柔治愈", -0.10f, 0.05f),
    CHEERFUL("开心轻快", 0.12f, 0.08f),
    PASSIONATE("激昂热血", 0.16f, 0.10f),
    SUSPENSE("低沉悬疑", -0.14f, -0.10f),
    SAD("悲伤深情", -0.16f, -0.07f),
    ANGRY("愤怒爆发", 0.15f, -0.08f)
}

data class VoicePreset(
    val displayName: String,
    val locale: Locale,
    val gender: VoiceGender = VoiceGender.NEUTRAL,
    val isMultiRole: Boolean = false,
    val isPassthrough: Boolean = false,
    val directVoiceName: String? = null
)

data class ResolvedSpeakParams(
    val voice: Voice?,
    val locale: Locale,
    val rate: Float,
    val pitch: Float,
    val roleLabel: String
)

object VoiceProfileManager {

    const val ENGINE_EDGE_ONLINE = "__EDGE_ONLINE_TTS__"
    const val ENGINE_SHERPA_PREFIX = "__SHERPA_MODEL__:"

    private var lastAndroidDialogueFemale = false

    // Strict non-overlapping gender detection (fixes bug where "female" matched "male" & "woman" matched "man"!)
    private val FEMALE_WORD_REGEX = Regex("(^|[^a-z])(female|woman|girl|lady|f)([^a-z]|$)")
    private val MALE_WORD_REGEX = Regex("(^|[^a-z])(male|man|boy|gentleman|m)([^a-z]|$)")

    private val KNOWN_FEMALE_NAMES = listOf(
        "xiaoxiao", "xiaoyi", "xiaolu", "xiaobei", "xiaoni", "xiaochen",
        "xiaohan", "xiaomeng", "xiaomo", "xiaoqiu", "xiaorui", "xiaoshuang",
        "xiaoxuan", "xiaoyan", "xiaoyou", "xiaozhen", "xiao", "小露", "晓晓", "晓伊", "女"
    )
    private val KNOWN_MALE_NAMES = listOf(
        "yunyi", "yunxi", "yunjian", "yunyang", "yunze", "yunhao", "yunfeng",
        "yunjie", "yunxia", "tianming", "云逸", "云希", "云健", "云扬", "天明", "男"
    )

    fun detectVoiceGender(voiceName: String): VoiceGender {
        val lower = voiceName.lowercase(Locale.US)
        if (KNOWN_FEMALE_NAMES.any { lower.contains(it) } || FEMALE_WORD_REGEX.containsMatchIn(lower)) {
            if (!KNOWN_MALE_NAMES.any { lower.contains(it) }) {
                return VoiceGender.FEMALE
            }
        }
        if (KNOWN_MALE_NAMES.any { lower.contains(it) } || MALE_WORD_REGEX.containsMatchIn(lower)) {
            return VoiceGender.MALE
        }
        return VoiceGender.NEUTRAL
    }

    fun isYunyiVoice(voiceName: String): Boolean {
        val lower = voiceName.lowercase(Locale.US)
        return lower.contains("yunyi") || lower.contains("云逸")
    }

    fun discoverEngineChoices(
        tts: TextToSpeech?,
        bundledModels: List<SherpaModelManifest>
    ): List<Pair<String, String?>> {
        val result = mutableListOf<Pair<String, String?>>()
        result.add("微软云端 · Yunyi Multilingual (免注册联网)" to ENGINE_EDGE_ONLINE)
        for (m in bundledModels) {
            result.add(m.displayName to "$ENGINE_SHERPA_PREFIX${m.modelId}")
        }
        result.add("系统默认引擎 (直通原声)" to null)

        val engines = try {
            tts?.engines ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        for (info in engines) {
            val pkg = info.name ?: continue
            val rawLabel = info.label?.takeIf { it.isNotBlank() } ?: pkg
            val tag = when {
                pkg.contains("multitts", true) || rawLabel.contains("multitts", true) -> "MultiTTS (直通真实音源)"
                pkg.contains("sherpa", true) || rawLabel.contains("sherpa", true) -> "Sherpa-ONNX 外部引擎"
                pkg.contains("espeak", true) || rawLabel.contains("espeak", true) -> "eSpeak 开源引擎"
                pkg.contains("ttsserver", true) || pkg.contains("ttsrv", true) -> "TTS Server (本机)"
                pkg.contains("iflytek", true) -> "讯飞语音 ($rawLabel)"
                else -> rawLabel
            }
            result.add(tag to pkg)
        }
        return result.distinctBy { it.second }
    }

    fun getOfflineVoices(tts: TextToSpeech): List<Voice> {
        return try {
            tts.voices
                ?.filter { !it.isNetworkConnectionRequired }
                ?.sortedWith(
                    compareByDescending<Voice> { isYunyiVoice(it.name) }
                        .thenByDescending { it.quality }
                )
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun buildRealAndroidTtsPresets(tts: TextToSpeech): List<VoicePreset> {
        val list = mutableListOf<VoicePreset>()

        val offlineVoices = getOfflineVoices(tts)
            .filter { v ->
                val lang = v.locale?.language.orEmpty()
                lang == "zh" || lang == "en" || lang == "ja"
            }
            .take(60)

        // Pin real Yunyi Multilingual / Yunyi to #1 if installed in the selected local engine!
        val yunyiVoices = offlineVoices.filter { isYunyiVoice(it.name) }
        for (v in yunyiVoices) {
            val shortName = v.name.substringAfterLast('#').ifBlank { v.name }
            val localeTag = v.locale?.toLanguageTag().orEmpty()
            list.add(
                VoicePreset(
                    displayName = "ID $shortName · 男声 · Yunyi Multilingual · $localeTag",
                    locale = v.locale ?: Locale.SIMPLIFIED_CHINESE,
                    gender = VoiceGender.MALE,
                    directVoiceName = v.name
                )
            )
        }

        list.add(
            VoicePreset(
                displayName = "引擎原声直通（保留 MultiTTS/系统原配音色）",
                locale = Locale.SIMPLIFIED_CHINESE,
                isPassthrough = true
            )
        )
        list.add(
            VoicePreset(
                displayName = "多角色 · 本机真男女对话",
                locale = Locale.SIMPLIFIED_CHINESE,
                isMultiRole = true
            )
        )

        for (v in offlineVoices) {
            if (isYunyiVoice(v.name)) continue
            val shortName = v.name.substringAfterLast('#').ifBlank { v.name }
            val localeTag = v.locale?.toLanguageTag().orEmpty()
            val detected = detectVoiceGender(v.name)
            val genderTag = when (detected) {
                VoiceGender.FEMALE -> "女声"
                VoiceGender.MALE -> "男声"
                VoiceGender.NEUTRAL -> "中性"
            }
            list.add(
                VoicePreset(
                    displayName = "ID $shortName · $genderTag · $localeTag",
                    locale = v.locale ?: Locale.SIMPLIFIED_CHINESE,
                    gender = detected,
                    directVoiceName = v.name
                )
            )
        }

        if (offlineVoices.isEmpty()) {
            list.add(VoicePreset("中文（普通话）", Locale.SIMPLIFIED_CHINESE))
            list.add(VoicePreset("English (US)", Locale.US))
        }
        return list
    }

    fun computeEmotionProsody(
        emotion: EmotionStyle,
        emotionIntensity: Float,
        userRate: Float,
        userPitch: Float,
        segmentText: String,
        preserveNeuralTones: Boolean = false
    ): Pair<Float, Float> {
        val intensity = emotionIntensity.coerceIn(0f, 1f)
        var pRate = 0f
        var pPitch = 0f
        if (segmentText.contains("！") || segmentText.contains("!")) {
            pRate += 0.04f * intensity
            if (!preserveNeuralTones) pPitch += 0.05f * intensity
        } else if (segmentText.contains("？") || segmentText.contains("?")) {
            if (!preserveNeuralTones) pPitch += 0.04f * intensity
        } else if (segmentText.contains("……") || segmentText.contains("...")) {
            pRate -= 0.08f * intensity
            if (!preserveNeuralTones) pPitch -= 0.03f * intensity
        }
        val finalRate = (userRate + emotion.rateDelta * intensity + pRate).coerceIn(0.5f, 2.2f)
        val finalPitch = if (preserveNeuralTones) {
            userPitch.coerceIn(0.5f, 1.8f)
        } else {
            (userPitch + emotion.pitchDelta * intensity + pPitch).coerceIn(0.5f, 1.8f)
        }
        return Pair(finalRate, finalPitch)
    }

    fun resolveBestVoice(
        tts: TextToSpeech,
        locale: Locale,
        gender: VoiceGender,
        directVoiceName: String? = null
    ): Voice? {
        val offline = getOfflineVoices(tts)
        if (offline.isEmpty()) return null

        if (!directVoiceName.isNullOrBlank()) {
            offline.firstOrNull { it.name == directVoiceName }?.let { return it }
        }

        val langMatches = offline.filter { v ->
            v.locale?.language.equals(locale.language, ignoreCase = true)
        }
        val pool = if (langMatches.isNotEmpty()) langMatches else offline

        var best: Voice? = null
        var bestScore = Int.MIN_VALUE
        for (v in pool) {
            val detected = detectVoiceGender(v.name)
            var score = v.quality / 100
            if (v.locale == locale) score += 10
            if (gender == VoiceGender.MALE && isYunyiVoice(v.name)) score += 30

            when (gender) {
                VoiceGender.MALE -> {
                    if (detected == VoiceGender.MALE) score += 25
                    if (detected == VoiceGender.FEMALE) score -= 25
                }
                VoiceGender.FEMALE -> {
                    if (detected == VoiceGender.FEMALE) score += 25
                    if (detected == VoiceGender.MALE) score -= 25
                }
                VoiceGender.NEUTRAL -> {}
            }
            if (score > bestScore) {
                bestScore = score
                best = v
            }
        }
        return best
    }

    fun resolveParamsForSegment(
        tts: TextToSpeech,
        preset: VoicePreset,
        emotion: EmotionStyle,
        emotionIntensity: Float,
        userRate: Float,
        userPitch: Float,
        segmentText: String,
        previousContext: String = ""
    ): ResolvedSpeakParams {
        val (rate, pitch) = computeEmotionProsody(emotion, emotionIntensity, userRate, userPitch, segmentText)

        if (preset.isPassthrough) {
            return ResolvedSpeakParams(
                voice = null,
                locale = preset.locale,
                rate = rate,
                pitch = pitch,
                roleLabel = "原声直通"
            )
        }

        var effectiveGender = preset.gender
        var roleLabel = preset.displayName
        if (preset.isMultiRole) {
            val trimmed = segmentText.trim()
            val startsWithQuote = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
                trimmed.startsWith("「") || trimmed.startsWith("『")
            val quoteStartIdx = listOf(trimmed.indexOf('“'), trimmed.indexOf('「'), trimmed.indexOf('『'))
                .filter { it >= 0 }.minOrNull() ?: -1
            val isDialogue = startsWithQuote || (quoteStartIdx in 0..4)

            if (isDialogue) {
                val prefixBeforeQuote = if (quoteStartIdx > 0) trimmed.substring(0, quoteStartIdx) else ""
                val attributionWindow = (previousContext.takeLast(32) + " " + prefixBeforeQuote).trim()
                val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道|柔声|娘亲|师姐|师妹")
                val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道|冷哼|师兄|师弟|将军|陛下")
                val lastF = femaleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1
                val lastM = maleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1
                val pickFemale = when {
                    lastF > lastM -> true
                    lastM > lastF -> false
                    else -> !lastAndroidDialogueFemale
                }
                lastAndroidDialogueFemale = pickFemale
                effectiveGender = if (pickFemale) VoiceGender.FEMALE else VoiceGender.MALE
                roleLabel = if (pickFemale) "女角对话" else "男角对话"
            } else {
                effectiveGender = VoiceGender.NEUTRAL
                roleLabel = "旁白"
            }
        }

        val voice = resolveBestVoice(
            tts = tts,
            locale = preset.locale,
            gender = effectiveGender,
            directVoiceName = if (preset.isMultiRole) null else preset.directVoiceName
        )

        return ResolvedSpeakParams(
            voice = voice,
            locale = preset.locale,
            rate = rate,
            pitch = pitch,
            roleLabel = roleLabel
        )
    }
}
