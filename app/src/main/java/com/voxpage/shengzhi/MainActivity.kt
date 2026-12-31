package com.voxpage.shengzhi

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val uiExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is kotlinx.coroutines.CancellationException) {
            mainHandler.post {
                isSpeaking = false
                updateSpeakButton()
                setStatus("语音引擎提示：${throwable.message ?: throwable.javaClass.simpleName}")
            }
        }
    }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + uiExceptionHandler)

    // Header & Tabs
    private lateinit var tvVersion: TextView
    private lateinit var btnTogglePanel: TextView
    private lateinit var tvCharCount: TextView
    private lateinit var tabDocToAudio: TextView
    private lateinit var tabAudioToDoc: TextView
    private lateinit var panelDocToAudio: LinearLayout
    private lateinit var panelAudioToDoc: LinearLayout
    private var isDocToAudioTab = true
    private var isPanelCollapsed = false

    // Text -> Audio views
    private lateinit var btnImportTxt: TextView
    private lateinit var btnImportPdf: TextView
    private lateinit var btnPaste: TextView
    private lateinit var btnClear: TextView
    private lateinit var spinnerEngine: Spinner
    private lateinit var spinnerEmotion: Spinner
    private lateinit var spinnerVoice: Spinner
    private lateinit var btnPreviewVoice: TextView
    private lateinit var btnRandomSample: TextView
    private lateinit var tvRate: TextView
    private lateinit var seekRate: SeekBar
    private lateinit var tvPitch: TextView
    private lateinit var seekPitch: SeekBar
    private lateinit var tvEmotionIntensity: TextView
    private lateinit var seekEmotionIntensity: SeekBar
    private lateinit var cbTapToPlay: CheckBox
    private lateinit var btnSpeak: TextView
    private lateinit var btnExportWav: TextView
    private lateinit var btnExportM4a: TextView
    private lateinit var btnTtsBack15: TextView
    private lateinit var btnTtsBack5: TextView
    private lateinit var btnTtsForward5: TextView
    private lateinit var btnTtsForward15: TextView
    private lateinit var spinnerWavQuality: Spinner
    private lateinit var spinnerSampleRate: Spinner
    private lateinit var spinnerBitrate: Spinner
    private lateinit var layoutWavProgress: LinearLayout
    private lateinit var tvWavPercent: TextView
    private lateinit var tvWavTime: TextView
    private lateinit var progressWavExport: ProgressBar

    // Audio -> Text views
    private lateinit var btnDictate: TextView
    private lateinit var btnImportAudio: TextView
    private lateinit var cbContinuous: CheckBox
    private lateinit var cbTimestamp: CheckBox
    private lateinit var btnRecognizeFile: TextView
    private lateinit var layoutAudioPlayer: LinearLayout
    private lateinit var tvAudioName: TextView
    private lateinit var tvAudioTime: TextView
    private lateinit var seekAudio: SeekBar
    private lateinit var btnAudioPlay: TextView
    private lateinit var btnAudioBack15: TextView
    private lateinit var btnAudioBack: TextView
    private lateinit var btnAudioForward: TextView
    private lateinit var btnAudioForward15: TextView
    private lateinit var btnAudioSpeed: TextView
    private lateinit var btnInsertTimestamp: TextView

    // Shared Workspace, Fast-Scroll & Export views
    private lateinit var progressBusy: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var etTitle: EditText
    private lateinit var etContent: EditText
    private lateinit var fastScrollTrack: FrameLayout
    private lateinit var fastScrollThumb: TextView
    private lateinit var tvFastScrollBubble: TextView
    private lateinit var btnCopy: TextView
    private lateinit var btnExportTxt: TextView
    private lateinit var btnExportPdf: TextView

    // Built-in Microsoft Edge Online Cloud Neural TTS engine (Yunyi Multilingual #1)
    private lateinit var edgeOnlineEngine: EdgeOnlineTtsEngine
    private val edgeVoiceOptions = EdgeOnlineTtsEngine.buildVoiceOptions()
    private var usingEdgeOnline = true
    private var selectedEdgeVoice: EdgeVoiceOption = edgeVoiceOptions.first()

    // Built-in Sherpa-ONNX Neural TTS engine (100% offline)
    private lateinit var sherpaEngine: SherpaTtsEngine
    private var bundledModels: List<SherpaModelManifest> = emptyList()
    private var hasBundledSherpa = false
    private var usingSherpaBuiltin = false
    private var activeSherpaModelId: String? = null
    private var selectedSherpaSpeaker: SherpaSpeakerOption? = null
    private var sherpaPlayJob: Job? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    // Android System / MultiTTS engine
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeaking = false
    private var ttsPaused = false
    private var ttsCharOffset = 0
    private var ttsSourceTextHash = 0
    private var ttsSessionId = 0L
    private var ttsActiveChunkStartOffset = 0
    private var ttsActiveChunkLength = 0
    private var ttsActiveChunkStartTimeMs = 0L
    private var ttsRangeStartReceived = false
    private var ttsBaseCharsPerSec = 4.6f
    private var speechRate = 1.0f
    private var speechPitch = 1.0f
    private var emotionIntensity = 0.5f
    private var selectedEmotion: EmotionStyle = EmotionStyle.NEUTRAL

    // 3 段经典文言播音试听台词（支持随机切换试听）
    private val previewSamples = listOf(
        "云销雨霁，彩彻区明。落霞与孤鹜齐飞，秋水共长天一色。",
        "江天一色无纤尘，皎皎空中孤月轮。",
        "念天地之悠悠，独怆然而涕下！"
    )
    private var lastSampleIndex = -1

    private var engineChoices = listOf<Pair<String, String?>>()
    private var selectedEnginePackage: String? = null
    private var suppressEngineSelect = false

    private var androidVoicePresets = listOf<VoicePreset>()
    private var selectedAndroidPreset: VoicePreset = VoicePreset(
        displayName = "引擎原声直通",
        locale = Locale.SIMPLIFIED_CHINESE,
        isPassthrough = true
    )

    // Export audio parameters (Sample rate: 44100 / 48000; Bitrate: 128 / 192 / 256 / 320 kbps)
    private val sampleRateOptions = listOf(44100, 48000)
    private val bitrateOptions = listOf(128, 192, 256, 320)
    private var selectedSampleRate = 44100
    private var selectedBitrateKbps = 192
    private var selectedWavSampleRate: Int? = 44100
    private var syncingSampleRate = false

    private var wavStartMs: Long = 0L
    private val wavTimerRunnable = object : Runnable {
        override fun run() {
            if (layoutWavProgress.visibility == View.VISIBLE) {
                val elapsed = (SystemClock.elapsedRealtime() - wavStartMs).toInt()
                tvWavTime.text = formatMs(elapsed)
                mainHandler.postDelayed(this, 250)
            }
        }
    }

    // Fast-scroll rectangular thumb state
    private var isDraggingFastScroll = false
    private val hideFastScrollRunnable = Runnable {
        if (!isDraggingFastScroll) {
            fastScrollTrack.animate().alpha(0f).setDuration(220).withEndAction {
                if (!isDraggingFastScroll) {
                    fastScrollTrack.visibility = View.GONE
                    fastScrollTrack.alpha = 1f
                }
            }.start()
        }
    }

    // STT state
    private var speechRecognizer: SpeechRecognizer? = null
    private var isDictating = false
    private var isRecognizingFile = false
    private var audioDecodeThread: Thread? = null
    private var livePartialStart = -1
    private var livePartialLength = 0

    // Audio Player state
    private var mediaPlayer: MediaPlayer? = null
    private var selectedAudioUri: Uri? = null
    private val speedSteps = floatArrayOf(1.0f, 1.25f, 1.5f, 0.75f)
    private var speedIndex = 0
    private var isUserSeekingAudio = false

    private val audioTickRunnable = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying && !isUserSeekingAudio) {
                val pos = mp.currentPosition
                val dur = mp.duration.coerceAtLeast(1)
                seekAudio.max = dur
                seekAudio.progress = pos
                tvAudioTime.text = "${formatMs(pos)} / ${formatMs(dur)}"
                mainHandler.postDelayed(this, 300)
            }
        }
    }

    // Activity Result Launchers
    private val openTxtLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importTxtFile(uri)
    }

    private val openPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importPdfFile(uri)
    }

    private val openAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadAudioFile(uri)
    }

    private val createTxtLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) saveTxtFile(uri)
    }

    private val createPdfLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) savePdfFile(uri)
    }

    private val createWavLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri != null) saveWavFile(uri)
    }

    private val createM4aLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/mp4")) { uri ->
        if (uri != null) saveM4aFile(uri)
    }

    private val requestMicLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startVoiceDictation()
        } else {
            toast("需要麦克风权限才能使用实时语音转文字")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        PdfHelper.init(this)
        edgeOnlineEngine = EdgeOnlineTtsEngine(cacheDir)
        sherpaEngine = SherpaTtsEngine(this)
        bundledModels = sherpaEngine.discoverBundledModels()
        hasBundledSherpa = bundledModels.isNotEmpty()
        activeSherpaModelId = bundledModels.firstOrNull()?.modelId

        // Default to Microsoft Cloud Online Engine (Yunyi Multilingual #1); offline engines 1-tap switchable anytime
        usingEdgeOnline = true
        usingSherpaBuiltin = false
        selectedEnginePackage = VoiceProfileManager.ENGINE_EDGE_ONLINE

        bindViews()
        setupVersionBadge()
        setupTabs()
        setupDocToAudioControls()
        setupAudioToDocControls()
        setupEditorAndExports()
        setupTapToPlayAndFastScroll()

        refreshEngineSpinner()
        populateEdgeVoiceSpinner()
        setStatus("就绪 · 微软云端 Yunyi Multilingual (联网原声，顶部引擎可切纯离线)")

        // Initialize Android TTS in background to discover installed MultiTTS/system engines
        initAndroidTts(null)
    }

    private fun initAndroidTts(enginePackage: String?) {
        ttsReady = false
        tts?.stop()
        tts?.shutdown()
        tts = if (enginePackage.isNullOrBlank()) {
            TextToSpeech(this, this)
        } else {
            TextToSpeech(this, this, enginePackage)
        }
    }

    private fun bindViews() {
        tvVersion = findViewById(R.id.tvVersion)
        btnTogglePanel = findViewById(R.id.btnTogglePanel)
        tvCharCount = findViewById(R.id.tvCharCount)
        tabDocToAudio = findViewById(R.id.tabDocToAudio)
        tabAudioToDoc = findViewById(R.id.tabAudioToDoc)
        panelDocToAudio = findViewById(R.id.panelDocToAudio)
        panelAudioToDoc = findViewById(R.id.panelAudioToDoc)

        btnImportTxt = findViewById(R.id.btnImportTxt)
        btnImportPdf = findViewById(R.id.btnImportPdf)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        spinnerEngine = findViewById(R.id.spinnerEngine)
        spinnerEmotion = findViewById(R.id.spinnerEmotion)
        spinnerVoice = findViewById(R.id.spinnerVoice)
        btnPreviewVoice = findViewById(R.id.btnPreviewVoice)
        btnRandomSample = findViewById(R.id.btnRandomSample)
        tvRate = findViewById(R.id.tvRate)
        seekRate = findViewById(R.id.seekRate)
        tvPitch = findViewById(R.id.tvPitch)
        seekPitch = findViewById(R.id.seekPitch)
        tvEmotionIntensity = findViewById(R.id.tvEmotionIntensity)
        seekEmotionIntensity = findViewById(R.id.seekEmotionIntensity)
        cbTapToPlay = findViewById(R.id.cbTapToPlay)
        btnSpeak = findViewById(R.id.btnSpeak)
        btnExportWav = findViewById(R.id.btnExportWav)
        btnExportM4a = findViewById(R.id.btnExportM4a)
        btnTtsBack15 = findViewById(R.id.btnTtsBack15)
        btnTtsBack5 = findViewById(R.id.btnTtsBack5)
        btnTtsForward5 = findViewById(R.id.btnTtsForward5)
        btnTtsForward15 = findViewById(R.id.btnTtsForward15)
        spinnerWavQuality = findViewById(R.id.spinnerWavQuality)
        spinnerSampleRate = findViewById(R.id.spinnerSampleRate)
        spinnerBitrate = findViewById(R.id.spinnerBitrate)
        layoutWavProgress = findViewById(R.id.layoutWavProgress)
        tvWavPercent = findViewById(R.id.tvWavPercent)
        tvWavTime = findViewById(R.id.tvWavTime)
        progressWavExport = findViewById(R.id.progressWavExport)

        btnDictate = findViewById(R.id.btnDictate)
        btnImportAudio = findViewById(R.id.btnImportAudio)
        cbContinuous = findViewById(R.id.cbContinuous)
        cbTimestamp = findViewById(R.id.cbTimestamp)
        btnRecognizeFile = findViewById(R.id.btnRecognizeFile)
        layoutAudioPlayer = findViewById(R.id.layoutAudioPlayer)
        tvAudioName = findViewById(R.id.tvAudioName)
        tvAudioTime = findViewById(R.id.tvAudioTime)
        seekAudio = findViewById(R.id.seekAudio)
        btnAudioPlay = findViewById(R.id.btnAudioPlay)
        btnAudioBack15 = findViewById(R.id.btnAudioBack15)
        btnAudioBack = findViewById(R.id.btnAudioBack)
        btnAudioForward = findViewById(R.id.btnAudioForward)
        btnAudioForward15 = findViewById(R.id.btnAudioForward15)
        btnAudioSpeed = findViewById(R.id.btnAudioSpeed)
        btnInsertTimestamp = findViewById(R.id.btnInsertTimestamp)

        progressBusy = findViewById(R.id.progressBusy)
        tvStatus = findViewById(R.id.tvStatus)
        etTitle = findViewById(R.id.etTitle)
        etContent = findViewById(R.id.etContent)
        fastScrollTrack = findViewById(R.id.fastScrollTrack)
        fastScrollThumb = findViewById(R.id.fastScrollThumb)
        tvFastScrollBubble = findViewById(R.id.tvFastScrollBubble)
        btnCopy = findViewById(R.id.btnCopy)
        btnExportTxt = findViewById(R.id.btnExportTxt)
        btnExportPdf = findViewById(R.id.btnExportPdf)

        // Setup Emotion Spinner
        val emotionLabels = EmotionStyle.values().map { it.displayName }
        val eAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, emotionLabels)
        eAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerEmotion.adapter = eAdapter
        spinnerEmotion.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedEmotion = EmotionStyle.values()[pos]
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Setup WAV Quality Spinner
        val qualityLabels = listOf(
            "按下方采样率无损输出 (默认)",
            "无损高音质 · 48kHz 16-bit",
            "无损标准 · 44.1kHz 16-bit",
            "原始引擎 PCM"
        )
        val qAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, qualityLabels)
        qAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerWavQuality.adapter = qAdapter
        spinnerWavQuality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (syncingSampleRate) return
                syncingSampleRate = true
                when (pos) {
                    1 -> {
                        selectedSampleRate = 48000
                        selectedWavSampleRate = 48000
                        spinnerSampleRate.setSelection(1)
                    }
                    2 -> {
                        selectedSampleRate = 44100
                        selectedWavSampleRate = 44100
                        spinnerSampleRate.setSelection(0)
                    }
                    3 -> {
                        selectedWavSampleRate = null
                    }
                    else -> {
                        selectedWavSampleRate = selectedSampleRate
                    }
                }
                syncingSampleRate = false
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Setup Sample Rate Spinner (44100 / 48000 Hz)
        val srLabels = sampleRateOptions.map { "$it Hz" }
        val srAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, srLabels)
        srAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerSampleRate.adapter = srAdapter
        spinnerSampleRate.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedSampleRate = sampleRateOptions[pos]
                if (!syncingSampleRate) {
                    syncingSampleRate = true
                    selectedWavSampleRate = selectedSampleRate
                    spinnerWavQuality.setSelection(if (selectedSampleRate == 48000) 1 else 2)
                    syncingSampleRate = false
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Setup Bitrate Spinner (128 / 192 / 256 / 320 kbps)
        val brLabels = bitrateOptions.map { "$it kbps" }
        val brAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, brLabels)
        brAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerBitrate.adapter = brAdapter
        spinnerBitrate.setSelection(1) // Default 192 kbps
        spinnerBitrate.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedBitrateKbps = bitrateOptions[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupVersionBadge() {
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.19"
        } catch (_: Exception) {
            "1.0.19"
        }
        tvVersion.text = "v$ver"
    }

    private fun applyPanelVisibility() {
        if (isPanelCollapsed) {
            panelDocToAudio.visibility = View.GONE
            panelAudioToDoc.visibility = View.GONE
            btnTogglePanel.text = "展开面板"
        } else {
            panelDocToAudio.visibility = if (isDocToAudioTab) View.VISIBLE else View.GONE
            panelAudioToDoc.visibility = if (isDocToAudioTab) View.GONE else View.VISIBLE
            btnTogglePanel.text = "收起面板"
        }
    }

    private fun setupTabs() {
        fun selectTab(docToAudio: Boolean) {
            isDocToAudioTab = docToAudio
            isPanelCollapsed = false
            applyPanelVisibility()

            tabDocToAudio.setBackgroundResource(
                if (docToAudio) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected
            )
            tabDocToAudio.setTextColor(
                ContextCompat.getColor(this, if (docToAudio) R.color.white else R.color.ink_secondary)
            )
            tabAudioToDoc.setBackgroundResource(
                if (!docToAudio) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected
            )
            tabAudioToDoc.setTextColor(
                ContextCompat.getColor(this, if (!docToAudio) R.color.white else R.color.ink_secondary)
            )
        }

        tabDocToAudio.setOnClickListener { selectTab(true) }
        tabAudioToDoc.setOnClickListener {
            selectTab(false)
            prewarmSpeechRecognizer()
        }
        btnTogglePanel.setOnClickListener {
            isPanelCollapsed = !isPanelCollapsed
            applyPanelVisibility()
        }
        selectTab(true)
    }

    private fun setupDocToAudioControls() {
        btnImportTxt.setOnClickListener {
            openTxtLauncher.launch(arrayOf("text/plain", "text/*"))
        }

        btnImportPdf.setOnClickListener {
            openPdfLauncher.launch(arrayOf("application/pdf"))
        }

        btnPaste.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (clipText.isNullOrEmpty()) {
                toast("剪贴板为空")
            } else {
                resetSpeakingPosition()
                etContent.setText(clipText)
                etContent.setSelection(0)
                setStatus("已粘贴 ${clipText.length} 字，点击任意文字即可从此播放")
            }
        }

        btnClear.setOnClickListener {
            resetSpeakingPosition()
            livePartialStart = -1
            livePartialLength = 0
            etTitle.setText("")
            etContent.setText("")
            setStatus("已清空文本")
        }

        seekRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                speechRate = 0.5f + progress * 0.1f
                tvRate.text = String.format(Locale.US, "语速 %.1fx", speechRate)
                tts?.setSpeechRate(speechRate)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
        })

        seekPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                speechPitch = 0.5f + progress * 0.1f
                tvPitch.text = String.format(Locale.US, "音调 %.1fx", speechPitch)
                tts?.setPitch(speechPitch)
                if (usingSherpaBuiltin) {
                    try {
                        activeAudioTrack?.let { tr ->
                            if (tr.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                tr.playbackParams = tr.playbackParams.setPitch(speechPitch.coerceIn(0.5f, 1.8f))
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                if (isSpeaking && (usingEdgeOnline || !usingSherpaBuiltin)) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
        })

        seekEmotionIntensity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                emotionIntensity = progress / 100f
                tvEmotionIntensity.text = "情感 ${progress}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
        })

        btnPreviewVoice.setOnClickListener {
            playRandomPreview(forceNewSentence = false)
        }

        btnRandomSample.setOnClickListener {
            playRandomPreview(forceNewSentence = true)
        }

        btnSpeak.setOnClickListener {
            if (isSpeaking) {
                pauseSpeaking()
            } else {
                startSpeaking()
            }
        }

        btnTtsBack15.setOnClickListener { seekSpeakingBySeconds(-15) }
        btnTtsBack5.setOnClickListener { seekSpeakingBySeconds(-5) }
        btnTtsForward5.setOnClickListener { seekSpeakingBySeconds(5) }
        btnTtsForward15.setOnClickListener { seekSpeakingBySeconds(15) }

        btnExportWav.setOnClickListener {
            if (!isActiveVoiceEngineReady()) {
                toast("语音引擎正在加载中，请稍候")
                return@setOnClickListener
            }
            if (etContent.text.toString().trim().isEmpty()) {
                toast("请先输入或导入要转成音频的文字")
                return@setOnClickListener
            }
            if (isSpeaking) pauseSpeaking()
            val fileName = "${buildBaseFileName()}_${selectedSampleRate}Hz.wav"
            createWavLauncher.launch(fileName)
        }

        btnExportM4a.setOnClickListener {
            if (!isActiveVoiceEngineReady()) {
                toast("语音引擎正在加载中，请稍候")
                return@setOnClickListener
            }
            if (etContent.text.toString().trim().isEmpty()) {
                toast("请先输入或导入要转成音频的文字")
                return@setOnClickListener
            }
            if (isSpeaking) pauseSpeaking()
            val fileName = "${buildBaseFileName()}_${selectedSampleRate}Hz_${selectedBitrateKbps}kbps.m4a"
            createM4aLauncher.launch(fileName)
        }
    }

    private fun isActiveVoiceEngineReady(): Boolean {
        return when {
            usingEdgeOnline -> true
            usingSherpaBuiltin -> sherpaEngine.isReady
            else -> ttsReady && tts != null
        }
    }

    private fun setupAudioToDocControls() {
        btnDictate.setOnClickListener {
            if (isDictating) {
                stopVoiceDictation()
            } else {
                checkMicAndDictate()
            }
        }

        btnImportAudio.setOnClickListener {
            openAudioLauncher.launch(arrayOf("audio/*"))
        }

        btnRecognizeFile.setOnClickListener {
            val uri = selectedAudioUri
            if (uri == null) {
                toast("请先点击「导入音频文件」选择音频")
                return@setOnClickListener
            }
            if (isRecognizingFile) {
                stopFileRecognition()
            } else {
                startFileRecognition(uri)
            }
        }

        btnAudioPlay.setOnClickListener { toggleAudioPlay() }

        btnAudioBack15.setOnClickListener {
            mediaPlayer?.let { mp ->
                val target = (mp.currentPosition - 15000).coerceAtLeast(0)
                mp.seekTo(target)
                updateAudioProgressUi(mp)
            }
        }

        btnAudioBack.setOnClickListener {
            mediaPlayer?.let { mp ->
                val target = (mp.currentPosition - 5000).coerceAtLeast(0)
                mp.seekTo(target)
                updateAudioProgressUi(mp)
            }
        }

        btnAudioForward.setOnClickListener {
            mediaPlayer?.let { mp ->
                val target = (mp.currentPosition + 5000).coerceAtMost(mp.duration)
                mp.seekTo(target)
                updateAudioProgressUi(mp)
            }
        }

        btnAudioForward15.setOnClickListener {
            mediaPlayer?.let { mp ->
                val target = (mp.currentPosition + 15000).coerceAtMost(mp.duration)
                mp.seekTo(target)
                updateAudioProgressUi(mp)
            }
        }

        btnAudioSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speedSteps.size
            val spd = speedSteps[speedIndex]
            btnAudioSpeed.text = "${spd}x"
            mediaPlayer?.let { mp ->
                try {
                    val wasPlaying = mp.isPlaying
                    mp.playbackParams = PlaybackParams().setSpeed(spd)
                    if (!wasPlaying && mp.isPlaying) {
                        mp.pause()
                    }
                } catch (_: Exception) {}
            }
        }

        btnInsertTimestamp.setOnClickListener {
            val pos = mediaPlayer?.currentPosition ?: 0
            val stamp = "[${formatMs(pos)}] "
            val cursor = etContent.selectionStart.coerceAtLeast(0)
            etContent.text.insert(cursor, stamp)
        }

        seekAudio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = mediaPlayer?.duration ?: 0
                    tvAudioTime.text = "${formatMs(progress)} / ${formatMs(dur)}"
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {
                isUserSeekingAudio = true
            }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                isUserSeekingAudio = false
                mediaPlayer?.seekTo(sb?.progress ?: 0)
            }
        })
    }

    private fun setupEditorAndExports() {
        etContent.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val len = s?.length ?: 0
                tvCharCount.text = "$len 字"
            }
        })

        btnCopy.setOnClickListener {
            val text = etContent.text.toString()
            if (text.isEmpty()) {
                toast("没有可复制的内容")
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("VoxPage", text))
            toast("已复制全部文字")
        }

        btnExportTxt.setOnClickListener {
            if (etContent.text.toString().isEmpty()) {
                toast("请先输入或转换文字后再导出")
                return@setOnClickListener
            }
            createTxtLauncher.launch("${buildBaseFileName()}.txt")
        }

        btnExportPdf.setOnClickListener {
            if (etContent.text.toString().isEmpty()) {
                toast("请先输入或转换文字后再导出")
                return@setOnClickListener
            }
            createPdfLauncher.launch("${buildBaseFileName()}.pdf")
        }
    }

    // ==================== Tap-Anywhere-to-Play & Rectangular Fast-Scroll ====================

    private fun computeEditorMaxScroll(): Int {
        val layout = etContent.layout ?: return 0
        val contentHeight = layout.height + etContent.totalPaddingTop + etContent.totalPaddingBottom
        return (contentHeight - etContent.height).coerceAtLeast(0)
    }

    private fun updateFastScrollThumbFromScroll(scrollY: Int) {
        val maxScroll = computeEditorMaxScroll()
        if (maxScroll <= 0) {
            fastScrollTrack.visibility = View.GONE
            return
        }
        val trackHeight = fastScrollTrack.height
        val thumbHeight = fastScrollThumb.height
        if (trackHeight <= thumbHeight) return
        val ratio = (scrollY.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        fastScrollThumb.translationY = ratio * (trackHeight - thumbHeight)
    }

    private fun showFastScrollTemporarily() {
        if (computeEditorMaxScroll() <= 0) return
        mainHandler.removeCallbacks(hideFastScrollRunnable)
        fastScrollTrack.animate().cancel()
        fastScrollTrack.alpha = 1f
        fastScrollTrack.visibility = View.VISIBLE
        if (!isDraggingFastScroll) {
            mainHandler.postDelayed(hideFastScrollRunnable, 2600)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTapToPlayAndFastScroll() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        var moved = false

        etContent.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = SystemClock.elapsedRealtime()
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop) {
                        moved = true
                        showFastScrollTemporarily()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val duration = SystemClock.elapsedRealtime() - downTime
                    val fullText = etContent.text.toString()
                    if (!moved && duration < 420L && fullText.trim().isNotEmpty() && !etContent.hasSelection()) {
                        val rawOffset = try {
                            etContent.getOffsetForPosition(event.x, event.y)
                        } catch (_: Exception) {
                            etContent.selectionStart
                        }
                        val tappedOffset = rawOffset.coerceIn(0, (fullText.length - 1).coerceAtLeast(0))
                        ttsSourceTextHash = fullText.hashCode()
                        ttsCharOffset = tappedOffset

                        if (isDocToAudioTab && (cbTapToPlay.isChecked || isSpeaking)) {
                            etContent.post {
                                etContent.setSelection(tappedOffset)
                                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                                imm.hideSoftInputFromWindow(etContent.windowToken, 0)
                                startSpeaking(tappedOffset)
                            }
                        } else {
                            ttsPaused = tappedOffset > 0
                            updateSpeakButton()
                            val pct = ((tappedOffset * 100f) / fullText.length.coerceAtLeast(1)).toInt()
                            setStatus("已定位至第 $tappedOffset/${fullText.length} 字（$pct%），点击朗读可从此开始")
                        }
                    }
                }
            }
            false
        }

        etContent.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (scrollY != oldScrollY && !isDraggingFastScroll) {
                showFastScrollTemporarily()
                fastScrollTrack.post { updateFastScrollThumbFromScroll(scrollY) }
            }
        }

        fastScrollTrack.setOnTouchListener { _, event ->
            val maxScroll = computeEditorMaxScroll()
            if (maxScroll <= 0) return@setOnTouchListener false

            val trackHeight = fastScrollTrack.height.coerceAtLeast(1)
            val thumbHeight = fastScrollThumb.height.coerceAtLeast(1)
            val usableRange = (trackHeight - thumbHeight).coerceAtLeast(1)

            fun applyTouchY(touchY: Float): Pair<Int, Int> {
                val clampedThumbY = (touchY - thumbHeight / 2f).coerceIn(0f, usableRange.toFloat())
                val ratio = (clampedThumbY / usableRange.toFloat()).coerceIn(0f, 1f)
                fastScrollThumb.translationY = clampedThumbY
                tvFastScrollBubble.translationY = clampedThumbY

                val targetScrollY = (ratio * maxScroll).toInt()
                etContent.scrollTo(0, targetScrollY)

                val layout = etContent.layout
                val fullLen = etContent.text.length
                val charOffset = if (layout != null && fullLen > 0) {
                    val line = layout.getLineForVertical(targetScrollY.coerceAtLeast(0))
                    layout.getLineStart(line).coerceIn(0, (fullLen - 1).coerceAtLeast(0))
                } else {
                    0
                }
                val pct = (ratio * 100f).toInt().coerceIn(0, 100)
                tvFastScrollBubble.text = "$pct% · 第 $charOffset 字"
                return Pair(pct, charOffset)
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isDraggingFastScroll = true
                    mainHandler.removeCallbacks(hideFastScrollRunnable)
                    fastScrollTrack.animate().cancel()
                    fastScrollTrack.alpha = 1f
                    fastScrollTrack.visibility = View.VISIBLE
                    tvFastScrollBubble.visibility = View.VISIBLE
                    applyTouchY(event.y)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    applyTouchY(event.y)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val (pct, charOffset) = applyTouchY(event.y)
                    isDraggingFastScroll = false
                    tvFastScrollBubble.visibility = View.GONE
                    mainHandler.postDelayed(hideFastScrollRunnable, 2600)
                    if (etContent.text.isNotEmpty()) {
                        etContent.setSelection(charOffset)
                        ttsSourceTextHash = etContent.text.toString().hashCode()
                        ttsCharOffset = charOffset
                        if (!isSpeaking) {
                            ttsPaused = charOffset > 0
                            updateSpeakButton()
                        }
                        setStatus("已滑至 $pct%（第 $charOffset 字），点击正文任意位置即可播放")
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ==================== Engine & Voice Spinners ====================

    private fun loadBundledSherpaModel(modelId: String) {
        setBusy(true, "正在加载顶级离线神经网络语音模型…")
        uiScope.launch {
            val res = withContext(Dispatchers.IO) {
                sherpaEngine.loadModel(modelId) { progressMsg ->
                    runOnUiThread { setStatus(progressMsg) }
                }
            }
            res.onSuccess { manifest ->
                activeSherpaModelId = manifest.modelId
                usingEdgeOnline = false
                usingSherpaBuiltin = true
                selectedEnginePackage = "${VoiceProfileManager.ENGINE_SHERPA_PREFIX}${manifest.modelId}"
                refreshEngineSpinner()
                populateSherpaVoiceSpinner()
                setBusy(false, "就绪 · ${manifest.displayName}（${sherpaEngine.numSpeakers} 音色 · ${sherpaEngine.sampleRate}Hz）")
            }.onFailure { err ->
                usingEdgeOnline = false
                usingSherpaBuiltin = false
                selectedEnginePackage = null
                refreshEngineSpinner()
                populateAndroidVoiceSpinner()
                setBusy(false, "内置离线神经网络加载失败（${err.message}），已切回本机 TTS 引擎")
            }
        }
    }

    private fun refreshEngineSpinner() {
        engineChoices = VoiceProfileManager.discoverEngineChoices(
            tts = tts,
            bundledModels = bundledModels
        )
        suppressEngineSelect = true
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            engineChoices.map { it.first }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerEngine.adapter = adapter

        val targetPkg = when {
            usingEdgeOnline -> VoiceProfileManager.ENGINE_EDGE_ONLINE
            usingSherpaBuiltin && activeSherpaModelId != null ->
                "${VoiceProfileManager.ENGINE_SHERPA_PREFIX}$activeSherpaModelId"
            else -> selectedEnginePackage
        }
        val idx = engineChoices.indexOfFirst { it.second == targetPkg }.coerceAtLeast(0)
        spinnerEngine.setSelection(idx)
        spinnerEngine.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (suppressEngineSelect) {
                    suppressEngineSelect = false
                    return
                }
                val chosenPkg = engineChoices[pos].second
                val chosenLabel = engineChoices[pos].first
                when {
                    chosenPkg == VoiceProfileManager.ENGINE_EDGE_ONLINE -> {
                        if (!usingEdgeOnline) {
                            if (isSpeaking) pauseSpeaking()
                            usingEdgeOnline = true
                            usingSherpaBuiltin = false
                            selectedEnginePackage = VoiceProfileManager.ENGINE_EDGE_ONLINE
                            populateEdgeVoiceSpinner()
                            setStatus("已切换到 $chosenLabel（共 ${edgeVoiceOptions.size} 个微软神经音色）")
                        }
                    }
                    chosenPkg != null && chosenPkg.startsWith(VoiceProfileManager.ENGINE_SHERPA_PREFIX) -> {
                        val targetModelId = chosenPkg.removePrefix(VoiceProfileManager.ENGINE_SHERPA_PREFIX)
                        if (usingEdgeOnline || !usingSherpaBuiltin || activeSherpaModelId != targetModelId || !sherpaEngine.isReady) {
                            if (isSpeaking) pauseSpeaking()
                            usingEdgeOnline = false
                            usingSherpaBuiltin = true
                            activeSherpaModelId = targetModelId
                            selectedEnginePackage = chosenPkg
                            loadBundledSherpaModel(targetModelId)
                        }
                    }
                    else -> {
                        val wasCustom = usingEdgeOnline || usingSherpaBuiltin
                        if (wasCustom || chosenPkg != selectedEnginePackage) {
                            if (isSpeaking) pauseSpeaking()
                            usingEdgeOnline = false
                            usingSherpaBuiltin = false
                            selectedEnginePackage = chosenPkg
                            setStatus("正在连接本地引擎：$chosenLabel…")
                            initAndroidTts(chosenPkg)
                        }
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        suppressEngineSelect = false
    }

    private fun populateEdgeVoiceSpinner() {
        val adapter = ArrayAdapter(
            this,
            R.layout.item_spinner_selected,
            edgeVoiceOptions.map { it.displayName }
        )
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        spinnerVoice.adapter = adapter
        val curIdx = edgeVoiceOptions.indexOfFirst { it.displayName == selectedEdgeVoice.displayName }.coerceAtLeast(0)
        spinnerVoice.setSelection(curIdx)
        selectedEdgeVoice = edgeVoiceOptions[curIdx]
        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!usingEdgeOnline) return
                selectedEdgeVoice = edgeVoiceOptions[pos]
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun populateSherpaVoiceSpinner() {
        val options = sherpaEngine.speakerOptions
        if (options.isEmpty()) return
        val adapter = ArrayAdapter(
            this,
            R.layout.item_spinner_selected,
            options.map { it.displayName }
        )
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        spinnerVoice.adapter = adapter
        // Default to first single natural Chinese voice (index 1 if index 0 is multi-role)
        val defaultIdx = if (options.size > 1 && options[0].isMultiRole) 1 else 0
        spinnerVoice.setSelection(defaultIdx)
        selectedSherpaSpeaker = options[defaultIdx]
        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (usingEdgeOnline || !usingSherpaBuiltin) return
                selectedSherpaSpeaker = options[pos]
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun populateAndroidVoiceSpinner() {
        val engine = tts ?: return
        androidVoicePresets = VoiceProfileManager.buildRealAndroidTtsPresets(engine)
        val adapter = ArrayAdapter(
            this,
            R.layout.item_spinner_selected,
            androidVoicePresets.map { it.displayName }
        )
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        spinnerVoice.adapter = adapter
        selectedAndroidPreset = androidVoicePresets.first()
        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (usingEdgeOnline || usingSherpaBuiltin) return
                selectedAndroidPreset = androidVoicePresets[pos]
                if (isSpeaking) {
                    startSpeaking(getCurrentTtsOffset(etContent.text.length))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    // ==================== Android TTS Callback ====================

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ttsReady = false
            if (!usingEdgeOnline && !usingSherpaBuiltin) {
                setStatus("所选系统 TTS 引擎不可用，请切换回微软云端或内置离线引擎")
            }
            return
        }
        ttsReady = true
        refreshEngineSpinner()
        if (!usingEdgeOnline && !usingSherpaBuiltin) {
            populateAndroidVoiceSpinner()
            val curLabel = engineChoices.firstOrNull { it.second == selectedEnginePackage }?.first ?: "系统引擎"
            val localCount = tts?.let { VoiceProfileManager.getOfflineVoices(it).size } ?: 0
            setStatus("就绪 · $curLabel（原声直通，检测到 $localCount 个本机离线音色）")
        }
    }

    // ==================== Unified Playback (Sherpa-ONNX Neural + Android TTS) ====================

    private data class IndexedSpeakChunk(
        val startOffset: Int,
        val endOffset: Int,
        val text: String
    )

    private fun isMultiRoleActive(): Boolean {
        return when {
            usingEdgeOnline -> selectedEdgeVoice.isMultiRole
            usingSherpaBuiltin -> selectedSherpaSpeaker?.isMultiRole == true
            else -> selectedAndroidPreset.isMultiRole
        }
    }

    private fun buildIndexedSpeakChunks(
        fullText: String,
        fromOffset: Int,
        maxChunkLen: Int = 52,
        firstChunkMaxLen: Int = 14
    ): List<IndexedSpeakChunk> {
        val len = fullText.length
        val chunks = mutableListOf<IndexedSpeakChunk>()
        var cursor = fromOffset.coerceIn(0, len)
        val multiRole = isMultiRoleActive()

        while (cursor < len) {
            while (cursor < len && fullText[cursor].isWhitespace()) {
                cursor++
            }
            if (cursor >= len) break

            if (multiRole) {
                val chStart = fullText[cursor]
                if (chStart == '“' || chStart == '「' || chStart == '"') {
                    val closeChar = when (chStart) {
                        '“' -> '”'
                        '「' -> '」'
                        else -> '"'
                    }
                    val closeIdx = fullText.indexOf(closeChar, cursor + 1)
                    if (closeIdx in (cursor + 1) until minOf(len, cursor + 130)) {
                        val endPos = closeIdx + 1
                        chunks.add(IndexedSpeakChunk(cursor, endPos, fullText.substring(cursor, endPos)))
                        cursor = endPos
                        continue
                    }
                } else {
                    val nextQuote = listOf(
                        fullText.indexOf('“', cursor + 1),
                        fullText.indexOf('「', cursor + 1)
                    ).filter { it in (cursor + 1) until minOf(len, cursor + maxChunkLen) }.minOrNull()
                    if (nextQuote != null) {
                        val slice = fullText.substring(cursor, nextQuote)
                        if (slice.trim().isNotEmpty()) {
                            chunks.add(IndexedSpeakChunk(cursor, nextQuote, slice))
                        }
                        cursor = nextQuote
                        continue
                    }
                }
            }

            val capLen = if (chunks.isEmpty()) firstChunkMaxLen else maxChunkLen
            val hardEnd = minOf(cursor + capLen, len)
            var splitEnd = hardEnd

            if (hardEnd < len) {
                val minSentenceBreak = if (chunks.isEmpty()) 6 else 12
                val minCommaBreak = if (chunks.isEmpty()) 6 else 16
                var bestBreak = -1
                for (i in hardEnd - 1 downTo cursor + minSentenceBreak) {
                    val ch = fullText[i]
                    if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '\n' ||
                        ch == '.' || ch == '!' || ch == '?' || ch == ';'
                    ) {
                        bestBreak = i + 1
                        break
                    }
                }
                if (bestBreak == -1) {
                    for (i in hardEnd - 1 downTo cursor + minCommaBreak) {
                        val ch = fullText[i]
                        if (ch == '，' || ch == ',' || ch == '、' || ch == ' ') {
                            bestBreak = i + 1
                            break
                        }
                    }
                }
                // Avoid chopping right before a sentence end (leaving a 1-4 char orphan fragment)
                if (bestBreak == -1) {
                    val lookAheadEnd = minOf(hardEnd + 16, len)
                    for (i in hardEnd until lookAheadEnd) {
                        val ch = fullText[i]
                        if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '，' || ch == '\n') {
                            bestBreak = i + 1
                            break
                        }
                    }
                }
                if (bestBreak > cursor) {
                    splitEnd = bestBreak
                }
            }

            val slice = fullText.substring(cursor, splitEnd)
            if (slice.trim().isNotEmpty()) {
                chunks.add(IndexedSpeakChunk(cursor, splitEnd, slice))
            }
            cursor = splitEnd
        }
        return chunks
    }

    private fun getEffectiveCharsPerSec(): Float {
        return (ttsBaseCharsPerSec * speechRate).coerceIn(1.5f, 18.0f)
    }

    private fun getCurrentTtsOffset(fullLen: Int): Int {
        if (fullLen <= 0) return 0
        if (!isSpeaking) return ttsCharOffset.coerceIn(0, fullLen)
        if (usingEdgeOnline || usingSherpaBuiltin || ttsRangeStartReceived) return ttsCharOffset.coerceIn(0, fullLen)
        val elapsedSec = ((SystemClock.elapsedRealtime() - ttsActiveChunkStartTimeMs)
            .coerceAtLeast(0L)) / 1000f
        val estInChunk = (elapsedSec * getEffectiveCharsPerSec()).toInt()
            .coerceIn(0, ttsActiveChunkLength)
        return (ttsActiveChunkStartOffset + estInChunk).coerceIn(0, fullLen)
    }

    private fun pickRandomPreviewSample(): String {
        val candidates = previewSamples.indices.filter { it != lastSampleIndex }
        val idx = if (candidates.isNotEmpty()) candidates.random() else 0
        lastSampleIndex = idx
        return previewSamples[idx]
    }

    private fun playRandomPreview(forceNewSentence: Boolean) {
        if (!isActiveVoiceEngineReady()) {
            toast("语音引擎正在加载，请稍候")
            return
        }
        val sample = if (!forceNewSentence && lastSampleIndex in previewSamples.indices) {
            previewSamples[lastSampleIndex]
        } else {
            pickRandomPreviewSample()
        }
        // Populate sample text into editor when empty or user explicitly clicks 换句
        if (forceNewSentence || etContent.text.toString().trim().isEmpty()) {
            resetSpeakingPosition()
            etContent.setText(sample)
            etContent.setSelection(0)
        }
        val voiceName = when {
            usingEdgeOnline -> selectedEdgeVoice.displayName
            usingSherpaBuiltin -> selectedSherpaSpeaker?.displayName ?: "内置音色"
            else -> selectedAndroidPreset.displayName
        }
        setStatus("正在试听「$voiceName」· $selectedSampleRate Hz / $selectedBitrateKbps kbps")
        if (usingEdgeOnline) {
            val chunks = buildIndexedSpeakChunks(sample, 0, maxChunkLen = 80, firstChunkMaxLen = 32)
            startSpeakingEdgeOnline(sample, chunks)
        } else if (usingSherpaBuiltin) {
            val chunks = buildIndexedSpeakChunks(sample, 0, maxChunkLen = 36, firstChunkMaxLen = 14)
            startSpeakingSherpa(sample, chunks)
        } else {
            val chunks = buildIndexedSpeakChunks(sample, 0, maxChunkLen = 36, firstChunkMaxLen = 14)
            val engine = tts ?: return
            startSpeakingAndroidTts(engine, sample, chunks)
        }
    }

    private fun startSpeaking(fromOffset: Int? = null) {
        val fullText = etContent.text.toString()
        if (fullText.trim().isEmpty()) {
            toast("请先输入或导入要朗读的文字")
            return
        }

        val currentHash = fullText.hashCode()
        if (currentHash != ttsSourceTextHash) {
            ttsSourceTextHash = currentHash
            ttsCharOffset = 0
            ttsPaused = false
        }

        var startPos = (fromOffset ?: ttsCharOffset).coerceIn(0, fullText.length)
        if (startPos >= fullText.length || fullText.substring(startPos).trim().isEmpty()) {
            startPos = 0
        }

        val chunks = if (usingEdgeOnline) {
            buildIndexedSpeakChunks(fullText, startPos, maxChunkLen = 120, firstChunkMaxLen = 32)
        } else {
            buildIndexedSpeakChunks(fullText, startPos)
        }
        if (chunks.isEmpty()) return

        if (usingEdgeOnline) {
            startSpeakingEdgeOnline(fullText, chunks)
        } else if (usingSherpaBuiltin) {
            if (!sherpaEngine.isReady) {
                toast("内置神经网络模型正在加载，请稍等几秒")
                return
            }
            startSpeakingSherpa(fullText, chunks)
        } else {
            val engine = tts
            if (!ttsReady || engine == null) {
                toast("本地语音引擎尚未就绪")
                return
            }
            startSpeakingAndroidTts(engine, fullText, chunks)
        }
    }

    private fun resolveSherpaParams(chunkText: String, prevContext: String): Triple<Int, Float, Pair<Float, String>> {
        val speakerOpt = selectedSherpaSpeaker
        val (sid, roleLabel) = if (speakerOpt?.isMultiRole == true) {
            sherpaEngine.resolveMultiRoleSid(chunkText, prevContext)
        } else {
            Pair(speakerOpt?.sid ?: 0, speakerOpt?.displayName ?: "内置真人音色")
        }
        val (effRate, effPitch) = VoiceProfileManager.computeEmotionProsody(
            emotion = selectedEmotion,
            emotionIntensity = emotionIntensity,
            userRate = speechRate,
            userPitch = speechPitch,
            segmentText = chunkText,
            preserveNeuralTones = true
        )
        return Triple(sid, effRate, Pair(effPitch, roleLabel))
    }

    private fun stopSherpaPlayback() {
        sherpaPlayJob?.cancel()
        sherpaPlayJob = null
        val track = activeAudioTrack
        activeAudioTrack = null
        if (track != null) {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }
    }

    private fun resolveEdgeVoiceParams(
        chunkText: String,
        prevContext: String
    ): Pair<TtsAudioExporter.EdgeChunkVoiceParams, String> {
        val voiceOpt = selectedEdgeVoice
        val (shortName, locale, roleLabel) = if (voiceOpt.isMultiRole) {
            edgeOnlineEngine.resolveMultiRoleVoice(chunkText, prevContext)
        } else {
            Triple(voiceOpt.shortName, voiceOpt.locale, voiceOpt.displayName)
        }
        val (effRate, effPitch) = VoiceProfileManager.computeEmotionProsody(
            emotion = selectedEmotion,
            emotionIntensity = emotionIntensity,
            userRate = speechRate,
            userPitch = speechPitch,
            segmentText = chunkText,
            preserveNeuralTones = true
        )
        return Pair(
            TtsAudioExporter.EdgeChunkVoiceParams(
                voiceShortName = shortName,
                locale = locale,
                speed = effRate,
                pitch = effPitch
            ),
            roleLabel
        )
    }

    private fun startSpeakingEdgeOnline(fullText: String, chunks: List<IndexedSpeakChunk>) {
        stopSherpaPlayback()
        tts?.stop()

        val mySession = ++ttsSessionId
        ttsCharOffset = chunks.first().startOffset
        isSpeaking = true
        ttsPaused = false
        updateSpeakButton()

        sherpaPlayJob = uiScope.launch(Dispatchers.IO) {
            var track: AudioTrack? = null
            var currentOutRate = 0
            try {
                fun fetchChunkAsync(index: Int) = async(Dispatchers.IO) {
                    try {
                        val ch = chunks[index]
                        val prev = if (index > 0) chunks[index - 1].text else {
                            fullText.substring((ch.startOffset - 40).coerceAtLeast(0), ch.startOffset)
                        }
                        val (params, roleLabel) = resolveEdgeVoiceParams(ch.text, prev)
                        val audio = edgeOnlineEngine.synthesizeToPcm(
                            text = ch.text,
                            voiceShortName = params.voiceShortName,
                            locale = params.locale,
                            speed = params.speed,
                            pitch = params.pitch
                        )
                        Result.success(Pair(audio, roleLabel))
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        Result.failure(t)
                    }
                }

                var currentDeferred = fetchChunkAsync(0)
                var minBufBytes = 4096

                for (idx in chunks.indices) {
                    if (!isActive || mySession != ttsSessionId) break
                    val chunk = chunks[idx]

                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            val pct = ((chunk.startOffset * 100f) / fullText.length.coerceAtLeast(1))
                                .toInt().coerceIn(0, 100)
                            setStatus("正在请求微软云端合成（$pct%，第 ${chunk.startOffset}/${fullText.length} 字）…")
                        }
                    }

                    val (audio, roleLabel) = currentDeferred.await().getOrThrow()
                    if (!isActive || mySession != ttsSessionId) break

                    val nextDeferred = if (idx + 1 < chunks.size) fetchChunkAsync(idx + 1) else null

                    val outRate = audio.sampleRate.coerceAtLeast(16000)
                    if (track == null || currentOutRate != outRate) {
                        track?.let { old ->
                            try {
                                old.stop()
                                old.release()
                            } catch (_: Exception) {}
                        }
                        minBufBytes = AudioTrack.getMinBufferSize(
                            outRate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT
                        ).coerceAtLeast(4096)
                        val created = AudioTrack.Builder()
                            .setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            .setAudioFormat(
                                AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(outRate)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build()
                            )
                            .setBufferSizeInBytes(minBufBytes * 4)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build()
                        track = created
                        activeAudioTrack = created
                        currentOutRate = outRate
                        created.play()
                    }

                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            val pct = ((chunk.startOffset * 100f) / fullText.length.coerceAtLeast(1))
                                .toInt().coerceIn(0, 100)
                            val roleTag = if (isMultiRoleActive()) " · $roleLabel" else ""
                            setStatus("微软云端朗读（$pct%，第 ${chunk.startOffset}/${fullText.length} 字$roleTag）")
                        }
                    }

                    val trimmedChunk = chunk.text.trimEnd()
                    val endsWithParagraph = chunk.text.endsWith("\n")
                    val endsWithSentence = trimmedChunk.endsWith("。") || trimmedChunk.endsWith("！") ||
                        trimmedChunk.endsWith("？") || trimmedChunk.endsWith(".") ||
                        trimmedChunk.endsWith("!") || trimmedChunk.endsWith("?")
                    val pauseMs = when {
                        endsWithParagraph -> 360
                        endsWithSentence -> 220
                        else -> 40
                    }
                    val silenceSamples = (outRate * pauseMs) / 1000
                    val pcmIn = audio.pcm
                    val totalSamples = pcmIn.size + silenceSamples
                    val pcm = if (silenceSamples > 0) {
                        ShortArray(totalSamples).also { dst ->
                            System.arraycopy(pcmIn, 0, dst, 0, pcmIn.size)
                        }
                    } else {
                        pcmIn
                    }

                    val chunkDurSec = pcmIn.size.toFloat() / outRate.coerceAtLeast(8000)
                    val spokenChars = chunk.text.trim().length
                    if (spokenChars >= 10 && chunkDurSec >= 0.8f) {
                        val obsBase = (spokenChars / chunkDurSec) / speechRate.coerceAtLeast(0.5f)
                        if (obsBase in 2.0f..10.0f) {
                            ttsBaseCharsPerSec = ttsBaseCharsPerSec * 0.6f + obsBase * 0.4f
                        }
                    }

                    val activeTrack = track!!
                    val step = 2048
                    var offset = 0
                    while (offset < totalSamples && isActive && mySession == ttsSessionId) {
                        val count = minOf(step, totalSamples - offset)
                        activeTrack.write(pcm, offset, count)
                        offset += count
                        val frac = offset.toFloat() / totalSamples.coerceAtLeast(1)
                        ttsCharOffset = (chunk.startOffset + (chunk.text.length * frac).toInt())
                            .coerceIn(chunk.startOffset, chunk.endOffset)
                    }

                    if (isActive && mySession == ttsSessionId) {
                        ttsCharOffset = chunk.endOffset
                    }
                    if (nextDeferred != null) {
                        currentDeferred = nextDeferred
                    }
                }

                if (isActive && mySession == ttsSessionId) {
                    val estTailMs = ((minBufBytes / 2.0) / currentOutRate.coerceAtLeast(8000) * 1000.0)
                        .toLong().coerceIn(220L, 1200L)
                    kotlinx.coroutines.delay(estTailMs)
                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            isSpeaking = false
                            ttsPaused = false
                            ttsCharOffset = 0
                            updateSpeakButton()
                            setStatus("朗读完成（100%）")
                        }
                    }
                }
            } catch (e: Throwable) {
                if (mySession == ttsSessionId && e !is kotlinx.coroutines.CancellationException) {
                    withContext(Dispatchers.Main) {
                        isSpeaking = false
                        ttsPaused = ttsCharOffset in 1 until fullText.length
                        updateSpeakButton()
                        setStatus(e.message ?: "微软云端朗读中断，请检查网络或切换离线引擎")
                    }
                }
            } finally {
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
                if (track != null) {
                    try {
                        track.stop()
                        track.release()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun startSpeakingSherpa(fullText: String, chunks: List<IndexedSpeakChunk>) {
        stopSherpaPlayback()
        tts?.stop()

        val mySession = ++ttsSessionId
        ttsCharOffset = chunks.first().startOffset
        isSpeaking = true
        ttsPaused = false
        updateSpeakButton()

        sherpaPlayJob = uiScope.launch(Dispatchers.Default) {
            var track: AudioTrack? = null
            try {
                val outRate = sherpaEngine.sampleRate
                val minBuf = AudioTrack.getMinBufferSize(
                    outRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val createdTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(outRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 4)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track = createdTrack
                activeAudioTrack = createdTrack
                createdTrack.play()

                fun generateChunkWithRetry(index: Int): Triple<SherpaGeneratedAudio, Float, String> {
                    val ch = chunks[index]
                    val prev = if (index > 0) chunks[index - 1].text else {
                        fullText.substring((ch.startOffset - 40).coerceAtLeast(0), ch.startOffset)
                    }
                    val (sid, effRate, pitchAndRole) = resolveSherpaParams(ch.text, prev)
                    var lastErr: Throwable? = null
                    for (attempt in 0..2) {
                        try {
                            val audio = sherpaEngine.generate(ch.text, sid, effRate)
                            if (audio.samples.isNotEmpty()) {
                                return Triple(audio, pitchAndRole.first, pitchAndRole.second)
                            }
                        } catch (t: Throwable) {
                            lastErr = t
                        }
                        // Fallback split if a long chunk failed in native engine
                        if (ch.text.length > 24) {
                            val mid = ch.text.length / 2
                            val partA = sherpaEngine.generate(ch.text.substring(0, mid), sid, effRate)
                            val partB = sherpaEngine.generate(ch.text.substring(mid), sid, effRate)
                            val merged = partA.samples + partB.samples
                            if (merged.isNotEmpty()) {
                                return Triple(
                                    SherpaGeneratedAudio(merged, partA.sampleRate),
                                    pitchAndRole.first,
                                    pitchAndRole.second
                                )
                            }
                        }
                    }
                    throw IllegalStateException(lastErr?.message ?: "长句合成失败")
                }

                fun generateAsyncSafe(index: Int) = async(Dispatchers.Default) {
                    try {
                        Result.success(generateChunkWithRetry(index))
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        Result.failure(t)
                    }
                }

                var currentDeferred = generateAsyncSafe(0)

                for (idx in chunks.indices) {
                    if (!isActive || mySession != ttsSessionId) break
                    val chunk = chunks[idx]

                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            val pct = ((chunk.startOffset * 100f) / fullText.length.coerceAtLeast(1))
                                .toInt().coerceIn(0, 100)
                            setStatus("正在合成并朗读（$pct%，第 ${chunk.startOffset}/${fullText.length} 字）…")
                        }
                    }

                    val (generated, effPitch, roleLabel) = currentDeferred.await().getOrThrow()
                    if (!isActive || mySession != ttsSessionId) break

                    val nextDeferred = if (idx + 1 < chunks.size) {
                        generateAsyncSafe(idx + 1)
                    } else {
                        null
                    }

                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            val pct = ((chunk.startOffset * 100f) / fullText.length.coerceAtLeast(1))
                                .toInt().coerceIn(0, 100)
                            val roleTag = if (isMultiRoleActive()) " · $roleLabel" else ""
                            setStatus("正在朗读（$pct%，第 ${chunk.startOffset}/${fullText.length} 字$roleTag）")
                        }
                    }

                    if (abs(effPitch - 1.0f) > 0.01f) {
                        try {
                            createdTrack.playbackParams = createdTrack.playbackParams.setPitch(effPitch.coerceIn(0.5f, 1.8f))
                        } catch (_: Exception) {}
                    }

                    // Add natural pause after period / paragraph endings so sentence boundaries are audible
                    val trimmedChunk = chunk.text.trimEnd()
                    val endsWithParagraph = chunk.text.endsWith("\n")
                    val endsWithSentence = trimmedChunk.endsWith("。") || trimmedChunk.endsWith("！") ||
                        trimmedChunk.endsWith("？") || trimmedChunk.endsWith(".") ||
                        trimmedChunk.endsWith("!") || trimmedChunk.endsWith("?")
                    val pauseMs = when {
                        endsWithParagraph -> 420
                        endsWithSentence -> 280
                        trimmedChunk.endsWith("；") || trimmedChunk.endsWith(";") -> 180
                        else -> 60
                    }
                    val silenceSamples = (outRate * pauseMs) / 1000

                    val samples = generated.samples
                    val totalSamples = samples.size + silenceSamples
                    val pcm = ShortArray(totalSamples)
                    for (i in samples.indices) {
                        pcm[i] = (samples[i].coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
                    }
                    // Remaining tail stays 0 (silence pause)

                    val chunkDurSec = samples.size.toFloat() / generated.sampleRate.coerceAtLeast(8000)
                    val spokenChars = chunk.text.trim().length
                    if (spokenChars >= 10 && chunkDurSec >= 0.8f) {
                        val obsBase = (spokenChars / chunkDurSec) / speechRate.coerceAtLeast(0.5f)
                        if (obsBase in 2.0f..10.0f) {
                            ttsBaseCharsPerSec = ttsBaseCharsPerSec * 0.6f + obsBase * 0.4f
                        }
                    }

                    val step = 2048
                    var offset = 0
                    while (offset < totalSamples && isActive && mySession == ttsSessionId) {
                        val count = minOf(step, totalSamples - offset)
                        createdTrack.write(pcm, offset, count)
                        offset += count
                        val frac = offset.toFloat() / totalSamples.coerceAtLeast(1)
                        ttsCharOffset = (chunk.startOffset + (chunk.text.length * frac).toInt())
                            .coerceIn(chunk.startOffset, chunk.endOffset)
                    }

                    if (isActive && mySession == ttsSessionId) {
                        ttsCharOffset = chunk.endOffset
                    }
                    if (nextDeferred != null) {
                        currentDeferred = nextDeferred
                    }
                }

                // Wait for final audio frames to finish playing before stopping track (prevents early cut-off near end)
                if (isActive && mySession == ttsSessionId) {
                    val estTailMs = ((minBuf / 2.0) / outRate.coerceAtLeast(8000) * 1000.0).toLong().coerceIn(200L, 1200L)
                    kotlinx.coroutines.delay(estTailMs)
                    withContext(Dispatchers.Main) {
                        if (mySession == ttsSessionId) {
                            isSpeaking = false
                            ttsPaused = false
                            ttsCharOffset = 0
                            updateSpeakButton()
                            setStatus("朗读完成（100%）")
                        }
                    }
                }
            } catch (e: Throwable) {
                if (mySession == ttsSessionId && e !is kotlinx.coroutines.CancellationException) {
                    withContext(Dispatchers.Main) {
                        isSpeaking = false
                        ttsPaused = ttsCharOffset in 1 until fullText.length
                        updateSpeakButton()
                        setStatus("神经网络朗读中断：${e.message}")
                    }
                }
            } finally {
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
                if (track != null) {
                    try {
                        track.stop()
                        track.release()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun startSpeakingAndroidTts(
        engine: TextToSpeech,
        fullText: String,
        chunks: List<IndexedSpeakChunk>
    ) {
        stopSherpaPlayback()
        ttsCharOffset = chunks.first().startOffset
        val mySession = ++ttsSessionId
        engine.stop()

        fun speakChunkAt(idx: Int) {
            if (mySession != ttsSessionId) return
            val chunk = chunks.getOrNull(idx)
            if (chunk == null) {
                runOnUiThread {
                    if (mySession != ttsSessionId) return@runOnUiThread
                    isSpeaking = false
                    ttsPaused = false
                    ttsCharOffset = 0
                    updateSpeakButton()
                    setStatus("朗读完成")
                }
                return
            }

            val prevText = if (idx > 0) chunks[idx - 1].text else {
                fullText.substring((chunk.startOffset - 40).coerceAtLeast(0), chunk.startOffset)
            }
            val resolved = VoiceProfileManager.resolveParamsForSegment(
                tts = engine,
                preset = selectedAndroidPreset,
                emotion = selectedEmotion,
                emotionIntensity = emotionIntensity,
                userRate = speechRate,
                userPitch = speechPitch,
                segmentText = chunk.text,
                previousContext = prevText
            )

            if (!selectedAndroidPreset.isPassthrough) {
                engine.language = resolved.locale
                if (resolved.voice != null) {
                    try {
                        engine.voice = resolved.voice
                    } catch (_: Exception) {}
                }
            }
            engine.setSpeechRate(resolved.rate)
            engine.setPitch(resolved.pitch)

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (mySession != ttsSessionId) return
                    ttsActiveChunkStartOffset = chunk.startOffset
                    ttsActiveChunkLength = chunk.text.length
                    ttsActiveChunkStartTimeMs = SystemClock.elapsedRealtime()
                    ttsRangeStartReceived = false
                    ttsCharOffset = chunk.startOffset
                    runOnUiThread {
                        if (mySession != ttsSessionId) return@runOnUiThread
                        val pct = ((chunk.startOffset * 100f) / fullText.length.coerceAtLeast(1))
                            .toInt().coerceIn(0, 100)
                        val roleTag = if (selectedAndroidPreset.isMultiRole) " · ${resolved.roleLabel}" else ""
                        setStatus("正在朗读（$pct%，第 ${chunk.startOffset}/${fullText.length} 字$roleTag）…")
                    }
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (mySession != ttsSessionId) return
                    ttsRangeStartReceived = true
                    ttsCharOffset = (chunk.startOffset + start).coerceIn(0, fullText.length)
                }

                override fun onDone(utteranceId: String?) {
                    if (mySession != ttsSessionId) return
                    val elapsedSec = ((SystemClock.elapsedRealtime() - ttsActiveChunkStartTimeMs)
                        .coerceAtLeast(300L)) / 1000f
                    val spokenChars = chunk.text.trim().length
                    if (spokenChars >= 12 && elapsedSec >= 0.8f) {
                        val observedBase = (spokenChars / elapsedSec) / resolved.rate.coerceAtLeast(0.5f)
                        if (observedBase in 2.0f..10.0f) {
                            ttsBaseCharsPerSec = ttsBaseCharsPerSec * 0.6f + observedBase * 0.4f
                        }
                    }

                    ttsCharOffset = chunk.endOffset
                    val trimmed = chunk.text.trimEnd()
                    val pauseMs = when {
                        chunk.text.endsWith("\n") -> 380L
                        trimmed.endsWith("。") || trimmed.endsWith("！") || trimmed.endsWith("？") -> 260L
                        else -> 60L
                    }
                    mainHandler.postDelayed({ speakChunkAt(idx + 1) }, pauseMs)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (mySession != ttsSessionId) return
                    runOnUiThread {
                        if (mySession != ttsSessionId) return@runOnUiThread
                        isSpeaking = false
                        ttsPaused = ttsCharOffset in 1 until fullText.length
                        updateSpeakButton()
                        setStatus("朗读中断，请检查所选语音引擎")
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (mySession != ttsSessionId) return
                    runOnUiThread {
                        if (mySession != ttsSessionId) return@runOnUiThread
                        isSpeaking = false
                        ttsPaused = ttsCharOffset in 1 until fullText.length
                        updateSpeakButton()
                        setStatus("朗读中断 (code=$errorCode)，请检查所选语音引擎")
                    }
                }
            })

            engine.speak(chunk.text, TextToSpeech.QUEUE_FLUSH, null, "s_${mySession}_$idx")
        }

        isSpeaking = true
        ttsPaused = false
        updateSpeakButton()
        speakChunkAt(0)
    }

    private fun pauseSpeaking() {
        val fullLen = etContent.text.length
        ttsCharOffset = getCurrentTtsOffset(fullLen)
        ttsSessionId++
        stopSherpaPlayback()
        tts?.stop()
        isSpeaking = false
        ttsPaused = ttsCharOffset in 1 until fullLen
        updateSpeakButton()
        if (fullLen > 0) {
            etContent.setSelection(ttsCharOffset.coerceIn(0, fullLen))
        }
        val pct = if (fullLen > 0) ((ttsCharOffset * 100f) / fullLen).toInt().coerceIn(0, 100) else 0
        setStatus("已暂停（$pct%，第 $ttsCharOffset/$fullLen 字），下次将从此处继续")
    }

    private fun resetSpeakingPosition() {
        ttsSessionId++
        stopSherpaPlayback()
        tts?.stop()
        isSpeaking = false
        ttsPaused = false
        ttsCharOffset = 0
        ttsSourceTextHash = 0
        updateSpeakButton()
    }

    private fun seekSpeakingBySeconds(deltaSeconds: Int) {
        val fullText = etContent.text.toString()
        if (fullText.trim().isEmpty()) {
            toast("请先输入或导入要朗读的文字")
            return
        }

        val currentHash = fullText.hashCode()
        if (currentHash != ttsSourceTextHash) {
            ttsSourceTextHash = currentHash
            ttsCharOffset = 0
            ttsPaused = false
        }

        val fullLen = fullText.length
        val currentPos = getCurrentTtsOffset(fullLen)
        val deltaChars = (deltaSeconds * getEffectiveCharsPerSec()).toInt()
        val maxPos = (fullLen - 1).coerceAtLeast(0)
        val targetPos = (currentPos + deltaChars).coerceIn(0, maxPos)
        ttsCharOffset = targetPos
        etContent.setSelection(targetPos)

        val actionLabel = if (deltaSeconds > 0) "快进 ${deltaSeconds}秒" else "后退 ${-deltaSeconds}秒"
        val pct = ((targetPos * 100f) / fullLen.coerceAtLeast(1)).toInt().coerceIn(0, 100)

        if (isSpeaking) {
            startSpeaking(targetPos)
            setStatus("已$actionLabel（$pct%，第 $targetPos/$fullLen 字）")
        } else {
            ttsPaused = targetPos > 0
            updateSpeakButton()
            setStatus("已$actionLabel，定位至第 $targetPos/$fullLen 字（$pct%）")
        }
    }

    private fun updateSpeakButton() {
        if (isSpeaking) {
            btnSpeak.text = "暂停朗读"
            btnSpeak.setBackgroundResource(R.drawable.bg_danger_btn)
        } else if (ttsPaused) {
            btnSpeak.text = "继续朗读"
            btnSpeak.setBackgroundResource(R.drawable.bg_primary_btn)
        } else {
            btnSpeak.text = "开始朗读"
            btnSpeak.setBackgroundResource(R.drawable.bg_primary_btn)
        }
    }

    // ==================== Import / Export ====================

    private fun importTxtFile(uri: Uri) {
        setBusy(true, "正在读取 TXT 文件…")
        uiScope.launch {
            try {
                val (name, text) = withContext(Dispatchers.IO) {
                    val fileName = queryDisplayName(uri).removeSuffix(".txt")
                    val content = contentResolver.openInputStream(uri)?.use { stream ->
                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                    } ?: ""
                    Pair(fileName, content)
                }
                resetSpeakingPosition()
                etTitle.setText(name)
                etContent.setText(text)
                etContent.setSelection(0)
                setBusy(false, "已导入 TXT：$name（${text.length} 字），点击任意位置可播放")
            } catch (e: Exception) {
                setBusy(false, "导入 TXT 失败：${e.message}")
                toast("导入 TXT 失败")
            }
        }
    }

    private fun importPdfFile(uri: Uri) {
        setBusy(true, "正在离线解析 PDF 文档…")
        uiScope.launch {
            try {
                val fileName = queryDisplayName(uri).removeSuffix(".pdf")
                val (text, pages) = withContext(Dispatchers.IO) {
                    PdfHelper.extractTextFromPdf(this@MainActivity, uri)
                }
                resetSpeakingPosition()
                etTitle.setText(fileName)
                etContent.setText(text)
                etContent.setSelection(0)
                if (text.isEmpty()) {
                    setBusy(false, "PDF 共 $pages 页，未提取到可选中文字（可能是纯图片扫描件）")
                    toast("未提取到文字，可能是纯图片扫描版 PDF")
                } else {
                    setBusy(false, "已导入 PDF：$fileName（共 $pages 页，${text.length} 字）")
                }
            } catch (e: Exception) {
                setBusy(false, "解析 PDF 失败：${e.message}")
                toast("PDF 解析失败：${e.message}")
            }
        }
    }

    private fun saveTxtFile(uri: Uri) {
        val text = etContent.text.toString()
        setBusy(true, "正在导出 TXT…")
        uiScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("无法写入文件")
                }
                setBusy(false, "已导出 TXT（${text.length} 字）")
                toast("TXT 导出成功")
            } catch (e: Exception) {
                setBusy(false, "导出 TXT 失败：${e.message}")
                toast("导出 TXT 失败")
            }
        }
    }

    private fun savePdfFile(uri: Uri) {
        val title = etTitle.text.toString()
        val text = etContent.text.toString()
        setBusy(true, "正在排版并导出 PDF…")
        uiScope.launch {
            try {
                val pages = withContext(Dispatchers.IO) {
                    PdfHelper.exportTextToPdf(this@MainActivity, uri, title, text)
                }
                setBusy(false, "已导出 PDF（共 $pages 页）")
                toast("PDF 导出成功（共 $pages 页）")
            } catch (e: Exception) {
                setBusy(false, "导出 PDF 失败：${e.message}")
                toast("导出 PDF 失败：${e.message}")
            }
        }
    }

    private fun buildAndroidChunkConfigurator(): (TextToSpeech, String, String) -> Unit {
        val presetSnap = selectedAndroidPreset
        val emotionSnap = selectedEmotion
        val intensitySnap = emotionIntensity
        val rateSnap = speechRate
        val pitchSnap = speechPitch
        return { engine, chunk, prevChunk ->
            val resolved = VoiceProfileManager.resolveParamsForSegment(
                tts = engine,
                preset = presetSnap,
                emotion = emotionSnap,
                emotionIntensity = intensitySnap,
                userRate = rateSnap,
                userPitch = pitchSnap,
                segmentText = chunk,
                previousContext = prevChunk
            )
            if (!presetSnap.isPassthrough) {
                engine.language = resolved.locale
                if (resolved.voice != null) {
                    try {
                        engine.voice = resolved.voice
                    } catch (_: Exception) {}
                }
            }
            engine.setSpeechRate(resolved.rate)
            engine.setPitch(resolved.pitch)
        }
    }

    private fun buildSherpaChunkResolver(): (String, String) -> Pair<Int, Float> {
        val spkSnap = selectedSherpaSpeaker
        val emotionSnap = selectedEmotion
        val intensitySnap = emotionIntensity
        val rateSnap = speechRate
        val pitchSnap = speechPitch
        return { chunk, prevChunk ->
            val sid = if (spkSnap?.isMultiRole == true) {
                sherpaEngine.resolveMultiRoleSid(chunk, prevChunk).first
            } else {
                spkSnap?.sid ?: 0
            }
            val (effRate, _) = VoiceProfileManager.computeEmotionProsody(
                emotion = emotionSnap,
                emotionIntensity = intensitySnap,
                userRate = rateSnap,
                userPitch = pitchSnap,
                segmentText = chunk,
                preserveNeuralTones = true
            )
            Pair(sid, effRate)
        }
    }

    private fun saveWavFile(uri: Uri) {
        val text = etContent.text.toString().trim()
        val targetRate = selectedWavSampleRate

        wavStartMs = SystemClock.elapsedRealtime()
        layoutWavProgress.visibility = View.VISIBLE
        progressWavExport.progress = 0
        tvWavPercent.text = "WAV 导出 0%"
        tvWavTime.text = "00:00"
        mainHandler.removeCallbacks(wavTimerRunnable)
        mainHandler.post(wavTimerRunnable)
        val rateLabel = if (targetRate != null) "${targetRate}Hz" else "原始采样率"
        setBusy(true, "正在离线合成 WAV 音频（$rateLabel）…")

        uiScope.launch {
            try {
                if (usingEdgeOnline) {
                    val voiceSnap = selectedEdgeVoice
                    val emotionSnap = selectedEmotion
                    val intensitySnap = emotionIntensity
                    val rateSnap = speechRate
                    val pitchSnap = speechPitch
                    TtsAudioExporter.exportEdgeToWav(
                        context = this@MainActivity,
                        edgeEngine = edgeOnlineEngine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = targetRate,
                        resolveChunk = { chunk, prevChunk ->
                            val (shortName, locale, _) = if (voiceSnap.isMultiRole) {
                                edgeOnlineEngine.resolveMultiRoleVoice(chunk, prevChunk)
                            } else {
                                Triple(voiceSnap.shortName, voiceSnap.locale, voiceSnap.displayName)
                            }
                            val (effRate, effPitch) = VoiceProfileManager.computeEmotionProsody(
                                emotion = emotionSnap,
                                emotionIntensity = intensitySnap,
                                userRate = rateSnap,
                                userPitch = pitchSnap,
                                segmentText = chunk,
                                preserveNeuralTones = true
                            )
                            TtsAudioExporter.EdgeChunkVoiceParams(shortName, locale, effRate, effPitch)
                        }
                    ) { cur, total ->
                        val pct = ((cur * 100f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                        progressWavExport.progress = pct
                        tvWavPercent.text = "WAV 导出 $pct% ($cur/$total)"
                        setStatus("微软云端正在合成 WAV（$rateLabel · $pct%，第 $cur/$total 段）…")
                    }
                } else if (usingSherpaBuiltin && sherpaEngine.isReady) {
                    TtsAudioExporter.exportSherpaToWav(
                        context = this@MainActivity,
                        sherpa = sherpaEngine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = targetRate,
                        resolveChunk = buildSherpaChunkResolver()
                    ) { cur, total ->
                        val pct = ((cur * 100f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                        progressWavExport.progress = pct
                        tvWavPercent.text = "WAV 导出 $pct% ($cur/$total)"
                        setStatus("神经网络正在合成 WAV（$rateLabel · $pct%，第 $cur/$total 段）…")
                    }
                } else {
                    val engine = tts ?: throw IllegalStateException("本地语音引擎尚未就绪")
                    TtsAudioExporter.exportToWav(
                        context = this@MainActivity,
                        tts = engine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = targetRate,
                        configureChunk = buildAndroidChunkConfigurator()
                    ) { cur, total ->
                        val pct = ((cur * 100f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                        progressWavExport.progress = pct
                        tvWavPercent.text = "WAV 导出 $pct% ($cur/$total)"
                        setStatus("正在合成 WAV（$rateLabel · $pct%，第 $cur/$total 段）…")
                    }
                }
                progressWavExport.progress = 100
                tvWavPercent.text = "WAV 导出 100% ($rateLabel)"
                mainHandler.removeCallbacks(wavTimerRunnable)
                setBusy(false, "WAV 音频导出完成（$rateLabel · 100%）")
                toast("WAV 音频已保存")
            } catch (e: Exception) {
                mainHandler.removeCallbacks(wavTimerRunnable)
                layoutWavProgress.visibility = View.GONE
                setBusy(false, "导出 WAV 失败：${e.message}")
                toast("导出 WAV 失败：${e.message}")
            }
        }
    }

    private fun saveM4aFile(uri: Uri) {
        val text = etContent.text.toString().trim()
        val sampleRate = selectedSampleRate
        val bitrateKbps = selectedBitrateKbps

        wavStartMs = SystemClock.elapsedRealtime()
        layoutWavProgress.visibility = View.VISIBLE
        progressWavExport.progress = 0
        tvWavPercent.text = "M4A 导出 0% (${sampleRate}Hz · ${bitrateKbps}kbps)"
        tvWavTime.text = "00:00"
        mainHandler.removeCallbacks(wavTimerRunnable)
        mainHandler.post(wavTimerRunnable)
        setBusy(true, "正在离线合成 M4A（${sampleRate}Hz · ${bitrateKbps}kbps）…")

        uiScope.launch {
            try {
                if (usingEdgeOnline) {
                    val voiceSnap = selectedEdgeVoice
                    val emotionSnap = selectedEmotion
                    val intensitySnap = emotionIntensity
                    val rateSnap = speechRate
                    val pitchSnap = speechPitch
                    TtsAudioExporter.exportEdgeToM4a(
                        context = this@MainActivity,
                        edgeEngine = edgeOnlineEngine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = sampleRate,
                        bitrateKbps = bitrateKbps,
                        resolveChunk = { chunk, prevChunk ->
                            val (shortName, locale, _) = if (voiceSnap.isMultiRole) {
                                edgeOnlineEngine.resolveMultiRoleVoice(chunk, prevChunk)
                            } else {
                                Triple(voiceSnap.shortName, voiceSnap.locale, voiceSnap.displayName)
                            }
                            val (effRate, effPitch) = VoiceProfileManager.computeEmotionProsody(
                                emotion = emotionSnap,
                                emotionIntensity = intensitySnap,
                                userRate = rateSnap,
                                userPitch = pitchSnap,
                                segmentText = chunk,
                                preserveNeuralTones = true
                            )
                            TtsAudioExporter.EdgeChunkVoiceParams(shortName, locale, effRate, effPitch)
                        }
                    ) { cur, total, phase ->
                        val pct = if (phase.startsWith("编码")) {
                            95
                        } else {
                            ((cur * 90f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 90)
                        }
                        progressWavExport.progress = pct
                        tvWavPercent.text = "M4A $phase $pct% ($cur/$total)"
                        setStatus("微软云端正在导出 M4A（${sampleRate}Hz · ${bitrateKbps}kbps · $pct%）…")
                    }
                } else if (usingSherpaBuiltin && sherpaEngine.isReady) {
                    TtsAudioExporter.exportSherpaToM4a(
                        context = this@MainActivity,
                        sherpa = sherpaEngine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = sampleRate,
                        bitrateKbps = bitrateKbps,
                        resolveChunk = buildSherpaChunkResolver()
                    ) { cur, total, phase ->
                        val pct = if (phase.startsWith("编码")) {
                            95
                        } else {
                            ((cur * 90f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 90)
                        }
                        progressWavExport.progress = pct
                        tvWavPercent.text = "M4A $phase $pct% ($cur/$total)"
                        setStatus("神经网络正在导出 M4A（${sampleRate}Hz · ${bitrateKbps}kbps · $pct%）…")
                    }
                } else {
                    val engine = tts ?: throw IllegalStateException("本地语音引擎尚未就绪")
                    TtsAudioExporter.exportToM4a(
                        context = this@MainActivity,
                        tts = engine,
                        text = text,
                        outputUri = uri,
                        targetSampleRate = sampleRate,
                        bitrateKbps = bitrateKbps,
                        configureChunk = buildAndroidChunkConfigurator()
                    ) { cur, total, phase ->
                        val pct = if (phase.startsWith("编码")) {
                            95
                        } else {
                            ((cur * 90f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 90)
                        }
                        progressWavExport.progress = pct
                        tvWavPercent.text = "M4A $phase $pct% ($cur/$total)"
                        setStatus("正在导出 M4A（${sampleRate}Hz · ${bitrateKbps}kbps · $pct%）…")
                    }
                }
                progressWavExport.progress = 100
                tvWavPercent.text = "M4A 导出 100% (${sampleRate}Hz · ${bitrateKbps}kbps)"
                mainHandler.removeCallbacks(wavTimerRunnable)
                setBusy(false, "M4A 音频导出完成（${sampleRate}Hz · ${bitrateKbps}kbps）")
                toast("M4A 音频已保存")
            } catch (e: Exception) {
                mainHandler.removeCallbacks(wavTimerRunnable)
                layoutWavProgress.visibility = View.GONE
                setBusy(false, "导出 M4A 失败：${e.message}")
                toast("导出 M4A 失败：${e.message}")
            }
        }
    }

    // ==================== Audio Player & STT ====================

    private fun loadAudioFile(uri: Uri) {
        releaseMediaPlayer()
        selectedAudioUri = uri
        val name = queryDisplayName(uri)
        try {
            val mp = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                prepare()
                setOnCompletionListener {
                    btnAudioPlay.text = "播放"
                    mainHandler.removeCallbacks(audioTickRunnable)
                }
            }
            mediaPlayer = mp
            layoutAudioPlayer.visibility = View.VISIBLE
            tvAudioName.text = name
            etTitle.setText(name.substringBeforeLast("."))
            seekAudio.max = mp.duration.coerceAtLeast(1)
            seekAudio.progress = 0
            tvAudioTime.text = "00:00 / ${formatMs(mp.duration)}"
            btnAudioPlay.text = "播放"
            setStatus("已加载音频：$name（时长 ${formatMs(mp.duration)}）")
        } catch (e: Exception) {
            toast("无法播放该音频格式：${e.message}")
            setStatus("加载音频失败：${e.message}")
        }
    }

    private fun toggleAudioPlay() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            btnAudioPlay.text = "播放"
            mainHandler.removeCallbacks(audioTickRunnable)
        } else {
            try {
                mp.playbackParams = PlaybackParams().setSpeed(speedSteps[speedIndex])
            } catch (_: Exception) {}
            mp.start()
            btnAudioPlay.text = "暂停"
            mainHandler.post(audioTickRunnable)
        }
    }

    private fun updateAudioProgressUi(mp: MediaPlayer) {
        seekAudio.progress = mp.currentPosition
        tvAudioTime.text = "${formatMs(mp.currentPosition)} / ${formatMs(mp.duration)}"
    }

    private fun releaseMediaPlayer() {
        mainHandler.removeCallbacks(audioTickRunnable)
        mediaPlayer?.let {
            try {
                if (it.isPlaying) it.stop()
                it.release()
            } catch (_: Exception) {}
        }
        mediaPlayer = null
    }

    private fun prewarmSpeechRecognizer() {
        if (speechRecognizer == null && SpeechRecognizer.isRecognitionAvailable(this)) {
            try {
                ensureSpeechRecognizer(forceRecreate = false)
            } catch (_: Exception) {}
        }
    }

    private fun checkMicAndDictate() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("当前手机未检测到系统语音识别服务")
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startVoiceDictation()
        } else {
            requestMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun ensureSpeechRecognizer(forceRecreate: Boolean = false): SpeechRecognizer {
        if (!forceRecreate) {
            speechRecognizer?.let { return it }
        }
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setStatus(if (isRecognizingFile) "正在高速识别音频轨…" else "正在聆听，请说话…")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                commitLivePartial()
                if (isRecognizingFile) {
                    stopFileRecognition()
                    val msg = mapSpeechError(error)
                    setStatus("音频轨识别结束：$msg（如设备不支持文件流识别，可使用播放对照或实时语音听写）")
                    return
                }
                val needsRecreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_CLIENT ||
                    error == SpeechRecognizer.ERROR_SERVER
                if (isDictating && cbContinuous.isChecked &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
                ) {
                    val delayMs = if (needsRecreate) 120L else 60L
                    mainHandler.postDelayed({
                        if (isDictating) launchMicListen(forceRecreate = needsRecreate)
                    }, delayMs)
                } else {
                    stopVoiceDictation()
                    if (needsRecreate) {
                        try { speechRecognizer?.destroy() } catch (_: Exception) {}
                        speechRecognizer = null
                    }
                    setStatus("语音识别停止：${mapSpeechError(error)}")
                }
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = list?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    finalizeTranscribedText(text)
                } else {
                    commitLivePartial()
                }
                if (isRecognizingFile) {
                    stopFileRecognition()
                    setStatus("音频轨识别完成")
                } else if (isDictating && cbContinuous.isChecked) {
                    // Reuse bound SpeechRecognizer immediately without 200ms teardown/rebind lag
                    mainHandler.postDelayed({
                        if (isDictating) launchMicListen(forceRecreate = false)
                    }, 40L)
                } else {
                    stopVoiceDictation()
                    setStatus("语音转文字完成")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    updateLivePartialText(partial)
                    setStatus("实时识别中：$partial")
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = sr
        return sr
    }

    private fun startVoiceDictation() {
        stopFileRecognition()
        isDictating = true
        livePartialStart = -1
        livePartialLength = 0
        btnDictate.text = "停止听写"
        btnDictate.setBackgroundResource(R.drawable.bg_danger_btn)
        launchMicListen(forceRecreate = false)
    }

    private fun launchMicListen(forceRecreate: Boolean = false) {
        val sr = ensureSpeechRecognizer(forceRecreate = forceRecreate)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 450L)
        }
        sr.startListening(intent)
    }

    private fun stopVoiceDictation() {
        isDictating = false
        commitLivePartial()
        btnDictate.text = "实时语音转文字"
        btnDictate.setBackgroundResource(R.drawable.bg_primary_btn)
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
    }

    private fun startFileRecognition(uri: Uri) {
        if (!AudioFileTranscriber.isSupported()) {
            toast("音频轨直接识别需要 Android 13 及以上系统，当前可使用下方播放器配合语音听写或手动校对")
            setStatus("当前系统低于 Android 13，已开启音频播放器对照模式")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("当前手机未检测到系统语音识别服务")
            return
        }

        stopVoiceDictation()
        isRecognizingFile = true
        livePartialStart = -1
        livePartialLength = 0
        btnRecognizeFile.text = "停止识别"
        setBusy(true, "正在高速解码音频并实时识别…")

        try {
            // Fresh recognizer session for Android 13+ EXTRA_AUDIO_SOURCE pipe
            val sr = ensureSpeechRecognizer(forceRecreate = true)
            val (intent, thread) = AudioFileTranscriber.createAudioStreamIntent(
                context = this,
                audioUri = uri,
                onProgress = { pct, curMs, totMs ->
                    runOnUiThread {
                        if (isRecognizingFile) {
                            setStatus("正在高速识别音频轨（$pct% · ${formatMs(curMs)} / ${formatMs(totMs)}）")
                        }
                    }
                },
                onDecodeError = { err ->
                    runOnUiThread {
                        if (isRecognizingFile) {
                            setStatus("音频解码提示：$err")
                        }
                    }
                }
            )
            audioDecodeThread = thread
            sr.startListening(intent)
            thread.start()
        } catch (e: Exception) {
            stopFileRecognition()
            toast("无法启动音频轨识别：${e.message}")
        }
    }

    private fun stopFileRecognition() {
        isRecognizingFile = false
        commitLivePartial()
        btnRecognizeFile.text = "识别音频轨"
        setBusy(false, tvStatus.text.toString())
        try {
            audioDecodeThread?.interrupt()
            audioDecodeThread = null
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
    }

    private fun updateLivePartialText(partial: String) {
        val editable = etContent.text ?: return
        if (livePartialStart < 0 || livePartialStart > editable.length) {
            val prefix = if (cbTimestamp.isChecked) {
                val now = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                "[$now] "
            } else {
                ""
            }
            val joiner = if (editable.isEmpty() || editable.endsWith("\n")) "" else "\n"
            if (joiner.isNotEmpty() || prefix.isNotEmpty()) {
                editable.append("$joiner$prefix")
            }
            livePartialStart = editable.length
            editable.append(partial)
            livePartialLength = partial.length
        } else {
            val end = (livePartialStart + livePartialLength).coerceAtMost(editable.length)
            editable.replace(livePartialStart, end, partial)
            livePartialLength = partial.length
        }
        etContent.setSelection(editable.length)
    }

    private fun finalizeTranscribedText(segment: String) {
        val editable = etContent.text ?: return
        if (livePartialStart >= 0 && livePartialStart <= editable.length) {
            val end = (livePartialStart + livePartialLength).coerceAtMost(editable.length)
            editable.replace(livePartialStart, end, segment)
            livePartialStart = -1
            livePartialLength = 0
            etContent.setSelection(editable.length)
        } else {
            appendTranscribedText(segment)
        }
    }

    private fun commitLivePartial() {
        livePartialStart = -1
        livePartialLength = 0
    }

    private fun appendTranscribedText(segment: String) {
        val prefix = if (cbTimestamp.isChecked) {
            val now = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            "[$now] "
        } else {
            ""
        }
        val existing = etContent.text.toString()
        val joiner = if (existing.isEmpty() || existing.endsWith("\n")) "" else "\n"
        etContent.append("$joiner$prefix$segment")
        etContent.setSelection(etContent.text.length)
    }

    // ==================== Utilities ====================

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "音频录制错误"
        SpeechRecognizer.ERROR_CLIENT -> "客户端状态重置"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少录音权限"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "系统语音服务需要离线语音包"
        SpeechRecognizer.ERROR_NO_MATCH -> "未识别到语音内容"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音服务繁忙"
        SpeechRecognizer.ERROR_SERVER -> "语音服务暂不支持该模式"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "长时间无声音输入"
        else -> "错误码 $code"
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "未命名文档"
            }
        }
        return "未命名文档"
    }

    private fun buildBaseFileName(): String {
        val raw = etTitle.text.toString().trim()
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (raw.isNotEmpty()) return raw
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "播音听书_$ts"
    }

    private fun formatMs(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    private fun setBusy(busy: Boolean, statusMsg: String) {
        progressBusy.visibility = if (busy) View.VISIBLE else View.GONE
        tvStatus.text = statusMsg
    }

    private fun setStatus(msg: String) {
        tvStatus.text = msg
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(wavTimerRunnable)
        mainHandler.removeCallbacks(hideFastScrollRunnable)
        stopSherpaPlayback()
        edgeOnlineEngine.shutdown()
        sherpaEngine.release()
        stopVoiceDictation()
        stopFileRecognition()
        speechRecognizer?.destroy()
        releaseMediaPlayer()
        tts?.stop()
        tts?.shutdown()
        uiScope.cancel()
    }
}
