package com.voxpage.shengzhi

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class SherpaAsrManifest(
    val modelType: String,
    val modelId: String,
    val displayName: String,
    val modelFile: String,
    val tokensFile: String
)

class SherpaAsrEngine(private val context: Context) {

    companion object {
        private const val ASSET_ROOT = "sherpa_asr_model"
        private const val MANIFEST_NAME = "asr_manifest.json"
        private const val MARKER_NAME = ".extract_ok"
        const val SAMPLE_RATE = 16000
    }

    @Volatile
    private var nativeRecognizer: Any? = null

    @Volatile
    var isReady: Boolean = false
        private set

    var manifest: SherpaAsrManifest? = null
        private set

    private val asrLock = Any()

    fun isBundledModelPresent(): Boolean {
        return try {
            val entries = context.assets.list(ASSET_ROOT)
            entries != null && entries.contains(MANIFEST_NAME)
        } catch (_: Exception) {
            false
        }
    }

    fun ensureInitialized(onProgress: (String) -> Unit): Result<SherpaAsrManifest> {
        synchronized(asrLock) {
            if (isReady && nativeRecognizer != null && manifest != null) {
                return Result.success(manifest!!)
            }
        }

        return try {
            val jsonText = context.assets.open("$ASSET_ROOT/$MANIFEST_NAME")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseManifest(JSONObject(jsonText))

            val targetDir = File(context.filesDir, "$ASSET_ROOT/${parsed.modelId}")
            val marker = File(targetDir, MARKER_NAME)
            if (!marker.exists()) {
                onProgress("首次使用正在解压离线语音识别模型（仅需几秒）…")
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

            onProgress("正在加载离线语音识别模型…")
            val recInstance = createNativeOfflineRecognizer(targetDir, parsed)
            synchronized(asrLock) {
                releaseNativeLocked()
                nativeRecognizer = recInstance
                manifest = parsed
                isReady = true
            }
            Result.success(parsed)
        } catch (t: Throwable) {
            isReady = false
            Result.failure(t)
        }
    }

    fun transcribe(samples16k: FloatArray): String {
        if (samples16k.size < SAMPLE_RATE / 5) return "" // Ignore <200ms fragments

        synchronized(asrLock) {
            val rec = nativeRecognizer ?: throw IllegalStateException("离线语音识别引擎尚未加载")
            val createStreamMethod = rec.javaClass.methods.firstOrNull {
                it.name == "createStream" && it.parameterTypes.isEmpty()
            } ?: throw IllegalStateException("未找到 OfflineRecognizer.createStream()")

            val stream = createStreamMethod.invoke(rec)
                ?: throw IllegalStateException("createStream() 返回空")

            try {
                val acceptMethod = stream.javaClass.methods.firstOrNull { m ->
                    m.name == "acceptWaveform" &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == FloatArray::class.java &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                } ?: throw IllegalStateException("未找到 OfflineStream.acceptWaveform(FloatArray, Int)")
                acceptMethod.invoke(stream, samples16k, SAMPLE_RATE)

                val decodeMethod = rec.javaClass.methods.firstOrNull { m ->
                    m.name == "decode" && m.parameterTypes.size == 1 && m.parameterTypes[0].isAssignableFrom(stream.javaClass)
                } ?: throw IllegalStateException("未找到 OfflineRecognizer.decode(OfflineStream)")
                decodeMethod.invoke(rec, stream)

                val getResultMethod = rec.javaClass.methods.firstOrNull { m ->
                    m.name == "getResult" && m.parameterTypes.size == 1 && m.parameterTypes[0].isAssignableFrom(stream.javaClass)
                } ?: throw IllegalStateException("未找到 OfflineRecognizer.getResult(OfflineStream)")
                val resultObj = getResultMethod.invoke(rec, stream) ?: return ""

                val rawText = extractText(resultObj)
                return cleanRecognizedText(rawText)
            } finally {
                try {
                    stream.javaClass.methods.firstOrNull { it.name == "release" && it.parameterTypes.isEmpty() }
                        ?.invoke(stream)
                } catch (_: Exception) {}
            }
        }
    }

    fun release() {
        isReady = false
        synchronized(asrLock) {
            releaseNativeLocked()
        }
    }

    private fun releaseNativeLocked() {
        val inst = nativeRecognizer ?: return
        try {
            inst.javaClass.methods.firstOrNull { it.name == "release" && it.parameterTypes.isEmpty() }
                ?.invoke(inst)
        } catch (_: Exception) {}
        nativeRecognizer = null
    }

    private fun cleanRecognizedText(raw: String): String {
        // Strip SenseVoice special metadata tags like <|zh|><|NEUTRAL|><|Speech|><|withitn|>
        var text = raw.replace(Regex("<\\|[^|]*\\|>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        // Remove stray spaces inserted between consecutive Chinese characters or before Chinese punctuation
        text = text.replace(Regex("(?<=[\\u4E00-\\u9FFF])\\s+(?=[\\u4E00-\\u9FFF，。！？；：、])"), "")
        text = text.replace(Regex("(?<=[，。！？；：、])\\s+(?=[\\u4E00-\\u9FFF])"), "")
        return text.trim()
    }

    private fun extractText(resultObj: Any): String {
        val getter = resultObj.javaClass.methods.firstOrNull {
            it.name == "getText" && it.parameterTypes.isEmpty()
        }
        if (getter != null) {
            return (getter.invoke(resultObj) as? String).orEmpty()
        }
        return try {
            val f = resultObj.javaClass.getDeclaredField("text")
            f.isAccessible = true
            (f.get(resultObj) as? String).orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun createNativeOfflineRecognizer(modelDir: File, m: SherpaAsrManifest): Any {
        val pkg = "com.k2fsa.sherpa.onnx"
        val recCls = Class.forName("$pkg.OfflineRecognizer")
        val cfgCls = Class.forName("$pkg.OfflineRecognizerConfig")
        val featCls = Class.forName("$pkg.FeatureConfig")
        val modelCfgCls = Class.forName("$pkg.OfflineModelConfig")

        val cfg = cfgCls.getDeclaredConstructor().newInstance()
        val feat = featCls.getDeclaredConstructor().newInstance()
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()

        setProp(feat, "sampleRate", SAMPLE_RATE)
        setProp(feat, "featureDim", 80)

        val modelPath = File(modelDir, m.modelFile).absolutePath
        val tokensPath = File(modelDir, m.tokensFile).absolutePath

        if (m.modelType == "sense_voice") {
            val svCls = Class.forName("$pkg.OfflineSenseVoiceModelConfig")
            val svCfg = svCls.getDeclaredConstructor().newInstance()
            setProp(svCfg, "model", modelPath)
            setProp(svCfg, "language", "zh")
            setProp(svCfg, "useInverseTextNormalization", true)
            setProp(svCfg, "useItn", true)
            setProp(modelCfg, "senseVoice", svCfg)
        } else {
            val pfCls = Class.forName("$pkg.OfflineParaformerModelConfig")
            val pfCfg = pfCls.getDeclaredConstructor().newInstance()
            setProp(pfCfg, "model", modelPath)
            setProp(modelCfg, "paraformer", pfCfg)
        }

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        setProp(modelCfg, "tokens", tokensPath)
        setProp(modelCfg, "numThreads", threads)
        setProp(modelCfg, "debug", false)
        setProp(modelCfg, "provider", "cpu")

        setProp(cfg, "featConfig", feat)
        setProp(cfg, "modelConfig", modelCfg)
        setProp(cfg, "decodingMethod", "greedy_search")

        val ctorWithAsset = recCls.constructors.firstOrNull { c ->
            c.parameterTypes.size == 2 &&
                c.parameterTypes[0] == AssetManager::class.java &&
                c.parameterTypes[1] == cfgCls
        }
        if (ctorWithAsset != null) {
            return ctorWithAsset.newInstance(null, cfg)
        }
        val ctorSingle = recCls.getConstructor(cfgCls)
        return ctorSingle.newInstance(cfg)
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

    private fun parseManifest(obj: JSONObject): SherpaAsrManifest {
        return SherpaAsrManifest(
            modelType = obj.optString("modelType", "sense_voice"),
            modelId = obj.optString("modelId", "bundled_asr"),
            displayName = obj.optString("displayName", "内置离线语音识别"),
            modelFile = obj.optString("modelFile", "model.int8.onnx"),
            tokensFile = obj.optString("tokensFile", "tokens.txt")
        )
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
