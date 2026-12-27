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

    const val ENGINE_SHERPA_PREFIX = "__SHERPA_MODEL__:"

    /**
     * 发现手机上真实可用的本地离线 TTS 引擎（内置 Sherpa-ONNX 排第一，随后是 MultiTTS / 系统引擎等）
     */
    fun discoverEngineChoices(
        tts: TextToSpeech?,
        bundledModels: List<SherpaModelManifest>
    ): List<Pair<String, String?>> {
        val result = mutableListOf<Pair<String, String?>>()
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
                ?.sortedByDescending { it.quality }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 针对外部/系统 TTS 引擎（如 MultiTTS），绝不伪造假音色，只列出「原声直通」+ 真实枚举到的本机离线音色
     */
    fun buildRealAndroidTtsPresets(tts: TextToSpeech): List<VoicePreset> {
        val list = mutableListOf<VoicePreset>()
        list.add(
            VoicePreset(
                displayName = "引擎原声直通（保留 MultiTTS/系统原配音色）",
                locale = Locale.SIMPLIFIED_CHINESE,
                isPassthrough = true
            )
        )
        list.add(
            VoicePreset(
                displayName = "多角色智能配音（调用本机男女离线音色）",
                locale = Locale.SIMPLIFIED_CHINESE,
                isMultiRole = true
            )
        )

        val offlineVoices = getOfflineVoices(tts)
            .filter { v ->
                val lang = v.locale?.language.orEmpty()
                lang == "zh" || lang == "en" || lang == "ja"
            }
            .take(50)

        for (v in offlineVoices) {
            val shortName = v.name.substringAfterLast('#').ifBlank { v.name }
            val localeTag = v.locale?.toLanguageTag().orEmpty()
            val lowerName = v.name.lowercase(Locale.US)
            val genderTag = when {
                lowerName.contains("female") || lowerName.contains("woman") || lowerName.contains("girl") || lowerName.contains("xiaoxiao") || lowerName.contains("xiaolu") -> "女声"
                lowerName.contains("male") || lowerName.contains("man") || lowerName.contains("boy") || lowerName.contains("yunxi") || lowerName.contains("yunjian") -> "男声"
                else -> "中性"
            }
            list.add(
                VoicePreset(
                    displayName = "ID $shortName · $genderTag · $localeTag",
                    locale = v.locale ?: Locale.SIMPLIFIED_CHINESE,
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
        // For neural TTS models, keep pitch faithful to userPitch so Mandarin 4-tones are NEVER warped!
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

        val maleHints = listOf("male", "man", "boy", "yunxi", "yunjian", "yunyang", "男", "-m-", "_m_")
        val femaleHints = listOf("female", "woman", "girl", "xiaoxiao", "xiaoyi", "xiaolu", "女", "-f-", "_f_")

        var best: Voice? = null
        var bestScore = Int.MIN_VALUE
        for (v in pool) {
            val lower = v.name.lowercase(Locale.US)
            var score = v.quality / 100
            if (v.locale == locale) score += 10
            when (gender) {
                VoiceGender.MALE -> {
                    if (maleHints.any { lower.contains(it) }) score += 20
                    if (femaleHints.any { lower.contains(it) }) score -= 10
                }
                VoiceGender.FEMALE -> {
                    if (femaleHints.any { lower.contains(it) }) score += 20
                    if (maleHints.any { lower.contains(it) }) score -= 10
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
            // Pure passthrough: never override engine's own configured voice (e.g. MultiTTS Xiaolu)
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
            val isDialogue = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
                trimmed.startsWith("「") || trimmed.startsWith("『") ||
                trimmed.contains("“") || trimmed.contains("「")
            if (isDialogue) {
                val probe = "$previousContext $trimmed"
                val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道")
                val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道")
                val fHit = femaleCue.containsMatchIn(probe)
                val mHit = maleCue.containsMatchIn(probe)
                effectiveGender = when {
                    fHit && !mHit -> VoiceGender.FEMALE
                    mHit && !fHit -> VoiceGender.MALE
                    trimmed.length % 2 == 0 -> VoiceGender.FEMALE
                    else -> VoiceGender.MALE
                }
                roleLabel = if (effectiveGender == VoiceGender.FEMALE) "女角对话" else "男角对话"
            } else {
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
