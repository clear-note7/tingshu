package com.voxpage.shengzhi

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Views
    private lateinit var tvVersion: TextView
    private lateinit var tvCharCount: TextView
    private lateinit var tabDocToAudio: TextView
    private lateinit var tabAudioToDoc: TextView
    private lateinit var panelDocToAudio: LinearLayout
    private lateinit var panelAudioToDoc: LinearLayout

    // Doc -> Audio views
    private lateinit var btnImportTxt: TextView
    private lateinit var btnImportPdf: TextView
    private lateinit var btnPaste: TextView
    private lateinit var btnClear: TextView
    private lateinit var spinnerVoice: Spinner
    private lateinit var tvRate: TextView
    private lateinit var seekRate: SeekBar
    private lateinit var tvPitch: TextView
    private lateinit var seekPitch: SeekBar
    private lateinit var btnSpeak: TextView
    private lateinit var btnExportWav: TextView

    // Audio -> Doc views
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
    private lateinit var btnAudioBack: TextView
    private lateinit var btnAudioForward: TextView
    private lateinit var btnAudioSpeed: TextView
    private lateinit var btnInsertTimestamp: TextView

    // Shared Workspace & Export views
    private lateinit var progressBusy: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var etTitle: EditText
    private lateinit var etContent: EditText
    private lateinit var btnCopy: TextView
    private lateinit var btnExportTxt: TextView
    private lateinit var btnExportPdf: TextView

    // TTS state
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeaking = false
    private var speechRate = 1.0f
    private var speechPitch = 1.0f
    private val voiceChoices = mutableListOf<Pair<String, Locale>>()
    private var selectedLocale: Locale = Locale.CHINA
    private lateinit var spinnerWavQuality: Spinner
    private lateinit var layoutWavProgress: LinearLayout
    private lateinit var tvWavPercent: TextView
    private lateinit var tvWavTime: TextView
    private lateinit var progressWavExport: ProgressBar
    private var selectedWavSampleRate: Int? = null
    private var wavStartMs: Long = 0L
    private val wavTimerRunnable = object : Runnable {
        override fun run() {
            if (layoutWavProgress.visibility == View.VISIBLE) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - wavStartMs).toInt()
                tvWavTime.text = formatMs(elapsed)
                mainHandler.postDelayed(this, 250)
            }
        }
    }

    // STT state
    private var speechRecognizer: SpeechRecognizer? = null
    private var isDictating = false
    private var isRecognizingFile = false
    private var audioDecodeThread: Thread? = null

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
        bindViews()
        setupVersionBadge()
        setupTabs()
        setupDocToAudioControls()
        setupAudioToDocControls()
        setupEditorAndExports()

        tts = TextToSpeech(this, this)
    }

    private fun bindViews() {
        tvVersion = findViewById(R.id.tvVersion)
        tvCharCount = findViewById(R.id.tvCharCount)
        tabDocToAudio = findViewById(R.id.tabDocToAudio)
        tabAudioToDoc = findViewById(R.id.tabAudioToDoc)
        panelDocToAudio = findViewById(R.id.panelDocToAudio)
        panelAudioToDoc = findViewById(R.id.panelAudioToDoc)

        btnImportTxt = findViewById(R.id.btnImportTxt)
        btnImportPdf = findViewById(R.id.btnImportPdf)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        spinnerVoice = findViewById(R.id.spinnerVoice)
        tvRate = findViewById(R.id.tvRate)
        seekRate = findViewById(R.id.seekRate)
        tvPitch = findViewById(R.id.tvPitch)
        seekPitch = findViewById(R.id.seekPitch)
        btnSpeak = findViewById(R.id.btnSpeak)
        btnExportWav = findViewById(R.id.btnExportWav)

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
        btnAudioBack = findViewById(R.id.btnAudioBack)
        btnAudioForward = findViewById(R.id.btnAudioForward)
        btnAudioSpeed = findViewById(R.id.btnAudioSpeed)
        btnInsertTimestamp = findViewById(R.id.btnInsertTimestamp)

        progressBusy = findViewById(R.id.progressBusy)
        tvStatus = findViewById(R.id.tvStatus)
        etTitle = findViewById(R.id.etTitle)
        etContent = findViewById(R.id.etContent)
        btnCopy = findViewById(R.id.btnCopy)
        btnExportTxt = findViewById(R.id.btnExportTxt)
        btnExportPdf = findViewById(R.id.btnExportPdf)
        spinnerWavQuality = findViewById(R.id.spinnerWavQuality)
        layoutWavProgress = findViewById(R.id.layoutWavProgress)
        tvWavPercent = findViewById(R.id.tvWavPercent)
        tvWavTime = findViewById(R.id.tvWavTime)
        progressWavExport = findViewById(R.id.progressWavExport)

        val qualityLabels = listOf(
            "原始引擎 PCM (默认)",
            "无损高音质 · 48kHz 16-bit",
            "无损标准 · 44.1kHz 16-bit"
        )
        val qAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, qualityLabels)
        qAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerWavQuality.adapter = qAdapter
        spinnerWavQuality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedWavSampleRate = when (pos) {
                    1 -> 48000
                    2 -> 44100
                    else -> null
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupVersionBadge() {
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.01"
        } catch (_: Exception) {
            "1.0.01"
        }
        tvVersion.text = "v$ver"
    }

    private fun setupTabs() {
        fun selectTab(docToAudio: Boolean) {
            panelDocToAudio.visibility = if (docToAudio) View.VISIBLE else View.GONE
            panelAudioToDoc.visibility = if (docToAudio) View.GONE else View.VISIBLE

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
        tabAudioToDoc.setOnClickListener { selectTab(false) }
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
                etContent.setText(clipText)
                etContent.setSelection(clipText.length)
                setStatus("已粘贴 ${clipText.length} 字")
            }
        }

        btnClear.setOnClickListener {
            stopSpeaking()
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
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                speechPitch = 0.5f + progress * 0.1f
                tvPitch.text = String.format(Locale.US, "音调 %.1fx", speechPitch)
                tts?.setPitch(speechPitch)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnSpeak.setOnClickListener {
            if (isSpeaking) {
                stopSpeaking()
            } else {
                startSpeaking()
            }
        }

        btnExportWav.setOnClickListener {
            if (!ttsReady) {
                toast("语音引擎正在初始化或系统未安装离线语音包")
                return@setOnClickListener
            }
            if (etContent.text.toString().trim().isEmpty()) {
                toast("请先输入或导入要转成音频的文字")
                return@setOnClickListener
            }
            stopSpeaking()
            val fileName = "${buildBaseFileName()}.wav"
            createWavLauncher.launch(fileName)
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

    // ==================== TTS ====================

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ttsReady = false
            setStatus("系统 TTS 语音引擎不可用，请在手机设置中检查文字转语音引擎")
            return
        }

        ttsReady = true
        val engine = tts ?: return
        engine.setSpeechRate(speechRate)
        engine.setPitch(speechPitch)

        val candidates = listOf(
            "小露-超品质（温柔女声）" to Locale.SIMPLIFIED_CHINESE,
            "小露-高品质（温柔女声）" to Locale.SIMPLIFIED_CHINESE,
            "中文（普通话）" to Locale.SIMPLIFIED_CHINESE,
            "中文（繁体）" to Locale.TRADITIONAL_CHINESE,
            "English (US)" to Locale.US,
            "English (UK)" to Locale.UK,
            "日本語" to Locale.JAPANESE,
            "系统默认" to Locale.getDefault()
        )
        voiceChoices.clear()
        for (item in candidates) {
            val avail = engine.isLanguageAvailable(item.second)
            if (avail >= TextToSpeech.LANG_AVAILABLE || item.first == "系统默认") {
                voiceChoices.add(item)
            }
        }
        if (voiceChoices.isEmpty()) {
            voiceChoices.add("系统默认" to Locale.getDefault())
        }

        val labels = voiceChoices.map { it.first }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerVoice.adapter = adapter
        spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedLocale = voiceChoices[pos].second
                tts?.language = selectedLocale
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        selectedLocale = voiceChoices.first().second
        engine.language = selectedLocale
        setStatus("就绪 · 已连接本地 TTS 引擎 (${voiceChoices.first().first})")
    }

    private fun startSpeaking() {
        val engine = tts
        if (!ttsReady || engine == null) {
            toast("本地语音引擎尚未就绪")
            return
        }
        val text = etContent.text.toString().trim()
        if (text.isEmpty()) {
            toast("请先输入或导入要朗读的文字")
            return
        }

        val chunks = TtsAudioExporter.splitTextIntoChunks(text, 1200)
        if (chunks.isEmpty()) return

        engine.language = selectedLocale
        engine.setSpeechRate(speechRate)
        engine.setPitch(speechPitch)
        engine.stop()

        val lastId = "speak_${chunks.size - 1}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                val idx = utteranceId?.removePrefix("speak_")?.toIntOrNull() ?: 0
                runOnUiThread {
                    setStatus("正在朗读第 ${idx + 1}/${chunks.size} 段…")
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == lastId) {
                    runOnUiThread {
                        isSpeaking = false
                        updateSpeakButton()
                        setStatus("朗读完成")
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                runOnUiThread {
                    isSpeaking = false
                    updateSpeakButton()
                    setStatus("朗读中断，请检查系统语音引擎")
                }
            }
        })

        chunks.forEachIndexed { idx, chunk ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunk, mode, null, "speak_$idx")
        }

        isSpeaking = true
        updateSpeakButton()
    }

    private fun stopSpeaking() {
        tts?.stop()
        isSpeaking = false
        updateSpeakButton()
    }

    private fun updateSpeakButton() {
        if (isSpeaking) {
            btnSpeak.text = "停止朗读"
            btnSpeak.setBackgroundResource(R.drawable.bg_danger_btn)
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
                etTitle.setText(name)
                etContent.setText(text)
                setBusy(false, "已导入 TXT：$name（${text.length} 字）")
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
                etTitle.setText(fileName)
                etContent.setText(text)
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

    private fun saveWavFile(uri: Uri) {
        val engine = tts ?: return
        val text = etContent.text.toString().trim()
        engine.language = selectedLocale
        engine.setSpeechRate(speechRate)
        engine.setPitch(speechPitch)

        wavStartMs = android.os.SystemClock.elapsedRealtime()
        layoutWavProgress.visibility = View.VISIBLE
        progressWavExport.progress = 0
        tvWavPercent.text = "WAV 导出 0%"
        tvWavTime.text = "00:00"
        mainHandler.removeCallbacks(wavTimerRunnable)
        mainHandler.post(wavTimerRunnable)
        setBusy(true, "正在离线合成 WAV 音频…")
        uiScope.launch {
            try {
                TtsAudioExporter.exportToWav(
                    context = this@MainActivity,
                    tts = engine,
                    text = text,
                    outputUri = uri,
                    targetSampleRate = selectedWavSampleRate
                ) { cur, total ->
                    val pct = ((cur * 100f) / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                    progressWavExport.progress = pct
                    tvWavPercent.text = "WAV 导出 $pct% ($cur/$total)"
                    setStatus("正在合成 WAV 音频（$pct%，第 $cur / $total 段）…")
                }
                progressWavExport.progress = 100
                tvWavPercent.text = "WAV 导出 100%"
                mainHandler.removeCallbacks(wavTimerRunnable)
                setBusy(false, "WAV 音频导出完成（100%）")
                toast("WAV 音频已保存")
            } catch (e: Exception) {
                mainHandler.removeCallbacks(wavTimerRunnable)
                layoutWavProgress.visibility = View.GONE
                setBusy(false, "导出 WAV 失败：${e.message}")
                toast("导出 WAV 失败：${e.message}")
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

    private fun ensureSpeechRecognizer(): SpeechRecognizer {
        speechRecognizer?.destroy()
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setStatus(if (isRecognizingFile) "正在识别音频轨…" else "正在聆听，请说话…")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                if (isRecognizingFile) {
                    stopFileRecognition()
                    val msg = mapSpeechError(error)
                    setStatus("音频轨识别结束：$msg（如设备不支持文件流识别，可使用播放对照或实时语音听写）")
                    return
                }
                if (isDictating && cbContinuous.isChecked &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    mainHandler.postDelayed({ if (isDictating) launchMicListen() }, 250)
                } else {
                    stopVoiceDictation()
                    setStatus("语音识别停止：${mapSpeechError(error)}")
                }
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = list?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    appendTranscribedText(text)
                }
                if (isRecognizingFile) {
                    stopFileRecognition()
                    setStatus("音频轨识别完成")
                } else if (isDictating && cbContinuous.isChecked) {
                    mainHandler.postDelayed({ if (isDictating) launchMicListen() }, 200)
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
                    setStatus("识别中：$partial")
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
        btnDictate.text = "停止听写"
        btnDictate.setBackgroundResource(R.drawable.bg_danger_btn)
        launchMicListen()
    }

    private fun launchMicListen() {
        val sr = ensureSpeechRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        sr.startListening(intent)
    }

    private fun stopVoiceDictation() {
        isDictating = false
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
        btnRecognizeFile.text = "停止识别"
        setBusy(true, "正在解码音频并送入系统离线语音识别…")

        try {
            val sr = ensureSpeechRecognizer()
            val (intent, thread) = AudioFileTranscriber.createAudioStreamIntent(
                context = this,
                audioUri = uri,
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
        btnRecognizeFile.text = "识别音频轨"
        setBusy(false, tvStatus.text.toString())
        try {
            audioDecodeThread?.interrupt()
            audioDecodeThread = null
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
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
        return "声纸_$ts"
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
        stopVoiceDictation()
        stopFileRecognition()
        speechRecognizer?.destroy()
        releaseMediaPlayer()
        tts?.stop()
        tts?.shutdown()
        uiScope.cancel()
    }
}
