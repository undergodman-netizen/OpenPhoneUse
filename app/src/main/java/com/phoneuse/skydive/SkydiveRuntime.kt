package com.phoneuse.skydive

import android.Manifest
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.WindowManager
import com.phoneuse.app.AppGraph
import com.phoneuse.app.Source
import com.phoneuse.i18n.tr
import com.phoneuse.router.ContextualAction
import com.phoneuse.router.GestureGeometry
import com.phoneuse.router.LocalIntentParser
import com.phoneuse.router.ParsedIntent
import com.phoneuse.router.ScreenClassifier
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.skydive.bubble.SkydiveBubble
import com.phoneuse.ui.MainActivity
import com.phoneuse.ui.chat.asChatRunner
import com.phoneuse.voice.VoiceRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Lightweight Gemini Live account placeholder so Settings/Permissions keep compiling
 * without any ChatGPT/OpenAI/WebRTC auth.
 */
internal object NoOrbAccount {
    val label: StateFlow<String?> = MutableStateFlow(null).asStateFlow()
    val loaded: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
    suspend fun load() = Unit
    suspend fun signOut() = Unit
}

/**
 * Reuses the existing floating orb ([SkydiveBubble]) and ink overlay, wired directly into
 * OpenPhoneUse's main chat relay (`AppGraph.runner`) powered by the 3-tier Gemini hybrid brain:
 * - Tier 0: Local intent parsing, direct deep links, GestureGeometry vector strokes, ScreenMode
 * - Tier 1: Gemini Decisions API (`gemini-decision-1`, 0 output tokens)
 * - Tier 2: `gemini-3.5-flash-lite`
 *
 * Uses zero-cost on-device [VoiceRecognizer] instead of WebRTC/ChatGPT Skydive. Main thread.
 */
internal object SkydiveRuntime : LiveSession, SkydiveBubble.Actions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val account = NoOrbAccount

    private val backgroundSince: StateFlow<Long?> by lazy {
        AppGraph.uiVisible
            .map { front -> if (front) null else System.currentTimeMillis() }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    private val _progress = MutableStateFlow<SessionProgress?>(null)
    override val progress: StateFlow<SessionProgress?> = _progress.asStateFlow()

    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    private val _leaveApp = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val leaveApp: SharedFlow<Unit> = _leaveApp.asSharedFlow()

    val setupRequested = MutableStateFlow(false)

    val chat by lazy { SkydiveChat(AppGraph.chats, this, scope) }

    /** Main chat screen runner (relays straight to the normal 3-tier Gemini agent!). */
    val chatRunner by lazy { AppGraph.runner.asChatRunner() }

    private var app: Context? = null
    private var bubble: SkydiveBubble? = null
    private var bubbleJob: Job? = null
    private var voice: VoiceRecognizer? = null
    private var voiceLevel = 0f
    private var pendingSendJob: Job? = null

    fun hasMicrophone(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun blocker(): String? = when {
        AppGraph.runner.running.value -> tr("Start this when the current task finishes.", "지금 작업이 끝난 뒤에 시작해 주세요.")
        PhoneUseAccessibilityService.instance == null -> tr("Turn on the accessibility service first.", "접근성 서비스를 먼저 켜 주세요.")
        else -> null
    }

    suspend fun openOrSetUp(context: Context) {
        if (PhoneUseAccessibilityService.instance == null) openSettings(context) else open(context)
    }

    fun open(context: Context) {
        val service = PhoneUseAccessibilityService.instance ?: return
        app = service.applicationContext
        if (bubble == null) {
            backgroundSince
            val shown = SkydiveBubble(service, this) { voiceLevel }
            bubble = shown
            _open.value = true
            bubbleJob = scope.launch {
                launch {
                    PhoneUseAccessibilityService.connected.first { !it }
                    close()
                }
                launch {
                    combine(backgroundSince, AppGraph.runner.running, locked(service)) { since, task, locked ->
                        since != null && !task && !locked
                    }.collect(shown::setVisible)
                }
                shown.show(this)
            }
        }
        enableMicrophone(context)
        _leaveApp.tryEmit(Unit)
    }

    private fun locked(context: Context) = callbackFlow {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.action == Intent.ACTION_SCREEN_OFF || keyguard.isKeyguardLocked)
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        context.registerReceiver(receiver, filter)
        send(keyguard.isKeyguardLocked)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    fun enableMicrophone(context: Context) {
        if (bubble != null && hasMicrophone(context) && !SkydiveService.ready.value) {
            SkydiveService.start(context.applicationContext)
        }
    }

    override fun close() {
        stop()
        voice?.destroy()
        voice = null
        val shown = bubble ?: return
        bubble = null
        _open.value = false
        bubbleJob?.cancel()
        shown.close()
        app?.let(SkydiveService::stop)
    }

    override fun submit(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        pendingSendJob?.cancel()
        handleCommand(clean)
    }

    override fun toggleVoice() {
        val ctx = app ?: PhoneUseAccessibilityService.instance?.applicationContext ?: return
        if (!hasMicrophone(ctx)) {
            openSettings(ctx)
            return
        }
        if (_listening.value) {
            voice?.stop()
            _listening.value = false
            voiceLevel = 0f
            return
        }
        val recognizer = voice ?: VoiceRecognizer(
            context = ctx,
            onText = { spoken ->
                _listening.value = false
                voiceLevel = 0f
                val clean = spoken.trim()
                if (clean.isNotEmpty()) handleSpoken(clean)
            },
            onPartial = { partial ->
                bubble?.notice(partial.take(80))
            },
            onInterrupted = {
                _listening.value = false
                voiceLevel = 0f
            },
            onAudioActivity = {
                voiceLevel = 0.7f
            },
        ).also { voice = it }
        _listening.value = true
        val lang = java.util.Locale.getDefault().toLanguageTag()
        recognizer.start(lang)
    }

    /** Routes spoken commands through Tier 0 ScreenMode awareness before relaying to the main chat agent. */
    private fun handleSpoken(text: String) {
        val intent = LocalIntentParser.parse(text)
        if (intent is ParsedIntent.DrawShape) {
            dispatchShape(intent.shape)
            bubble?.notice(tr("Drew ${intent.shape.name.lowercase()}", "${intent.shape.name.lowercase()} 그렸어요"))
            return
        }
        if (intent is ParsedIntent.Unknown) {
            val svc = PhoneUseAccessibilityService.instance
            if (svc != null) {
                val activePkg = runCatching { svc.rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
                val mode = ScreenClassifier.classifySignals(activePkg, hasEditableNode = true)
                val ctxAction = ScreenClassifier.interpretBareUtterance(mode, text)
                if (ctxAction is ContextualAction.ArmChatSend) {
                    // 1.5s cancelable amber ring window before relaying bare chat text.
                    bubble?.notice(tr("Sending in 1.5s… tap orb to cancel", "1.5초 후 보내기… 취소하려면 탭"))
                    pendingSendJob?.cancel()
                    pendingSendJob = scope.launch {
                        delay(ctxAction.cancelDelayMs)
                        handleCommand("type and send: ${ctxAction.text}")
                    }
                    return
                }
            }
        }
        handleCommand(text)
    }

    /** Relays the command straight into the main OpenPhoneUse chat conversation (3-tier Gemini brain). */
    private fun handleCommand(text: String) {
        val intent = LocalIntentParser.parse(text)
        if (intent is ParsedIntent.DrawShape) {
            dispatchShape(intent.shape)
            return
        }
        scope.launch {
            val conversationId = AppGraph.runner.activeConversation.value
            val started = AppGraph.runner.send(
                conversationId = conversationId,
                text = text,
                source = Source.APP,
            )
            if (!started) {
                bubble?.notice(tr("Finish the current task first.", "현재 작업을 먼저 끝내 주세요."))
            }
        }
    }

    /** Dispatches normalized `0..1000` [GestureGeometry] vector strokes over the active screen canvas. */
    fun dispatchShape(shape: GestureGeometry.Shape) {
        val svc = PhoneUseAccessibilityService.instance ?: return
        val wm = svc.getSystemService(WindowManager::class.java)
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds
        } else {
            val dm = svc.resources.displayMetrics
            android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
        val padX = (bounds.width() * 0.15f).toInt()
        val padY = (bounds.height() * 0.22f).toInt()
        val pixelStrokes = GestureGeometry.scaleToBounds(
            GestureGeometry.strokes(shape),
            left = bounds.left + padX,
            top = bounds.top + padY,
            right = bounds.right - padX,
            bottom = bounds.bottom - padY,
        )
        scope.launch {
            for (stroke in pixelStrokes) {
                val path = Path().apply {
                    val first = stroke.points.first()
                    moveTo(first.first, first.second)
                    stroke.points.drop(1).forEach { (x, y) -> lineTo(x, y) }
                }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, stroke.durationMs.coerceIn(60L, 1200L)))
                    .build()
                runCatching { svc.dispatchGesture(gesture, null, null) }
                delay(stroke.durationMs + 40L)
            }
        }
    }

    override fun run(goal: String): SessionResult {
        if (goal.isNotBlank()) handleCommand(goal)
        return SessionResult(SessionOutcome.COMPLETED, tr("Sent to Gemini chat.", "Gemini 채팅으로 전달했어요."), 0, emptyList())
    }

    override fun followUp(text: String) {
        handleCommand(text)
    }

    override fun stop() {
        pendingSendJob?.cancel()
        pendingSendJob = null
        voice?.cancel()
        _listening.value = false
        voiceLevel = 0f
        AppGraph.runner.stop()
    }

    override fun openChat() {
        val ctx = app ?: PhoneUseAccessibilityService.instance?.applicationContext ?: return
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    override fun openSettings() {
        val ctx = app ?: PhoneUseAccessibilityService.instance?.applicationContext ?: return
        openSettings(ctx)
    }

    private fun openSettings(context: Context) {
        setupRequested.value = true
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private const val TAG = "LiveOrb"
}
