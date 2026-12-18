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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 核心编排（单机多语言互译）：
 *   每段语音 → VAD/PTT 采集 → 自动检测语言 → 翻译 → 播报（西语只出文字）
 *     - 检测到中文：中文→对方语言（英文/西文，设置页可切）
 *     - 检测到外文：外文→中文，中文译文播给我听
 *
 * 有 Key 时识别走云端 Qwen3-ASR（支持中英西日韩等 52 语，自带 language 字段），
 * 无 Key 时降级本地 SenseVoice（仅中英日韩粤）。语言不再编译期写死。
 * 两种采集模式：PTT（按住说话录 m4a/wav）、AUTO（VAD 自动切句生成 WAV）。
 * 播报译文期间对采集 gate，防止自激。房间信令保留：双机场景仍可把译文发给对方。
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
        // 后台并行预热离线引擎：SenseVoice（无 Key 时的兜底识别）+ 双向翻译 + TTS。
        // 有 Key 时识别走云端 Qwen3-ASR，无需本地模型，但预热兜底不亏。
        scope.launch(Dispatchers.IO) {
            Log.d(TAG, "开始预热离线引擎（对方语言=${cloudConfig.partnerLang.code}）")
            val t0 = System.currentTimeMillis()
            runCatching { asr.warmUp() }
            runCatching { translator.warmUp(Lang.ZH, Lang.EN) }
            runCatching { translator.warmUp(Lang.EN, Lang.ZH) }
            // 对方语言是西语时预热中↔西两个方向，避免首句等待 ML Kit 下载西语模型
            val partner = cloudConfig.partnerLang
            if (partner != Lang.EN) {
                runCatching { translator.warmUp(Lang.ZH, partner) }
                runCatching { translator.warmUp(partner, Lang.ZH) }
            }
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

    /** 一段音频（无论来自 PTT 还是 VAD）走同一条 自动检测语言→翻译→播报 链路。 */
    private fun handleSegment(audioFile: java.io.File, seconds: Float) {
        _state.value = PipelineState.Recognizing(seconds)
        scope.launch {
            val t0 = System.currentTimeMillis()
            runCatching {
                // 1) 中英双模型并行识别 + 自动判定语言
                val auto = asr.transcribeAuto(audioFile)
                val tAsr = System.currentTimeMillis()
                if (auto.text.isBlank()) {
                    // 环境噪音/空音频：不翻译不播报，直接回到监听，避免误触发。
                    Log.d(TAG, "空识别结果，跳过本段")
                    if (_mode.value == Mode.AUTO) _state.value = PipelineState.AutoListening
                    else _state.value = PipelineState.Idle
                    return@runCatching
                }
                _state.value = PipelineState.Translating(auto.text)

                // 2) 方向由检测结果决定：
                //    说中文 → 翻成「对方语言」（英文/西文，设置页可切）
                //    说外文 → 翻成中文给自己听
                val from = auto.lang
                val partner = cloudConfig.partnerLang
                val to = if (from == Lang.ZH) partner else Lang.ZH
                val translated = translator.translate(auto.text, from, to)
                val tMt = System.currentTimeMillis()
                if (translated.text.isBlank()) {
                    // 语气词/单字翻译后可能为空，跳过播报，避免空 WAV 让播放器报 status=0x1。
                    Log.d(TAG, "译文为空，跳过播报：原文「${auto.text}」")
                    if (_mode.value == Mode.AUTO) _state.value = PipelineState.AutoListening
                    else _state.value = PipelineState.Idle
                    return@runCatching
                }

                // 3) 房间信令：双机场景把译文发给对方（单机时服务器连不上也不影响本机播报）
                signaling.sendTranslation(
                    roomConfig,
                    TranslatePayload(
                        original = auto.text,
                        translated = translated.text,
                        fromLang = from.code,
                        toLang = to.code
                    )
                )

                // 4) 本机播报译文：中文/英文照常发音；西语端上没有地道音色，只出文字不播报。
                val speakable = to != Lang.ES
                if (speakable) {
                    speak(translated.text, to)
                } else {
                    Log.d(TAG, "目标语言为西语，只显示文字不播报（无可用西语音色）")
                }
                val tEnd = System.currentTimeMillis()
                Log.d(
                    TAG,
                    "整句 ${from.code}→${to.code} 端到端 ${tEnd - t0}ms = ASR ${tAsr - t0} + 翻译 ${tMt - tAsr} + 播报 ${tEnd - tMt} 播报=$speakable"
                )

                val event = TranslationEvent(
                    direction = if (from == Lang.ZH) Direction.MY_TO_OTHER else Direction.OTHER_TO_MY,
                    original = auto.text,
                    translated = translated.text,
                    asrSource = auto.source,
                    mtSource = translated.source,
                    ttsSource = if (speakable) translated.source else EngineSource.LOCAL
                )
                _history.value = listOf(event) + _history.value
                if (_mode.value == Mode.AUTO) _state.value = PipelineState.AutoListening
                else _state.value = PipelineState.Idle
            }.onFailure { e ->
                Log.w(TAG, "处理失败：${e.message}")
                _state.value = PipelineState.Error(e.message ?: "处理失败")
                // AUTO 模式下不能卡在错误态：短暂展示后自动回到监听，否则 VAD 继续收音但界面假死。
                if (_mode.value == Mode.AUTO) {
                    scope.launch {
                        delay(1200)
                        if (_mode.value == Mode.AUTO && _state.value is PipelineState.Error) {
                            _state.value = PipelineState.AutoListening
                        }
                    }
                }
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
        if (text.isBlank()) {
            Log.w(TAG, "speak 收到空文本，跳过")
            return
        }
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
