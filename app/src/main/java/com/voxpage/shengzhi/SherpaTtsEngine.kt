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

    fun generate(text: String, sid: Int, speed: Float): SherpaGeneratedAudio {
        val cleanText = text.trim()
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

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        setProp(modelCfg, "numThreads", threads)
        setProp(modelCfg, "debug", false)
        setProp(modelCfg, "provider", "cpu")

        setProp(ttsCfg, "model", modelCfg)
        if (fstPaths.isNotEmpty()) setProp(ttsCfg, "ruleFsts", fstPaths)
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
            speakers = spkList
        )
    }

    private fun buildSpeakerOptions(m: SherpaModelManifest, count: Int): List<SherpaSpeakerOption> {
        val result = mutableListOf<SherpaSpeakerOption>()

        if (m.modelType == "kokoro" && m.speakers.isNotEmpty()) {
            val zhFemale = mutableListOf<SherpaSpeakerOption>()
            val zhMale = mutableListOf<SherpaSpeakerOption>()
            val enOthers = mutableListOf<SherpaSpeakerOption>()

            val friendlyMap = mapOf(
                "zf_xiaoxiao" to "晓晓 · 甜美自然女声",
                "zf_xiaoyi" to "晓伊 · 灵动少女女声",
                "zf_xiaobei" to "晓北 · 温柔知性女声",
                "zf_xiaoni" to "晓妮 · 温润叙事女声",
                "zm_yunxi" to "云希 · 阳光青年男声",
                "zm_yunjian" to "云健 · 浑厚说书男声",
                "zm_yunyang" to "云扬 · 磁性播音男声",
                "zm_yunxia" to "云夏 · 清朗少年男声"
            )

            for (sid in 0 until minOf(count, m.speakers.size)) {
                val raw = m.speakers[sid]
                val pretty = friendlyMap[raw]
                when {
                    raw.startsWith("zf_") -> {
                        val label = pretty ?: "中文女声 · ${raw.removePrefix("zf_")} (ID $sid)"
                        zhFemale.add(SherpaSpeakerOption(label, sid, isFemale = true, isMale = false))
                    }
                    raw.startsWith("zm_") -> {
                        val label = pretty ?: "中文男声 · ${raw.removePrefix("zm_")} (ID $sid)"
                        zhMale.add(SherpaSpeakerOption(label, sid, isFemale = false, isMale = true))
                    }
                    else -> {
                        val isF = raw.startsWith("af_") || raw.startsWith("bf_")
                        val isM = raw.startsWith("am_") || raw.startsWith("bm_")
                        enOthers.add(SherpaSpeakerOption("英文音色 · $raw (ID $sid)", sid, isFemale = isF, isMale = isM))
                    }
                }
            }

            // Put the best Chinese female & male voices right at the top, followed by multi-role and all others
            val topFemale = zhFemale.take(6)
            val topMale = zhMale.take(6)
            val defaultSid = topFemale.firstOrNull()?.sid ?: 0
            if (zhFemale.isNotEmpty() && zhMale.isNotEmpty()) {
                result.add(
                    SherpaSpeakerOption(
                        displayName = "多角色智能配音（旁白 + 真实男女声对话）",
                        sid = defaultSid,
                        isFemale = false,
                        isMale = false,
                        isMultiRole = true
                    )
                )
            }
            // Interleave top female & male voices first for effortless discovery
            val maxTop = maxOf(topFemale.size, topMale.size)
            for (i in 0 until maxTop) {
                if (i < topFemale.size) result.add(topFemale[i])
                if (i < topMale.size) result.add(topMale[i])
            }
            result.addAll(zhFemale.drop(6))
            result.addAll(zhMale.drop(6))
            result.addAll(enOthers)
            return result
        }

        // Known fallback for kokoro v1.0 (53 speakers) if speakers.json wasn't fetched
        if (m.modelType == "kokoro" && count == 53) {
            result.add(SherpaSpeakerOption("多角色智能配音（旁白 + 真实男女声对话）", 47, false, false, true))
            result.add(SherpaSpeakerOption("晓晓 · 甜美自然女声 (ID 47)", 47, true, false))
            result.add(SherpaSpeakerOption("云希 · 阳光青年男声 (ID 50)", 50, false, true))
            result.add(SherpaSpeakerOption("晓伊 · 灵动少女女声 (ID 48)", 48, true, false))
            result.add(SherpaSpeakerOption("云健 · 浑厚说书男声 (ID 49)", 49, false, true))
            result.add(SherpaSpeakerOption("晓北 · 温柔知性女声 (ID 45)", 45, true, false))
            result.add(SherpaSpeakerOption("云扬 · 磁性播音男声 (ID 52)", 52, false, true))
            result.add(SherpaSpeakerOption("晓妮 · 温润叙事女声 (ID 46)", 46, true, false))
            result.add(SherpaSpeakerOption("云夏 · 清朗少年男声 (ID 51)", 51, false, true))
            return result
        }

        // Known fallback for kokoro v1.1-zh (103 speakers) if speakers.json wasn't fetched
        if (m.modelType == "kokoro" && count == 103) {
            result.add(SherpaSpeakerOption("多角色智能配音（旁白 + 真实男女声对话）", 3, false, false, true))
            for (sid in 3..57) {
                result.add(SherpaSpeakerOption("中文女声 #${sid - 2} (ID $sid)", sid, true, false))
            }
            for (sid in 58..102) {
                result.add(SherpaSpeakerOption("中文男声 #${sid - 57} (ID $sid)", sid, false, true))
            }
            for (sid in 0..2) {
                result.add(SherpaSpeakerOption("英文女声 #${sid + 1} (ID $sid)", sid, true, false))
            }
            return result
        }

        // Generic / AISHELL-3 multi-speaker VITS model (fast offline multi-speaker)
        if (count > 1) {
            result.add(SherpaSpeakerOption("多角色智能配音（极速旁白+男女对话）", 0, false, false, true))
        }
        val showCount = minOf(count, 40)
        for (sid in 0 until showCount) {
            val tag = if (sid % 2 == 0) "女声" else "男声"
            result.add(SherpaSpeakerOption("VITS $tag #${sid + 1} (ID $sid)", sid, sid % 2 == 0, sid % 2 == 1))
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
