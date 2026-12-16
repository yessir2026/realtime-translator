package com.example.translator.pipeline

import android.content.Context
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
import com.example.translator.engine.SystemVoiceAsr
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
 * ASR 两条路径：
 *  - 有 Key：录音文件 → 云端/本地识别（FallbackAsrEngine）
 *  - 无 Key：SystemVoiceAsr 直接听实时麦克风（SpeechRecognizer 不能识别文件）
 *
 * 两种采集模式：PTT（按住说话）、AUTO（连续识别 / VAD 自动切句）。
 * 播报译文期间暂停拾音，防止自激。
 */
class TranslationPipeline(
    private val context: Context,
    private val cloudConfig: CloudConfig,
    private val roomConfig: RoomConfig,
    private val vadConfig: VadConfig = VadConfig()
) {
    enum class Mode { PTT, AUTO }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val useCloudAsr get() = cloudConfig.isUsable

    private val capture = AudioCapture(context)
    private val audioRoute = BluetoothAudioRoute(context)
    private val systemAsr = SystemVoiceAsr(context)
    private val streamCapture = StreamAudioCapture(
        context = context,
        config = vadConfig,
        onSpeechStart = { _state.value = PipelineState.Listening() },
        onSegment = { file, seconds -> handleAudioFile(file, seconds) }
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
    }

    fun setMode(next: Mode) {
        if (next == _mode.value) return
        stopAll()
        _mode.value = next
    }

    // ---------- PTT 按住说话 ----------

    fun startListening() {
        if (capture.isRecording) return
        if (!useCloudAsr) {
            // 无 Key：直接听实时麦克风
            _state.value = PipelineState.Listening()
            systemAsr.start(
                lang = roomConfig.myLang,
                continuous = false,
                onText = { text -> handleText(text) },
                onError = { msg -> _state.value = PipelineState.Error(msg) }
            )
            return
        }
        capture.start()
        _state.value = PipelineState.Listening()
    }

    fun stopListening() {
        if (!useCloudAsr) {
            // 松开即让识别器结束本句（结果会在 onResults 回调）
            systemAsr.finishCurrent()
            return
        }
        val segment = capture.stop() ?: return
        val (file, seconds) = segment
        handleAudioFile(file, seconds)
    }

    // ---------- AUTO 自动识别 ----------

    fun startAuto() {
        if (autoJob?.isActive == true) return
        if (!useCloudAsr) {
            // 无 Key：连续识别，说完一句自动听下一句
            _state.value = PipelineState.AutoListening
            systemAsr.start(
                lang = roomConfig.myLang,
                continuous = true,
                onText = { text ->
                    handleText(text)
                    _state.value = PipelineState.AutoListening
                },
                onError = { msg -> _state.value = PipelineState.Error(msg) }
            )
            return
        }
        _state.value = PipelineState.AutoListening
        autoJob = scope.launch {
            streamCapture.start()
        }
    }

    fun stopAuto() {
        if (!useCloudAsr) {
            systemAsr.stop()
            _state.value = PipelineState.Idle
            return
        }
        streamCapture.stop()
        autoJob?.cancel()
        autoJob = null
        _state.value = PipelineState.Idle
    }

    private fun stopAll() {
        if (capture.isRecording) capture.discard()
        streamCapture.stop()
        systemAsr.stop()
        autoJob?.cancel()
        autoJob = null
        _state.value = PipelineState.Idle
    }

    /** 云端路径：录音文件 → ASR → 后续链路。 */
    private fun handleAudioFile(audioFile: java.io.File, seconds: Float) {
        _state.value = PipelineState.Recognizing(seconds)
        scope.launch {
            runCatching {
                val recognized = asr.transcribe(audioFile, roomConfig.myLang)
                handleTextInternal(
                    text = recognized.text,
                    asrSource = recognized.source
                )
            }.onFailure { e ->
                _state.value = PipelineState.Error(e.message ?: "识别失败")
            }.also {
                audioFile.delete()
            }
        }
    }

    /** 本地实时识别路径的入口。 */
    private fun handleText(text: String) {
        if (text.isBlank()) return
        _state.value = PipelineState.Translating(text)
        scope.launch {
            handleTextInternal(text, EngineSource.LOCAL)
            // 兜底：无论翻译/发送是否失败，都恢复连续拾音，避免 paused 卡死
            if (!useCloudAsr && _mode.value == Mode.AUTO) {
                systemAsr.resumeAfterPlayback()
            }
        }
    }

    /** 识别文字之后的公共链路：翻译 → 发送 → 播报 → 记录。 */
    private suspend fun handleTextInternal(text: String, asrSource: EngineSource) {
        runCatching {
            _state.value = PipelineState.Translating(text)
            val translated = translator.translate(
                text, roomConfig.myLang, roomConfig.otherLang
            )

            signaling.sendTranslation(
                roomConfig,
                TranslatePayload(
                    original = text,
                    translated = translated.text,
                    fromLang = roomConfig.myLang.code,
                    toLang = roomConfig.otherLang.code
                )
            )

            // 自己也播一遍译文便于自检；gate 防止这句被自己录回去
            speak(translated.text, roomConfig.otherLang)

            val event = TranslationEvent(
                direction = Direction.MY_TO_OTHER,
                original = text,
                translated = translated.text,
                asrSource = asrSource,
                mtSource = translated.source,
                ttsSource = EngineSource.CLOUD
            )
            _history.value = listOf(event) + _history.value
            if (_mode.value == Mode.AUTO) _state.value = PipelineState.AutoListening
            else _state.value = PipelineState.Idle
        }.onFailure { e ->
            _state.value = PipelineState.Error(e.message ?: "处理失败")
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
        if (_mode.value == Mode.AUTO && (useCloudAsr && streamCapture.isRunning || !useCloudAsr)) {
            _state.value = PipelineState.AutoListening
        } else {
            _state.value = PipelineState.Idle
        }
    }

    /** TTS 播报：播前暂停拾音，播后恢复。 */
    private suspend fun speak(text: String, lang: Lang) {
        if (!useCloudAsr) {
            systemAsr.pauseForPlayback()
        } else if (_mode.value == Mode.AUTO) {
            streamCapture.setGated(true)
        }
        try {
            val audio = tts.synthesize(text, lang)
            if (!audio.spokenLocally && audio.bytes != null) {
                audioRoute.playBytes(audio.bytes)
            }
        } finally {
            if (!useCloudAsr) {
                systemAsr.resumeAfterPlayback()
            } else if (_mode.value == Mode.AUTO) {
                streamCapture.setGated(false)
            }
        }
    }

    fun routeDescription(): String = audioRoute.routeDescription()

    fun release() {
        stopAll()
        systemAsr.release()
        signaling.disconnect()
    }
}
