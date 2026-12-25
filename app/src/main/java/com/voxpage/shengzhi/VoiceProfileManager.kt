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
    GENTLE("温柔治愈", -0.14f, 0.08f),
    CHEERFUL("开心轻快", 0.16f, 0.14f),
    PASSIONATE("激昂热血", 0.22f, 0.16f),
    SUSPENSE("低沉悬疑", -0.18f, -0.16f),
    SAD("悲伤深情", -0.22f, -0.10f),
    ANGRY("愤怒爆发", 0.20f, -0.12f)
}

data class VoicePreset(
    val displayName: String,
    val locale: Locale,
    val gender: VoiceGender = VoiceGender.NEUTRAL,
    val pitchOffset: Float = 0.0f,
    val rateOffset: Float = 0.0f,
    val isMultiRole: Boolean = false,
    val preferredKeywords: List<String> = emptyList(),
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

    fun buildCuratedPresets(): List<VoicePreset> = listOf(
        VoicePreset(
            displayName = "小露-超品质（温柔女声）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.04f,
            rateOffset = -0.02f,
            preferredKeywords = listOf("xiaolu", "lu", "female", "f", "woman")
        ),
        VoicePreset(
            displayName = "小露-高品质（温柔女声）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.02f,
            rateOffset = 0.0f,
            preferredKeywords = listOf("xiaolu", "lu", "female", "f", "woman")
        ),
        VoicePreset(
            displayName = "多角色智能配音（旁白+男女对话）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.NEUTRAL,
            isMultiRole = true
        ),
        VoicePreset(
            displayName = "豆包风格 · 甜美知性女声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.08f,
            rateOffset = 0.02f,
            preferredKeywords = listOf("doubao", "xiaoxiao", "zh-cn", "female", "f")
        ),
        VoicePreset(
            displayName = "豆包风格 · 磁性沉稳男声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.MALE,
            pitchOffset = -0.18f,
            rateOffset = -0.03f,
            preferredKeywords = listOf("doubao", "yunxi", "yunjian", "male", "m")
        ),
        VoicePreset(
            displayName = "MultiTTS · 阳光青年男声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.MALE,
            pitchOffset = -0.10f,
            rateOffset = 0.04f,
            preferredKeywords = listOf("multitts", "multi", "male", "yunxi", "m")
        ),
        VoicePreset(
            displayName = "MultiTTS · 灵动少女女声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.14f,
            rateOffset = 0.05f,
            preferredKeywords = listOf("multitts", "multi", "female", "xiaoyi", "f")
        ),
        VoicePreset(
            displayName = "番茄畅听风格 · 温润说书女声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.00f,
            rateOffset = -0.04f,
            preferredKeywords = listOf("fanqie", "story", "xiaochen", "female", "f")
        ),
        VoicePreset(
            displayName = "番茄畅听风格 · 浑厚评书男声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.MALE,
            pitchOffset = -0.22f,
            rateOffset = -0.05f,
            preferredKeywords = listOf("fanqie", "story", "yunjian", "male", "m")
        ),
        VoicePreset(
            displayName = "开源免费 · 清甜女声（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = 0.12f,
            rateOffset = 0.02f,
            preferredKeywords = listOf("sherpa", "vits", "piper", "espeak", "female", "f")
        ),
        VoicePreset(
            displayName = "开源免费 · 浑厚大叔音（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.MALE,
            pitchOffset = -0.26f,
            rateOffset = -0.06f,
            preferredKeywords = listOf("sherpa", "vits", "piper", "espeak", "male", "m")
        ),
        VoicePreset(
            displayName = "开源免费 · 清朗少年音（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.MALE,
            pitchOffset = 0.06f,
            rateOffset = 0.06f,
            preferredKeywords = listOf("sherpa", "vits", "boy", "youth", "male")
        ),
        VoicePreset(
            displayName = "开源免费 · 温柔御姐音（离线）",
            locale = Locale.SIMPLIFIED_CHINESE,
            gender = VoiceGender.FEMALE,
            pitchOffset = -0.06f,
            rateOffset = -0.05f,
            preferredKeywords = listOf("sherpa", "vits", "female", "woman")
        ),
        VoicePreset(
            displayName = "中文（普通话）",
            locale = Locale.SIMPLIFIED_CHINESE
        ),
        VoicePreset(
            displayName = "中文（繁体）",
            locale = Locale.TRADITIONAL_CHINESE
        ),
        VoicePreset(
            displayName = "English (US)",
            locale = Locale.US
        ),
        VoicePreset(
            displayName = "English (UK)",
            locale = Locale.UK
        ),
        VoicePreset(
            displayName = "日本語",
            locale = Locale.JAPANESE
        ),
        VoicePreset(
            displayName = "系统默认",
            locale = Locale.getDefault()
        )
    )

    fun discoverEngineChoices(tts: TextToSpeech): List<Pair<String, String?>> {
        val result = mutableListOf<Pair<String, String?>>()
        result.add("系统默认引擎" to null)
        val engines = try {
            tts.engines ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        for (info in engines) {
            val pkg = info.name ?: continue
            val rawLabel = info.label?.takeIf { it.isNotBlank() } ?: pkg
            val tag = when {
                pkg.contains("multitts", true) || rawLabel.contains("multitts", true) -> "MultiTTS (离线)"
                pkg.contains("sherpa", true) || rawLabel.contains("sherpa", true) -> "Sherpa-ONNX 开源离线"
                pkg.contains("espeak", true) || rawLabel.contains("espeak", true) -> "eSpeak 开源离线"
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

    fun buildFullPresetList(tts: TextToSpeech): List<VoicePreset> {
        val list = mutableListOf<VoicePreset>()
        val curated = buildCuratedPresets()
        for (preset in curated) {
            val avail = try {
                tts.isLanguageAvailable(preset.locale)
            } catch (_: Exception) {
                TextToSpeech.LANG_AVAILABLE
            }
            if (avail >= TextToSpeech.LANG_AVAILABLE ||
                preset.locale == Locale.SIMPLIFIED_CHINESE ||
                preset.displayName == "系统默认"
            ) {
                list.add(preset)
            }
        }

        // Append locally installed offline voices (e.g. MultiTTS / Sherpa-ONNX / eSpeak / System voice packs)
        val offlineVoices = getOfflineVoices(tts)
            .filter { v ->
                val lang = v.locale?.language.orEmpty()
                lang == "zh" || lang == "en" || lang == "ja"
            }
            .take(30)

        for (v in offlineVoices) {
            val shortName = v.name.substringAfterLast('#').ifBlank { v.name }
            val localeTag = v.locale?.toLanguageTag().orEmpty()
            val label = "本机离线 · $shortName ($localeTag)"
            list.add(
                VoicePreset(
                    displayName = label,
                    locale = v.locale ?: Locale.SIMPLIFIED_CHINESE,
                    directVoiceName = v.name
                )
            )
        }
        return list
    }

    fun resolveBestVoice(
        tts: TextToSpeech,
        locale: Locale,
        gender: VoiceGender,
        keywords: List<String>,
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

        val maleHints = listOf("male", "man", "boy", "yunxi", "yunjian", "yunyang", "男", "-m-", "_m_", "dfd", "cdo")
        val femaleHints = listOf("female", "woman", "girl", "xiaoxiao", "xiaoyi", "xiaolu", "女", "-f-", "_f_", "cdd", "cbd")

        var best: Voice? = null
        var bestScore = Int.MIN_VALUE
        for (v in pool) {
            val lower = v.name.lowercase(Locale.US)
            var score = v.quality / 100
            if (v.locale == locale) score += 10
            for (kw in keywords) {
                if (lower.contains(kw.lowercase(Locale.US))) score += 12
            }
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

    /**
     * 计算单段文本的动态朗读参数（结合角色预设 + 多角色对话识别 + 情绪与情感强度 0..100%）
     */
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
        val intensity = emotionIntensity.coerceIn(0f, 1f)
        var effectiveGender = preset.gender
        var rolePitchDelta = preset.pitchOffset
        var roleRateDelta = preset.rateOffset
        var roleLabel = preset.displayName

        if (preset.isMultiRole) {
            val trimmed = segmentText.trim()
            val isDialogue = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
                trimmed.startsWith("「") || trimmed.startsWith("『") ||
                trimmed.contains("“") || trimmed.contains("「")

            if (isDialogue) {
                val contextProbe = (previousContext + " " + trimmed)
                val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道")
                val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道")
                val fHit = femaleCue.containsMatchIn(contextProbe)
                val mHit = maleCue.containsMatchIn(contextProbe)
                if (fHit && !mHit) {
                    effectiveGender = VoiceGender.FEMALE
                    rolePitchDelta = 0.12f
                    roleRateDelta = 0.03f
                    roleLabel = "女角对话"
                } else if (mHit && !fHit) {
                    effectiveGender = VoiceGender.MALE
                    rolePitchDelta = -0.18f
                    roleRateDelta = -0.02f
                    roleLabel = "男角对话"
                } else {
                    // Alternate softly by hash if no explicit pronoun cue
                    val pickFemale = (trimmed.length % 2 == 0)
                    effectiveGender = if (pickFemale) VoiceGender.FEMALE else VoiceGender.MALE
                    rolePitchDelta = if (pickFemale) 0.10f else -0.15f
                    roleRateDelta = 0.02f
                    roleLabel = if (pickFemale) "角色女声" else "角色男声"
                }
            } else {
                effectiveGender = VoiceGender.NEUTRAL
                rolePitchDelta = -0.02f
                roleRateDelta = -0.02f
                roleLabel = "旁白"
            }
        }

        // Dynamic punctuation prosody scaled by emotionIntensity
        var punctuationPitch = 0f
        var punctuationRate = 0f
        if (segmentText.contains("！") || segmentText.contains("!")) {
            punctuationPitch += 0.10f * intensity
            punctuationRate += 0.08f * intensity
        } else if (segmentText.contains("？") || segmentText.contains("?")) {
            punctuationPitch += 0.08f * intensity
        } else if (segmentText.contains("……") || segmentText.contains("...")) {
            punctuationRate -= 0.10f * intensity
            punctuationPitch -= 0.05f * intensity
        }

        val finalRate = (userRate + roleRateDelta + emotion.rateDelta * intensity + punctuationRate)
            .coerceIn(0.5f, 2.2f)
        val finalPitch = (userPitch + rolePitchDelta + emotion.pitchDelta * intensity + punctuationPitch)
            .coerceIn(0.5f, 1.8f)

        val voice = resolveBestVoice(
            tts = tts,
            locale = preset.locale,
            gender = effectiveGender,
            keywords = preset.preferredKeywords,
            directVoiceName = if (preset.isMultiRole) null else preset.directVoiceName
        )

        return ResolvedSpeakParams(
            voice = voice,
            locale = preset.locale,
            rate = finalRate,
            pitch = finalPitch,
            roleLabel = roleLabel
        )
    }
}
