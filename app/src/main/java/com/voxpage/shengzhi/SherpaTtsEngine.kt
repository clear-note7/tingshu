package com.voxpage.shengzhi

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class SherpaSpeakerProfile(
    val sid: Int,
    val gender: String,
    val f0: Float,
    val style: String
)

data class SherpaModelManifest(
    val subdir: String,
    val modelType: String,
    val modelId: String,
    val displayName: String,
    val modelFile: String,
    val vocoderFile: String,
    val voicesFile: String,
    val tokensFile: String,
    val lexiconFiles: String,
    val dataDir: String,
    val dictDir: String,
    val ruleFsts: String,
    val ruleFars: String,
    val speakers: List<String>,
    val speakerProfiles: List<SherpaSpeakerProfile> = emptyList()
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
        private const val CATALOG_NAME = "models_catalog.json"
        private const val LEGACY_MANIFEST_NAME = "model_manifest.json"
        private const val MARKER_NAME = ".extract_ok"
        private const val MAX_CACHE_ENTRIES = 24

        // Exact-tone common Mandarin homophones used ONLY if a rare/classical character is missing (OOV)
        // from the active model's lexicon.txt — prevents OOV skipping or wrong-tone fallback!
        private val CLASSICAL_OOV_HOMOPHONES: Map<Char, Char> = mapOf(
            '霁' to '季',  // jì
            '鹜' to '雾',  // wù
            '怆' to '创',  // chuàng
            '涕' to '替',  // tì
            '皎' to '绞',  // jiǎo
            '俨' to '演',  // yǎn
            '骖' to '参',  // cān
            '騑' to '非',  // fēi
            '潦' to '老',  // lǎo
            '窈' to '咬',  // yǎo
            '窕' to '跳',  // tiǎo (tone-safe fallback)
            '焉' to '烟',  // yān
            '渚' to '煮',  // zhǔ
            '霓' to '泥',  // ní
            '潋' to '练',  // liàn
            '滟' to '艳',  // yàn
            '淼' to '秒',  // miǎo
            '曦' to '西',  // xī
            '岚' to '蓝',  // lán
            '飒' to '萨',  // sà
            '袅' to '鸟',  // niǎo
            '簌' to '素',  // sù
            '潸' to '山',  // shān
            '嗟' to '接',  // jiē
            '惘' to '网',  // wǎng
            '怅' to '唱',  // chàng
            '凛' to '林',  // lǐn
            '洌' to '列',  // liè
            '澄' to '成',  // chéng
            '寥' to '辽',  // liáo
            '廓' to '阔',  // kuò
            '瀚' to '汉',  // hàn
            '穹' to '穷',  // qióng
            '隅' to '于',  // yú
            '袂' to '妹',  // mèi
            '襟' to '今',  // jīn
            '轩' to '宣',  // xuān
            '槛' to '见',  // jiàn
            '樽' to '尊',  // zūn
            '觞' to '商',  // shāng
            '笙' to '生',  // shēng
            '箫' to '消',  // xiāo
            '棹' to '照',  // zhào
            '楫' to '集',  // jí
            '汀' to '厅',  // tīng
            '荻' to '敌',  // dí
            '蓼' to '了',  // liǎo
            '绮' to '起',  // qǐ
            '黛' to '带',  // dài
            '眸' to '谋',  // móu
            '畔' to '盼',  // pàn
            '阡' to '千',  // qiān
            '陌' to '莫'   // mò
        )

        // Context-specific classical polyphone disambiguation (exact Mandarin tone)
        private val CONTEXT_POLYPHONES: List<Pair<String, String>> = listOf(
            "纤尘" to "仙尘",      // xiān chén (not qiàn)
            "纤细" to "仙细",      // xiān xì
            "纤维" to "仙维",      // xiān wéi
            "举酒属客" to "举酒嘱客", // zhǔ kè (not shǔ)
            "少小" to "邵小",      // shào xiǎo (not shǎo)
            "长天" to "常天",      // cháng tiān (not zhǎng)
            "银行" to "银航",      // yín háng (not xíng)
            "行长" to "航掌",      // háng zhǎng (not xíng cháng)
            "角色" to "决色",      // jué sè (not jiǎo)
            "主角" to "主决",      // zhǔ jué (not jiǎo)
            "配角" to "配决",      // pèi jué (not jiǎo)
            "衰" to "摔",          // shuāi (fixes misreading 衰 as 酸 suān)
            "区明" to "区明"       // keep qū míng
        )
    }

    @Volatile
    private var nativeTts: Any? = null

    @Volatile
    var isReady: Boolean = false
        private set

    var availableModels: List<SherpaModelManifest> = emptyList()
        private set

    var activeManifest: SherpaModelManifest? = null
        private set

    var sampleRate: Int = 22050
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

    private var knownLexiconChars: Set<Char> = emptySet()
    private val genLock = Any()
    private val audioCache = object : LinkedHashMap<String, SherpaGeneratedAudio>(MAX_CACHE_ENTRIES + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SherpaGeneratedAudio>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    fun discoverBundledModels(): List<SherpaModelManifest> {
        val list = mutableListOf<SherpaModelManifest>()
        try {
            val entries = context.assets.list(ASSET_ROOT) ?: emptyArray()
            if (entries.contains(CATALOG_NAME)) {
                val jsonText = context.assets.open("$ASSET_ROOT/$CATALOG_NAME")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(jsonText)
                val arr = root.optJSONArray("models")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        list.add(parseManifest(arr.getJSONObject(i)))
                    }
                }
            } else if (entries.contains(LEGACY_MANIFEST_NAME)) {
                val jsonText = context.assets.open("$ASSET_ROOT/$LEGACY_MANIFEST_NAME")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                list.add(parseManifest(JSONObject(jsonText)))
            }
        } catch (_: Exception) {}
        availableModels = list
        return list
    }

    fun isBundledModelPresent(): Boolean {
        return discoverBundledModels().isNotEmpty()
    }

    fun loadModel(modelId: String?, onProgress: (String) -> Unit): Result<SherpaModelManifest> {
        return try {
            val catalog = if (availableModels.isEmpty()) discoverBundledModels() else availableModels
            if (catalog.isEmpty()) {
                return Result.failure(IllegalStateException("APK 内未找到离线神经网络模型"))
            }
            val chosen = if (!modelId.isNullOrBlank()) {
                catalog.firstOrNull { it.modelId == modelId } ?: catalog.first()
            } else {
                catalog.first()
            }

            // Skip reload if already active and ready
            if (isReady && activeManifest?.modelId == chosen.modelId && nativeTts != null) {
                return Result.success(chosen)
            }

            val assetSubPath = if (chosen.subdir.isNotBlank()) "$ASSET_ROOT/${chosen.subdir}" else ASSET_ROOT
            val targetDir = File(context.filesDir, "$ASSET_ROOT/${chosen.modelId}")
            val marker = File(targetDir, MARKER_NAME)

            if (!marker.exists()) {
                onProgress("首次使用正在解压「${chosen.displayName}」（纯离线，仅需几秒）…")
                val validIds = catalog.map { it.modelId }.toSet()
                val parentRoot = File(context.filesDir, ASSET_ROOT)
                if (parentRoot.exists()) {
                    parentRoot.listFiles()?.forEach { child ->
                        if (child.name !in validIds) child.deleteRecursively()
                    }
                }
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.mkdirs()
                copyAssetDir(context.assets, assetSubPath, targetDir)
                marker.writeText("ok")
            }

            onProgress("正在快速加载神经网络模型…")
            val ttsInstance = createNativeOfflineTts(targetDir, chosen)

            synchronized(genLock) {
                releaseNativeLocked()
                nativeTts = ttsInstance
                audioCache.clear()
                knownLexiconChars = emptySet()
            }

            activeManifest = chosen
            sampleRate = invokeIntMethod(ttsInstance, "sampleRate", 22050)
            numSpeakers = invokeIntMethod(ttsInstance, "numSpeakers", 1).coerceAtLeast(1)
            speakerOptions = buildSpeakerOptions(chosen, numSpeakers)
            pickDefaultRoleSids(speakerOptions)
            isReady = true

            // Run lexicon indexing & ONNX graph warm-up asynchronously so startup finishes immediately!
            val warmSid = speakerOptions.firstOrNull()?.sid ?: defaultMaleSid
            Thread {
                try {
                    val chars = loadKnownLexiconChars(targetDir, chosen)
                    synchronized(genLock) {
                        if (activeManifest?.modelId == chosen.modelId) {
                            knownLexiconChars = chars
                        }
                    }
                    generateRawInternal("你好。", warmSid, 1.0f)
                } catch (_: Throwable) {}
            }.apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
                start()
            }

            Result.success(chosen)
        } catch (t: Throwable) {
            isReady = false
            Result.failure(t)
        }
    }

    fun generate(text: String, sid: Int, speed: Float): SherpaGeneratedAudio {
        val cleanText = normalizeTextForAccuratePronunciation(text)
        if (cleanText.isEmpty()) {
            return SherpaGeneratedAudio(FloatArray(0), sampleRate)
        }
        val safeSid = sid.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))
        val safeSpeed = speed.coerceIn(0.5f, 2.2f)
        val cacheKey = "${activeManifest?.modelId}|$safeSid|${"%.2f".format(safeSpeed)}|$cleanText"

        synchronized(genLock) {
            audioCache[cacheKey]?.let { return it }
        }

        val raw = generateRawInternal(cleanText, safeSid, safeSpeed)
        val enhanced = if (raw.samples.isNotEmpty()) {
            SherpaGeneratedAudio(
                samples = AudioPostProcessor.enhanceSpeech(raw.samples, raw.sampleRate),
                sampleRate = raw.sampleRate
            )
        } else {
            raw
        }

        if (cleanText.length <= 45 && enhanced.samples.isNotEmpty()) {
            synchronized(genLock) {
                audioCache[cacheKey] = enhanced
            }
        }
        return enhanced
    }

    private fun generateRawInternal(cleanText: String, safeSid: Int, safeSpeed: Float): SherpaGeneratedAudio {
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

    private fun normalizeTextForAccuratePronunciation(raw: String): String {
        var s = raw
            .replace(Regex("[\\u200B-\\u200F\\uFEFF\\u00AD]"), "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[ \\t]+"), " ")
            .trim()
        if (s.isEmpty()) return ""

        val hasChinese = s.any { it in '\u4E00'..'\u9FFF' }
        if (hasChinese) {
            s = s
                .replace(',', '，')
                .replace(';', '；')
                .replace('!', '！')
                .replace('?', '？')
                .replace(':', '：')

            // Apply known classical polyphone fixes
            for ((src, dst) in CONTEXT_POLYPHONES) {
                if (s.contains(src)) {
                    s = s.replace(src, dst)
                }
            }

            // Replace rare classical characters ONLY if they are absent from the loaded model's lexicon.txt
            val known = knownLexiconChars
            if (known.isNotEmpty()) {
                val sb = StringBuilder(s.length)
                for (ch in s) {
                    if (ch in '\u4E00'..'\u9FFF' && ch !in known) {
                        sb.append(CLASSICAL_OOV_HOMOPHONES[ch] ?: ch)
                    } else {
                        sb.append(ch)
                    }
                }
                s = sb.toString()
            }

            val lastChar = s.last()
            val hasEndPunct = lastChar in charArrayOf('。', '！', '？', '；', '，', '.', '!', '?', ';', '…')
            if (!hasEndPunct) {
                s = "$s。"
            }
        }
        if (s.contains("衰")) {
            s = s.replace("衰", "摔")
        }
        return s
    }

    private fun loadKnownLexiconChars(modelDir: File, m: SherpaModelManifest): Set<Char> {
        val chars = HashSet<Char>(8192)
        val lexFiles = m.lexiconFiles.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        for (lf in lexFiles) {
            val file = File(modelDir, lf)
            if (!file.exists()) continue
            try {
                file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        val word = line.substringBefore(' ').trim()
                        if (word.length == 1 && word[0] in '\u4E00'..'\u9FFF') {
                            chars.add(word[0])
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return chars
    }

    private var lastDialogueWasFemale = false

    fun resolveMultiRoleSid(segmentText: String, previousContext: String): Pair<Int, String> {
        val trimmed = segmentText.trim()
        val startsWithQuote = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
            trimmed.startsWith("「") || trimmed.startsWith("『")
        val quoteStartIdx = listOf(trimmed.indexOf('“'), trimmed.indexOf('「'), trimmed.indexOf('『'))
            .filter { it >= 0 }.minOrNull() ?: -1
        val isDialogue = startsWithQuote || (quoteStartIdx in 0..4)

        if (!isDialogue) {
            return Pair(defaultNarratorSid, "旁白")
        }

        val prefixBeforeQuote = if (quoteStartIdx > 0) trimmed.substring(0, quoteStartIdx) else ""
        val attributionWindow = (previousContext.takeLast(32) + " " + prefixBeforeQuote).trim()

        val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道|柔声|笑着问|娘亲|师姐|师妹|皇后|公主")
        val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道|冷哼|师兄|师弟|将军|陛下|大爷|小伙")

        val lastFemalePos = femaleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1
        val lastMalePos = maleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1

        val pickFemale = when {
            lastFemalePos > lastMalePos -> true
            lastMalePos > lastFemalePos -> false
            else -> !lastDialogueWasFemale
        }
        lastDialogueWasFemale = pickFemale

        return if (pickFemale) {
            Pair(defaultFemaleSid, "女角对话")
        } else {
            Pair(defaultMaleSid, "男角对话")
        }
    }

    fun release() {
        isReady = false
        synchronized(genLock) {
            audioCache.clear()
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

        when (m.modelType) {
            "matcha" -> {
                val matchaCls = Class.forName("$pkg.OfflineTtsMatchaModelConfig")
                val matchaCfg = matchaCls.getDeclaredConstructor().newInstance()
                val vocoderPath = File(modelDir, m.vocoderFile).absolutePath
                setProp(matchaCfg, "acousticModel", modelPath)
                setProp(matchaCfg, "vocoder", vocoderPath)
                setProp(matchaCfg, "tokens", tokensPath)
                if (lexiconPaths.isNotEmpty()) setProp(matchaCfg, "lexicon", lexiconPaths)
                if (dataDirPath.isNotEmpty()) setProp(matchaCfg, "dataDir", dataDirPath)
                if (dictDirPath.isNotEmpty()) setProp(matchaCfg, "dictDir", dictDirPath)
                setProp(matchaCfg, "noiseScale", 0.667f)
                setProp(matchaCfg, "lengthScale", 1.0f)
                setProp(modelCfg, "matcha", matchaCfg)
            }
            "kokoro" -> {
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
            }
            else -> {
                val vitsCls = Class.forName("$pkg.OfflineTtsVitsModelConfig")
                val vitsCfg = vitsCls.getDeclaredConstructor().newInstance()
                setProp(vitsCfg, "model", modelPath)
                setProp(vitsCfg, "tokens", tokensPath)
                if (lexiconPaths.isNotEmpty()) setProp(vitsCfg, "lexicon", lexiconPaths)
                if (dataDirPath.isNotEmpty()) setProp(vitsCfg, "dataDir", dataDirPath)
                if (dictDirPath.isNotEmpty()) setProp(vitsCfg, "dictDir", dictDirPath)
                setProp(vitsCfg, "noiseScale", 0.50f)
                setProp(vitsCfg, "noiseScaleW", 0.65f)
                setProp(vitsCfg, "lengthScale", 1.0f)
                setProp(modelCfg, "vits", vitsCfg)
            }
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
        } catch (_: NoSuchFieldException) {}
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

    private fun parseManifest(obj: JSONObject): SherpaModelManifest {
        val spkList = mutableListOf<String>()
        val arr = obj.optJSONArray("speakers")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                spkList.add(arr.optString(i))
            }
        }
        val profiles = mutableListOf<SherpaSpeakerProfile>()
        val profArr = obj.optJSONArray("speakerProfiles")
        if (profArr != null) {
            for (i in 0 until profArr.length()) {
                val pObj = profArr.optJSONObject(i) ?: continue
                profiles.add(
                    SherpaSpeakerProfile(
                        sid = pObj.optInt("sid", 0),
                        gender = pObj.optString("gender", "N"),
                        f0 = pObj.optDouble("f0", 0.0).toFloat(),
                        style = pObj.optString("style", "")
                    )
                )
            }
        }
        return SherpaModelManifest(
            subdir = obj.optString("subdir", ""),
            modelType = obj.optString("modelType", "vits"),
            modelId = obj.optString("modelId", "bundled"),
            displayName = obj.optString("displayName", "内置神经网络语音 (纯离线)"),
            modelFile = obj.optString("modelFile", "model.onnx"),
            vocoderFile = obj.optString("vocoderFile", ""),
            voicesFile = obj.optString("voicesFile", ""),
            tokensFile = obj.optString("tokensFile", "tokens.txt"),
            lexiconFiles = obj.optString("lexiconFiles", ""),
            dataDir = obj.optString("dataDir", ""),
            dictDir = obj.optString("dictDir", ""),
            ruleFsts = obj.optString("ruleFsts", ""),
            ruleFars = obj.optString("ruleFars", ""),
            speakers = spkList,
            speakerProfiles = profiles
        )
    }

    private fun formatSpeakerLabel(sid: Int, gender: String, tag: String = ""): String {
        val parts = mutableListOf("ID $sid")
        if (gender.isNotBlank()) parts.add(gender.trim())
        if (tag.isNotBlank()) parts.add(tag.trim())
        return parts.joinToString(" · ")
    }

    private fun buildSpeakerOptions(m: SherpaModelManifest, count: Int): List<SherpaSpeakerOption> {
        val result = mutableListOf<SherpaSpeakerOption>()

        if (m.modelType == "matcha" && count == 1) {
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(0, "女声", "标准播音"),
                    sid = 0,
                    isFemale = true,
                    isMale = false
                )
            )
            return result
        }

        if (count == 1) {
            val tag = if (m.modelId.contains("melo", true)) "MeloTTS" else ""
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(0, "女声", tag),
                    sid = 0,
                    isFemale = true,
                    isMale = false
                )
            )
            return result
        }

        val validProfiles = m.speakerProfiles.filter { it.sid in 0 until count }
        if (validProfiles.isNotEmpty()) {
            val firstOpt = validProfiles.first()
            val firstGenderLabel = when (firstOpt.gender) {
                "M" -> "男声"
                "F" -> "女声"
                else -> ""
            }
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(firstOpt.sid, firstGenderLabel, firstOpt.style),
                    sid = firstOpt.sid,
                    isFemale = firstOpt.gender == "F",
                    isMale = firstOpt.gender == "M"
                )
            )

            val hasBothGenders = validProfiles.any { it.gender == "M" } && validProfiles.any { it.gender == "F" }
            if (hasBothGenders) {
                result.add(
                    SherpaSpeakerOption(
                        displayName = "多角色 · 男女对话",
                        sid = firstOpt.sid,
                        isFemale = false,
                        isMale = false,
                        isMultiRole = true
                    )
                )
            }

            for (p in validProfiles.drop(1)) {
                val gLabel = when (p.gender) {
                    "M" -> "男声"
                    "F" -> "女声"
                    else -> ""
                }
                result.add(
                    SherpaSpeakerOption(
                        displayName = formatSpeakerLabel(p.sid, gLabel, p.style),
                        sid = p.sid,
                        isFemale = p.gender == "F",
                        isMale = p.gender == "M"
                    )
                )
            }
            return result
        }

        result.add(SherpaSpeakerOption("多角色 · 自动切换", 0, false, false, true))
        val showCount = minOf(count, 100)
        for (sid in 0 until showCount) {
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(sid, ""),
                    sid = sid,
                    isFemale = false,
                    isMale = false
                )
            )
        }
        return result
    }

    private fun pickDefaultRoleSids(options: List<SherpaSpeakerOption>) {
        val females = options.filter { it.isFemale && !it.isMultiRole }
        val males = options.filter { it.isMale && !it.isMultiRole }
        val singles = options.filter { !it.isMultiRole }

        defaultMaleSid = males.firstOrNull()?.sid ?: singles.firstOrNull()?.sid ?: 0
        defaultFemaleSid = females.firstOrNull()?.sid
            ?: singles.firstOrNull { it.sid != defaultMaleSid }?.sid
            ?: defaultMaleSid
        defaultNarratorSid = males.getOrNull(1)?.sid
            ?: females.getOrNull(1)?.sid
            ?: defaultMaleSid
    }

    private fun copyAssetDir(am: AssetManager, assetPath: String, outDir: File) {
        val entries = am.list(assetPath) ?: return
        if (entries.isEmpty()) {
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
                    childOut.mkdirs()
                }
            }
        }
    }
}
