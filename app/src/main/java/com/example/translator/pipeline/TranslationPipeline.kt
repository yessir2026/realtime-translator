package com.example.translator.pipeline

import android.content.Context
import android.util.Log
import com.example.translator.audio.AudioCapture
import com.example.translator.audio.BluetoothAudioRoute
import com.example.translator.audio.StreamAudioCapture
import com.example.translator.audio.VadConfig
import com.example.translator.core.CloudConfig
import com.example.translator.core.Direction
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import com.example.translator.core.PipelineState
import com.example.translator.core.RoomConfig
import com.example.translator.core.TranslatePayload
import com.example.translator.core.TranslationEvent
import com.example.translator.engine.CloudAsrEngine
import com.example.translator.engine.CloudTranslationEngine
import com.example.translator.engine.CloudTtsEngine
import com.example.translator.engine.FallbackAsrEngine
import com.example.translator.engine.FallbackTranslationEngine
import com.example.translator.engine.FallbackTtsEngine
import com.example.translator.engine.LocalAsrEngine
import com.example.translator.engine.LocalTranslationEngine
import com.example.translator.engine.LocalTtsEngine
import com.example.translator.signal.SignalingClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 核心编排：
 *   我说 → 采集 → ASR(我方语言) → 翻译(对方语言) → 发信令给对方
 *   对方说 → 收到信令译文 → 用我方语言 TTS → 蓝牙耳机播放
 *
 * ASR：有 Key 走云端 Whisper，否则（含失败降级）走本地 Vosk 离线识别 WAV 文件。
 * 两种采集模式：PTT（按住说话录 m4a/wav）、AUTO（VAD 自动切句生成 WAV）。
 * 播报译文期间对采集 gate，防止自激。
 */
class TranslationPipeline(
    private val context: Context,
    private val cloudConfig: CloudConfig,
    private val roomConfig: RoomConfig,
    private val vadConfig: VadConfig = VadConfig()
) {
    enum class Mode { PTT, AUTO }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val capture = AudioCapture(context)
    private val audioRoute = BluetoothAudioRoute(context)
    private val streamCapture = StreamAudioCapture(
        context = context,
        config = vadConfig,
        onSpeechStart = { _state.value = PipelineState.Listening() },
        onSegment = { file, seconds -> handleSegment(file, seconds) }
    )

    private val asr: FallbackAsrEngine by lazy {
        FallbackAsrEngine(
            cloud = CloudAsrEngine(cloudConfig),
            local = LocalAsrEngine(context),
            config = cloudConfig
        )
    }
    private val translator: FallbackTranslationEngine by lazy {
        FallbackTranslationEngine(
            cloud = CloudTranslationEngine(cloudConfig),
            local = LocalTranslationEngine(),
            config = cloudConfig
        )
    }
    private val tts: FallbackTtsEngine by lazy {
        FallbackTtsEngine(
            cloud = CloudTtsEngine(cloudConfig),
            local = LocalTtsEngine(context),
            config = cloudConfig
        )
    }

    private val signaling = SignalingClient()

    private val _state = MutableStateFlow<PipelineState>(PipelineState.Idle)
    val state: StateFlow<PipelineState> = _state.asStateFlow()

    private val _history = MutableStateFlow<List<TranslationEvent>>(emptyList())
    val history: StateFlow<List<TranslationEvent>> = _history.asStateFlow()

    private val _mode = MutableStateFlow(Mode.AUTO)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    private var autoJob: Job? = null

    fun connect() {
        signaling.connect(roomConfig)
        scope.launch {
            signaling.incoming.collect { payload -> playIncoming(payload) }
        }
        // 后台并行预热三个离线引擎：ASR / 翻译 / TTS。
        // 无 Key 时首句不再等待 Vosk 解压 + Kokoro 加载（可达数秒）。
        scope.launch(Dispatchers.IO) {
            Log.d(TAG, "开始预热离线引擎")
            val t0 = System.currentTimeMillis()
            runCatching { asr.warmUp(roomConfig.myLang) }
            runCatching { translator.warmUp(roomConfig.myLang, roomConfig.otherLang) }
            runCatching { tts.warmUp() }
            Log.d(TAG, "离线引擎预热完成，共 ${System.currentTimeMillis() - t0}ms")
        }
    }

    fun setMode(next: Mode) {
        if (next == _mode.value) return
        stopAll()
        _mode.value = next
    }

    // ---------- PTT 按住说话 ----------

    fun startListening() {
        if (_mode.value != Mode.PTT || capture.isRecording) return
        capture.start()
        _state.value = PipelineState.Listening()
    }

    fun stopListening() {
        val segment = capture.stop() ?: return
        val (file, seconds) = segment
        handleSegment(file, seconds)
    }

    // ---------- AUTO 自动 VAD ----------

    fun startAuto() {
        if (_mode.value != Mode.AUTO || autoJob?.isActive == true) return
        _state.value = PipelineState.AutoListening
        autoJob = scope.launch {
            streamCapture.start()
        }
    }

    fun stopAuto() {
        streamCapture.stop()
        autoJob?.cancel()
        autoJob = null
        _state.value = PipelineState.Idle
    }

    private fun stopAll() {
        if (capture.isRecording) capture.discard()
        streamCapture.stop()
        autoJob?.cancel()
        autoJob = null
        _state.value = PipelineState.Idle
    }

    /** 一段音频（无论来自 PTT 还是 VAD）走同一条 识别→翻译→发送 链路。 */
    private fun handleSegment(audioFile: java.io.File, seconds: Float) {
        _state.value = PipelineState.Recognizing(seconds)
        scope.launch {
            val t0 = System.currentTimeMillis()
            runCatching {
                val recognized = asr.transcribe(audioFile, roomConfig.myLang)
                val tAsr = System.currentTimeMillis()
                _state.value = PipelineState.Translating(recognized.text)

                val translated = translator.translate(
                    recognized.text, roomConfig.myLang, roomConfig.otherLang
                )
                val tMt = System.currentTimeMillis()

                signaling.sendTranslation(
                    roomConfig,
                    TranslatePayload(
                        original = recognized.text,
                        translated = translated.text,
                        fromLang = roomConfig.myLang.code,
                        toLang = roomConfig.otherLang.code
                    )
                )

                speak(translated.text, roomConfig.otherLang)
                val tEnd = System.currentTimeMillis()
                Log.d(
                    TAG,
                    "整句端到端 ${tEnd - t0}ms = ASR ${tAsr - t0} + 翻译 ${tMt - tAsr} + 发送/TTS/播放 ${tEnd - tMt}"
                )

                val event = TranslationEvent(
                    direction = Direction.MY_TO_OTHER,
                    original = recognized.text,
                    translated = translated.text,
                    asrSource = recognized.source,
                    mtSource = translated.source,
                    ttsSource = EngineSource.CLOUD
                )
                _history.value = listOf(event) + _history.value
                if (_mode.value == Mode.AUTO) _state.value = PipelineState.AutoListening
                else _state.value = PipelineState.Idle
            }.onFailure { e ->
                _state.value = PipelineState.Error(e.message ?: "处理失败")
            }.also {
                audioFile.delete()
            }
        }
    }

    /** 收到对方译文：用我方语言 TTS 播放，并记入字幕历史。 */
    private suspend fun playIncoming(payload: TranslatePayload) {
        _state.value = PipelineState.Speaking(payload.translated)
        runCatching {
            speak(payload.translated, roomConfig.myLang)
            val event = TranslationEvent(
                direction = Direction.OTHER_TO_MY,
                original = payload.original,
                translated = payload.translated,
                asrSource = EngineSource.CLOUD,
                mtSource = EngineSource.CLOUD,
                ttsSource = EngineSource.CLOUD
            )
            _history.value = listOf(event) + _history.value
        }.onFailure { e ->
            _state.value = PipelineState.Error(e.message ?: "播放对方语音失败")
        }
        if (_mode.value == Mode.AUTO && streamCapture.isRunning) {
            _state.value = PipelineState.AutoListening
        } else {
            _state.value = PipelineState.Idle
        }
    }

    /** TTS 播报：播前 gate 采集，播后解除。 */
    private suspend fun speak(text: String, lang: Lang) {
        val needGate = _mode.value == Mode.AUTO
        if (needGate) streamCapture.setGated(true)
        val t0 = System.currentTimeMillis()
        try {
            val audio = tts.synthesize(text, lang)
            val tSynth = System.currentTimeMillis()
            if (!audio.spokenLocally) {
                when {
                    audio.file != null -> audioRoute.playFile(audio.file)
                    audio.bytes != null -> audioRoute.playBytes(audio.bytes)
                }
            }
            Log.d(
                TAG,
                "播报「${text.take(12)}」：合成 ${tSynth - t0}ms + 播放 ${System.currentTimeMillis() - tSynth}ms"
            )
        } finally {
            if (needGate) streamCapture.setGated(false)
        }
    }

    fun routeDescription(): String = audioRoute.routeDescription()

    fun release() {
        stopAll()
        signaling.disconnect()
    }

    companion object {
        private const val TAG = "PerfPipe"
    }
}
