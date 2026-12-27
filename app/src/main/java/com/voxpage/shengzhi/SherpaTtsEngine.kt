package com.voxpage.shengzhi

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class SherpaModelManifest(
    val modelType: String,
    val modelId: String,
    val displayName: String,
    val modelFile: String,
    val voicesFile: String,
    val tokensFile: String,
    val lexiconFiles: String,
    val dataDir: String,
    val dictDir: String,
    val ruleFsts: String,
    val ruleFars: String = "",
    val speakers: List<String>
)

data class SherpaSpeakerOption(
    val displayName: String,
    val sid: Int,
    val isFemale: Boolean,
    val isMale: Boolean,
    val isMultiRole: Boolean = false
)

data class SherpaGeneratedAudio(
    val samples: FloatArray,
    val sampleRate: Int
)

class SherpaTtsEngine(private val context: Context) {

    companion object {
        private const val ASSET_ROOT = "sherpa_tts_model"
        private const val MANIFEST_NAME = "model_manifest.json"
        private const val MARKER_NAME = ".extract_ok"
    }

    @Volatile
    private var nativeTts: Any? = null

    @Volatile
    var isReady: Boolean = false
        private set

    var manifest: SherpaModelManifest? = null
        private set

    var sampleRate: Int = 24000
        private set

    var numSpeakers: Int = 1
        private set

    var speakerOptions: List<SherpaSpeakerOption> = emptyList()
        private set

    var defaultNarratorSid: Int = 0
        private set
    var defaultFemaleSid: Int = 0
        private set
    var defaultMaleSid: Int = 0
        private set

    private val genLock = Any()

    fun isBundledModelPresent(): Boolean {
        return try {
            val list = context.assets.list(ASSET_ROOT)
            list != null && list.contains(MANIFEST_NAME)
        } catch (_: Exception) {
            false
        }
    }

    fun initialize(onProgress: (String) -> Unit): Result<SherpaModelManifest> {
        return try {
            val jsonText = context.assets.open("$ASSET_ROOT/$MANIFEST_NAME")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseManifest(jsonText)
            manifest = parsed

            val targetDir = File(context.filesDir, "$ASSET_ROOT/${parsed.modelId}")
            val marker = File(targetDir, MARKER_NAME)
            if (!marker.exists()) {
                onProgress("首次启动正在解压内置神经网络语音模型（纯离线，约需数秒）…")
                // Remove older model folders to save storage
                val parentRoot = File(context.filesDir, ASSET_ROOT)
                if (parentRoot.exists()) {
                    parentRoot.listFiles()?.forEach { child ->
                        if (child.name != parsed.modelId) child.deleteRecursively()
                    }
                }
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.mkdirs()
                copyAssetDir(context.assets, ASSET_ROOT, targetDir)
                marker.writeText("ok")
            }

            onProgress("正在加载本地神经网络语音模型…")
            val ttsInstance = createNativeOfflineTts(targetDir, parsed)
            synchronized(genLock) {
                releaseNativeLocked()
                nativeTts = ttsInstance
            }

            sampleRate = invokeIntMethod(ttsInstance, "sampleRate", 24000)
            numSpeakers = invokeIntMethod(ttsInstance, "numSpeakers", 1).coerceAtLeast(1)
            speakerOptions = buildSpeakerOptions(parsed, numSpeakers)
            pickDefaultRoleSids(speakerOptions)
            isReady = true
            Result.success(parsed)
        } catch (t: Throwable) {
            isReady = false
            Result.failure(t)
        }
    }

    private fun normalizeTextForAccuratePronunciation(raw: String): String {
        // Strip zero-width & control characters that confuse Chinese G2P / jieba tokenization
        var s = raw
            .replace(Regex("[\\u200B-\\u200F\\uFEFF\\u00AD]"), "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[ \\t]+"), " ")
            .trim()
        if (s.isEmpty()) return ""

        val hasChinese = s.any { it in '\u4E00'..'\u9FFF' }
        if (hasChinese) {
            // Normalize ASCII punctuation in Chinese text so prosody & tone sandhi behave accurately
            s = s
                .replace(',', '，')
                .replace(';', '；')
                .replace('!', '！')
                .replace('?', '？')
                .replace(':', '：')
            // Stabilize very short inputs (e.g. 1-6 Chinese chars without ending punctuation)
            // so the neural duration predictor never clips or misreads the last character
            val lastChar = s.last()
            val hasEndPunct = lastChar in charArrayOf('。', '！', '？', '；', '，', '.', '!', '?', ';', '…')
            if (!hasEndPunct) {
                s = "$s。"
            }
        }
        return s
    }

    fun generate(text: String, sid: Int, speed: Float): SherpaGeneratedAudio {
        val cleanText = normalizeTextForAccuratePronunciation(text)
        if (cleanText.isEmpty()) {
            return SherpaGeneratedAudio(FloatArray(0), sampleRate)
        }
        val safeSid = sid.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))
        val safeSpeed = speed.coerceIn(0.5f, 2.2f)

        synchronized(genLock) {
            val inst = nativeTts ?: throw IllegalStateException("内置神经网络语音引擎尚未就绪")
            val genMethod = inst.javaClass.methods.firstOrNull { m ->
                m.name == "generate" &&
                    m.parameterTypes.size == 3 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[2] == Float::class.javaPrimitiveType
            } ?: throw IllegalStateException("未找到 OfflineTts.generate(String, Int, Float) 方法")

            val audioObj = genMethod.invoke(inst, cleanText, safeSid, safeSpeed)
                ?: throw IllegalStateException("神经网络语音生成返回空结果")

            val samples = extractFloatArray(audioObj, "getSamples", "samples")
            val rate = extractInt(audioObj, "getSampleRate", "sampleRate", sampleRate)
            return SherpaGeneratedAudio(samples, rate)
        }
    }

    fun resolveMultiRoleSid(segmentText: String, previousContext: String): Pair<Int, String> {
        val trimmed = segmentText.trim()
        val isDialogue = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
            trimmed.startsWith("「") || trimmed.startsWith("『") ||
            trimmed.contains("“") || trimmed.contains("「")

        if (!isDialogue) {
            return Pair(defaultNarratorSid, "旁白")
        }
        val probe = "$previousContext $trimmed"
        val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道")
        val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道")
        val fHit = femaleCue.containsMatchIn(probe)
        val mHit = maleCue.containsMatchIn(probe)

        return when {
            fHit && !mHit -> Pair(defaultFemaleSid, "女角对话")
            mHit && !fHit -> Pair(defaultMaleSid, "男角对话")
            trimmed.length % 2 == 0 -> Pair(defaultFemaleSid, "角色女声")
            else -> Pair(defaultMaleSid, "角色男声")
        }
    }

    fun release() {
        isReady = false
        synchronized(genLock) {
            releaseNativeLocked()
        }
    }

    private fun releaseNativeLocked() {
        val inst = nativeTts ?: return
        try {
            inst.javaClass.methods.firstOrNull { it.name == "release" && it.parameterTypes.isEmpty() }
                ?.invoke(inst)
        } catch (_: Exception) {}
        nativeTts = null
    }

    private fun createNativeOfflineTts(modelDir: File, m: SherpaModelManifest): Any {
        val pkg = "com.k2fsa.sherpa.onnx"
        val ttsCls = Class.forName("$pkg.OfflineTts")
        val cfgCls = Class.forName("$pkg.OfflineTtsConfig")
        val modelCfgCls = Class.forName("$pkg.OfflineTtsModelConfig")

        val ttsCfg = cfgCls.getDeclaredConstructor().newInstance()
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()

        val modelPath = File(modelDir, m.modelFile).absolutePath
        val tokensPath = if (m.tokensFile.isNotBlank()) File(modelDir, m.tokensFile).absolutePath else ""
        val dataDirPath = if (m.dataDir.isNotBlank()) File(modelDir, m.dataDir).absolutePath else ""
        val dictDirPath = if (m.dictDir.isNotBlank()) File(modelDir, m.dictDir).absolutePath else ""
        val lexiconPaths = m.lexiconFiles.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }
        val fstPaths = m.ruleFsts.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }
        val farPaths = m.ruleFars.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }

        if (m.modelType == "kokoro") {
            val kokoroCls = Class.forName("$pkg.OfflineTtsKokoroModelConfig")
            val kokoroCfg = kokoroCls.getDeclaredConstructor().newInstance()
            val voicesPath = if (m.voicesFile.isNotBlank()) File(modelDir, m.voicesFile).absolutePath else ""
            setProp(kokoroCfg, "model", modelPath)
            setProp(kokoroCfg, "voices", voicesPath)
            setProp(kokoroCfg, "tokens", tokensPath)
            if (dataDirPath.isNotEmpty()) setProp(kokoroCfg, "dataDir", dataDirPath)
            if (dictDirPath.isNotEmpty()) setProp(kokoroCfg, "dictDir", dictDirPath)
            if (lexiconPaths.isNotEmpty()) setProp(kokoroCfg, "lexicon", lexiconPaths)
            setProp(kokoroCfg, "lengthScale", 1.0f)
            setProp(modelCfg, "kokoro", kokoroCfg)
        } else {
            val vitsCls = Class.forName("$pkg.OfflineTtsVitsModelConfig")
            val vitsCfg = vitsCls.getDeclaredConstructor().newInstance()
            setProp(vitsCfg, "model", modelPath)
            setProp(vitsCfg, "tokens", tokensPath)
            if (lexiconPaths.isNotEmpty()) setProp(vitsCfg, "lexicon", lexiconPaths)
            if (dataDirPath.isNotEmpty()) setProp(vitsCfg, "dataDir", dataDirPath)
            if (dictDirPath.isNotEmpty()) setProp(vitsCfg, "dictDir", dictDirPath)
            setProp(vitsCfg, "noiseScale", 0.667f)
            setProp(vitsCfg, "noiseScaleW", 0.8f)
            setProp(vitsCfg, "lengthScale", 1.0f)
            setProp(modelCfg, "vits", vitsCfg)
        }

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        setProp(modelCfg, "numThreads", threads)
        setProp(modelCfg, "debug", false)
        setProp(modelCfg, "provider", "cpu")

        setProp(ttsCfg, "model", modelCfg)
        if (fstPaths.isNotEmpty()) setProp(ttsCfg, "ruleFsts", fstPaths)
        if (farPaths.isNotEmpty()) setProp(ttsCfg, "ruleFars", farPaths)
        setProp(ttsCfg, "maxNumSentences", 1)

        val ctor = ttsCls.getConstructor(AssetManager::class.java, cfgCls)
        return ctor.newInstance(null, ttsCfg)
    }

    private fun setProp(target: Any, propName: String, value: Any) {
        val cap = propName.replaceFirstChar { it.uppercaseChar() }
        val setterName = "set$cap"
        val method = target.javaClass.methods.firstOrNull { m ->
            m.name == setterName && m.parameterTypes.size == 1 && isAssignable(m.parameterTypes[0], value.javaClass)
        }
        if (method != null) {
            method.invoke(target, value)
            return
        }
        try {
            val field = target.javaClass.getDeclaredField(propName)
            field.isAccessible = true
            field.set(target, value)
        } catch (_: NoSuchFieldException) {
            // Optional field not present in this Sherpa-ONNX release; safely skip
        }
    }

    private fun isAssignable(paramType: Class<*>, valueType: Class<*>): Boolean {
        if (paramType.isAssignableFrom(valueType)) return true
        return when (paramType) {
            Int::class.javaPrimitiveType -> valueType == Int::class.javaObjectType
            Float::class.javaPrimitiveType -> valueType == Float::class.javaObjectType
            Boolean::class.javaPrimitiveType -> valueType == Boolean::class.javaObjectType
            else -> false
        }
    }

    private fun invokeIntMethod(target: Any, methodName: String, fallback: Int): Int {
        return try {
            val m = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterTypes.isEmpty() }
            (m?.invoke(target) as? Number)?.toInt() ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun extractFloatArray(obj: Any, getterName: String, fieldName: String): FloatArray {
        val m = obj.javaClass.methods.firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
        if (m != null) {
            return (m.invoke(obj) as? FloatArray) ?: FloatArray(0)
        }
        val f = obj.javaClass.getDeclaredField(fieldName)
        f.isAccessible = true
        return (f.get(obj) as? FloatArray) ?: FloatArray(0)
    }

    private fun extractInt(obj: Any, getterName: String, fieldName: String, fallback: Int): Int {
        val m = obj.javaClass.methods.firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
        if (m != null) {
            return (m.invoke(obj) as? Number)?.toInt() ?: fallback
        }
        return try {
            val f = obj.javaClass.getDeclaredField(fieldName)
            f.isAccessible = true
            (f.get(obj) as? Number)?.toInt() ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun parseManifest(jsonStr: String): SherpaModelManifest {
        val obj = JSONObject(jsonStr)
        val spkList = mutableListOf<String>()
        val arr = obj.optJSONArray("speakers")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                spkList.add(arr.optString(i))
            }
        }
        return SherpaModelManifest(
            modelType = obj.optString("modelType", "kokoro"),
            modelId = obj.optString("modelId", "bundled"),
            displayName = obj.optString("displayName", "内置神经网络语音 (纯离线)"),
            modelFile = obj.optString("modelFile", "model.onnx"),
            voicesFile = obj.optString("voicesFile", ""),
            tokensFile = obj.optString("tokensFile", "tokens.txt"),
            lexiconFiles = obj.optString("lexiconFiles", ""),
            dataDir = obj.optString("dataDir", ""),
            dictDir = obj.optString("dictDir", ""),
            ruleFsts = obj.optString("ruleFsts", ""),
            ruleFars = obj.optString("ruleFars", ""),
            speakers = spkList
        )
    }

    private fun formatSpeakerLabel(sid: Int, gender: String, tag: String): String {
        val cleanTag = tag.trim().ifEmpty { "Kokoro" }
        return "ID $sid · $gender · $cleanTag"
    }

    private fun buildSpeakerOptions(m: SherpaModelManifest, count: Int): List<SherpaSpeakerOption> {
        val result = mutableListOf<SherpaSpeakerOption>()
        val shortTag = when {
            m.modelType == "kokoro" -> "Kokoro"
            m.modelId.contains("melo", true) -> "MeloTTS"
            else -> m.modelId.uppercase().ifBlank { "VITS" }
        }

        // Emotional narrator style annotations for flagship Kokoro v1.1-zh voices
        val styleHints = mapOf(
            "zf_001" to "温润情感博主",
            "zf_002" to "知性深夜电台",
            "zf_003" to "清甜故事女声",
            "zf_004" to "温柔治愈旁白",
            "zf_005" to "柔和叙事女声",
            "zf_006" to "大方播音女声",
            "zf_007" to "细腻散文女声",
            "zf_008" to "灵动解说女声",
            "zm_009" to "磁性情感男声",
            "zm_010" to "沉稳深夜电台",
            "zm_011" to "浑厚有声书男声",
            "zm_012" to "温暖青年男声",
            "zm_013" to "儒雅叙事男声",
            "zm_014" to "清朗播音男声",
            "zf_xiaoxiao" to "温润情感博主",
            "zf_xiaoyi" to "灵动故事女声",
            "zf_xiaobei" to "知性深夜电台",
            "zf_xiaoni" to "温柔治愈旁白",
            "zm_yunxi" to "温暖青年男声",
            "zm_yunjian" to "浑厚有声书男声",
            "zm_yunyang" to "磁性情感男声",
            "zm_yunxia" to "清朗少年男声"
        )

        if (m.modelType == "kokoro" && m.speakers.isNotEmpty()) {
            val zhFemale = mutableListOf<SherpaSpeakerOption>()
            val zhMale = mutableListOf<SherpaSpeakerOption>()
            val enOthers = mutableListOf<SherpaSpeakerOption>()

            for (sid in 0 until minOf(count, m.speakers.size)) {
                val raw = m.speakers[sid]
                val style = styleHints[raw]
                when {
                    raw.startsWith("zf_") -> {
                        val suffix = if (style != null) "$style · $shortTag" else "${raw.removePrefix("zf_")} · $shortTag"
                        zhFemale.add(
                            SherpaSpeakerOption(
                                formatSpeakerLabel(sid, "女声", suffix),
                                sid, isFemale = true, isMale = false
                            )
                        )
                    }
                    raw.startsWith("zm_") -> {
                        val suffix = if (style != null) "$style · $shortTag" else "${raw.removePrefix("zm_")} · $shortTag"
                        zhMale.add(
                            SherpaSpeakerOption(
                                formatSpeakerLabel(sid, "男声", suffix),
                                sid, isFemale = false, isMale = true
                            )
                        )
                    }
                    else -> {
                        val isF = raw.startsWith("af_") || raw.startsWith("bf_")
                        val isM = raw.startsWith("am_") || raw.startsWith("bm_")
                        val gLabel = if (isF) "英文女声" else if (isM) "英文男声" else "英文"
                        enOthers.add(
                            SherpaSpeakerOption(
                                formatSpeakerLabel(sid, gLabel, "$raw · $shortTag"),
                                sid, isFemale = false, isMale = false
                            )
                        )
                    }
                }
            }

            val defaultSid = zhFemale.firstOrNull()?.sid ?: 0
            if (zhFemale.isNotEmpty() && zhMale.isNotEmpty()) {
                result.add(
                    SherpaSpeakerOption(
                        displayName = "多角色 · 情感旁白+男女对话 · $shortTag",
                        sid = defaultSid,
                        isFemale = false,
                        isMale = false,
                        isMultiRole = true
                    )
                )
            }
            // Chinese female & male voices FIRST (sorted by ID), English voices at the very bottom
            result.addAll((zhFemale + zhMale).sortedBy { it.sid })
            result.addAll(enOthers.sortedBy { it.sid })
            return result
        }

        if (m.modelType == "kokoro" && count == 103) {
            result.add(SherpaSpeakerOption("多角色 · 情感旁白+男女对话 · $shortTag", 3, false, false, true))
            val zhList = mutableListOf<SherpaSpeakerOption>()
            val enList = mutableListOf<SherpaSpeakerOption>()
            for (sid in 0 until count) {
                when (sid) {
                    in 3..57 -> {
                        val hint = when (sid) {
                            3 -> "温润情感博主 · $shortTag"
                            4 -> "知性深夜电台 · $shortTag"
                            5 -> "清甜故事女声 · $shortTag"
                            6 -> "温柔治愈旁白 · $shortTag"
                            else -> shortTag
                        }
                        zhList.add(SherpaSpeakerOption(formatSpeakerLabel(sid, "女声", hint), sid, true, false))
                    }
                    in 58..102 -> {
                        val hint = when (sid) {
                            58 -> "磁性情感男声 · $shortTag"
                            59 -> "沉稳深夜电台 · $shortTag"
                            60 -> "浑厚有声书男声 · $shortTag"
                            61 -> "温暖青年男声 · $shortTag"
                            else -> shortTag
                        }
                        zhList.add(SherpaSpeakerOption(formatSpeakerLabel(sid, "男声", hint), sid, false, true))
                    }
                    else -> enList.add(SherpaSpeakerOption(formatSpeakerLabel(sid, "英文女声", shortTag), sid, false, false))
                }
            }
            result.addAll(zhList)
            result.addAll(enList)
            return result
        }

        if (m.modelType == "kokoro" && count == 53) {
            result.add(SherpaSpeakerOption("多角色 · 情感旁白+男女对话 · $shortTag", 47, false, false, true))
            val map53 = mapOf(
                45 to ("女声" to "知性深夜电台"),
                46 to ("女声" to "温柔治愈旁白"),
                47 to ("女声" to "温润情感博主"),
                48 to ("女声" to "灵动故事女声"),
                49 to ("男声" to "浑厚有声书男声"),
                50 to ("男声" to "温暖青年男声"),
                51 to ("男声" to "清朗少年男声"),
                52 to ("男声" to "磁性情感男声")
            )
            for (sid in map53.keys.sorted()) {
                val (g, h) = map53.getValue(sid)
                result.add(SherpaSpeakerOption(formatSpeakerLabel(sid, g, "$h · $shortTag"), sid, g == "女声", g == "男声"))
            }
            return result
        }

        if (count > 1) {
            result.add(SherpaSpeakerOption("多角色 · 自动切换男女 · $shortTag", 0, false, false, true))
        }
        val showCount = minOf(count, 60)
        for (sid in 0 until showCount) {
            val isF = sid % 2 == 0
            val g = if (isF) "女声" else "男声"
            result.add(SherpaSpeakerOption(formatSpeakerLabel(sid, g, shortTag), sid, isF, !isF))
        }
        return result
    }

    private fun pickDefaultRoleSids(options: List<SherpaSpeakerOption>) {
        val females = options.filter { it.isFemale && !it.isMultiRole }
        val males = options.filter { it.isMale && !it.isMultiRole }
        defaultFemaleSid = females.firstOrNull()?.sid ?: 0
        defaultMaleSid = males.firstOrNull()?.sid ?: (if (numSpeakers > 1) 1 else 0)
        // Prefer a second distinct female/male voice for narrator when available
        defaultNarratorSid = females.getOrNull(1)?.sid ?: defaultFemaleSid
    }

    private fun copyAssetDir(am: AssetManager, assetPath: String, outDir: File) {
        val entries = am.list(assetPath) ?: return
        if (entries.isEmpty()) {
            // It's a file
            am.open(assetPath).use { input ->
                FileOutputStream(outDir).use { output ->
                    input.copyTo(output, 65536)
                }
            }
            return
        }
        outDir.mkdirs()
        for (entry in entries) {
            val childAsset = "$assetPath/$entry"
            val subEntries = am.list(childAsset)
            val childOut = File(outDir, entry)
            if (subEntries != null && subEntries.isNotEmpty()) {
                copyAssetDir(am, childAsset, childOut)
            } else {
                try {
                    am.open(childAsset).use { input ->
                        FileOutputStream(childOut).use { output ->
                            input.copyTo(output, 65536)
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Empty directory inside assets; create directory instead
                    childOut.mkdirs()
                }
            }
        }
    }
}
