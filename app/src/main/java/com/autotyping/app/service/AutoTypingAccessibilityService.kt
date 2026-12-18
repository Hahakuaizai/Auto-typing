package com.autotyping.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ProgressBar
import android.widget.TextView
import com.autotyping.app.R
import com.autotyping.app.model.ConfigStore
import com.autotyping.app.model.TypingConfig
import com.autotyping.app.model.TypingMode
import com.autotyping.app.model.TypingPlanner
import com.autotyping.app.model.TypingState
import com.autotyping.app.model.TypingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.random.Random

class AutoTypingAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var typingJob: Job? = null
    @Volatile
    private var paused: Boolean = false

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayStatusView: TextView? = null
    private var overlayProgressBar: ProgressBar? = null
    private var overlayStartPauseBtn: TextView? = null
    private var overlayStateCollectorJob: Job? = null

    private lateinit var configStore: ConfigStore

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        configStore = ConfigStore(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        _isConnected.value = true
        updateState(TypingState(status = TypingStatus.IDLE, message = "无障碍服务已连接"))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Focus lookup is performed on-demand during typing to avoid noisy overhead.
    }

    override fun onInterrupt() {
        stopTypingInternal("服务被系统中断")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cleanup() {
        stopTypingInternal("服务已断开")
        hideOverlayInternal()
        _isConnected.value = false
        if (instance === this) {
            instance = null
        }
    }

    private fun updateState(newState: TypingState) {
        _typingState.value = newState
    }

    private fun showOverlayInternal(): Boolean {
        if (overlayView != null) return true
        val wm = windowManager ?: return false
        return runCatching {
            val view = LayoutInflater.from(this).inflate(R.layout.overlay_controller, null)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 40
                y = 260
            }

            overlayStatusView = view.findViewById(R.id.tvOverlayStatus)
            overlayProgressBar = view.findViewById(R.id.pbOverlayProgress)
            overlayStartPauseBtn = view.findViewById(R.id.btnOverlayStartPause)
            val stopBtn = view.findViewById<TextView>(R.id.btnOverlayStop)
            val closeBtn = view.findViewById<TextView>(R.id.btnOverlayClose)
            val dragHandle = view.findViewById<View>(R.id.overlayDragHandle)

            overlayStartPauseBtn?.setOnClickListener {
                val cur = _typingState.value
                if (cur.isActive) {
                    togglePauseInternal()
                } else {
                    val cfg = configStore.loadConfig()
                    startTypingInternal(cfg)
                }
            }
            stopBtn.setOnClickListener {
                stopTypingInternal("已手动停止")
            }
            closeBtn.setOnClickListener {
                hideOverlayInternal()
            }

            attachDragListener(dragHandle, params, wm, view)
            wm.addView(view, params)
            overlayView = view
            overlayParams = params
            _overlayVisible.value = true

            overlayStateCollectorJob?.cancel()
            overlayStateCollectorJob = serviceScope.launch {
                _typingState.collect { st ->
                    renderOverlayState(st)
                }
            }
            true
        }.getOrElse { false }
    }

    private fun hideOverlayInternal() {
        overlayStateCollectorJob?.cancel()
        overlayStateCollectorJob = null
        val view = overlayView ?: return
        runCatching { windowManager?.removeView(view) }
        overlayView = null
        overlayParams = null
        overlayStatusView = null
        overlayProgressBar = null
        overlayStartPauseBtn = null
        _overlayVisible.value = false
    }

    private fun renderOverlayState(st: TypingState) {
        overlayStatusView?.text = when (st.status) {
            TypingStatus.COUNTDOWN -> "倒计时 ${st.countdownSec}s · 请聚焦输入框"
            TypingStatus.TYPING -> "第${st.currentRound}/${st.totalRounds}轮 · ${st.currentStep}/${st.totalSteps}"
            TypingStatus.PAUSED -> "已暂停 · ${st.currentStep}/${st.totalSteps}"
            TypingStatus.COMPLETED -> "已完成 (${st.totalRounds}轮)"
            TypingStatus.ERROR -> st.message
            TypingStatus.IDLE -> st.message
        }
        overlayProgressBar?.progress = st.progressPercent
        overlayStartPauseBtn?.text = when (st.status) {
            TypingStatus.TYPING, TypingStatus.COUNTDOWN -> "暂停"
            TypingStatus.PAUSED -> "继续"
            else -> "开始"
        }
    }

    private fun attachDragListener(
        handle: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        rootView: View
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) {
                        dragging = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    runCatching { wm.updateViewLayout(rootView, params) }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging
                else -> false
            }
        }
    }

    private fun startTypingInternal(rawConfig: TypingConfig): Boolean {
        val config = rawConfig.sanitized()
        val steps = TypingPlanner.buildSteps(config)
        if (steps.isEmpty()) {
            updateState(TypingState(status = TypingStatus.ERROR, message = "文本为空，请先输入内容"))
            return false
        }

        typingJob?.cancel()
        paused = false

        typingJob = serviceScope.launch {
            try {
                // Countdown phase so user can switch to target app and tap the input box.
                for (sec in config.startDelaySec downTo 1) {
                    waitIfPaused()
                    updateState(
                        TypingState(
                            status = TypingStatus.COUNTDOWN,
                            totalSteps = steps.size,
                            totalRounds = config.repeatCount,
                            countdownSec = sec,
                            message = "${sec} 秒后开始打字，请点选目标输入框"
                        )
                    )
                    delay(1000L)
                }

                val sendKeywords = TypingPlanner.parseKeywords(config.sendButtonKeywords)

                for (round in 1..config.repeatCount) {
                    waitIfPaused()
                    val targetNode = findTargetInputNode()
                    if (targetNode == null) {
                        updateState(
                            TypingState(
                                status = TypingStatus.ERROR,
                                currentRound = round,
                                totalRounds = config.repeatCount,
                                message = "未检测到聚焦输入框，请先点击输入区域"
                            )
                        )
                        return@launch
                    }

                    var buffer = if (config.clearBeforeStart) {
                        setNodeText(targetNode, "")
                        ""
                    } else {
                        readCurrentNodeText(targetNode)
                    }

                    for ((index, piece) in steps.withIndex()) {
                        waitIfPaused()
                        if (!isActive) return@launch

                        val node = findTargetInputNode() ?: targetNode
                        val ok = when (config.mode) {
                            TypingMode.CHAR_BY_CHAR -> {
                                val nextText = buffer + piece
                                if (setNodeText(node, nextText)) {
                                    buffer = nextText
                                    true
                                } else {
                                    pastePiece(node, piece)
                                }
                            }

                            TypingMode.LINE_BY_LINE -> {
                                val lineText = if (config.autoClickSend) {
                                    piece
                                } else if (buffer.isEmpty()) {
                                    piece
                                } else {
                                    "$buffer\n$piece"
                                }
                                val written = if (setNodeText(node, lineText)) {
                                    buffer = if (config.autoClickSend) "" else lineText
                                    true
                                } else {
                                    pastePiece(node, if (config.autoClickSend) piece else "\n$piece")
                                }
                                if (written && config.autoClickSend) {
                                    delay(120L)
                                    clickSendButton(sendKeywords)
                                }
                                written
                            }

                            TypingMode.PASTE_FALLBACK -> {
                                pastePiece(node, piece)
                            }
                        }

                        if (!ok) {
                            updateState(
                                TypingState(
                                    status = TypingStatus.ERROR,
                                    currentStep = index,
                                    totalSteps = steps.size,
                                    currentRound = round,
                                    totalRounds = config.repeatCount,
                                    message = "输入失败：目标框不支持写入，可切换粘贴兜底模式"
                                )
                            )
                            return@launch
                        }

                        updateState(
                            TypingState(
                                status = TypingStatus.TYPING,
                                currentStep = index + 1,
                                totalSteps = steps.size,
                                currentRound = round,
                                totalRounds = config.repeatCount,
                                message = "正在输入第 $round/${config.repeatCount} 轮 (${index + 1}/${steps.size})"
                            )
                        )

                        if (index < steps.lastIndex) {
                            val waitMs = TypingPlanner.computeDelayMs(
                                config.charDelayMs,
                                config.jitterMs,
                                Random.nextDouble()
                            )
                            delay(waitMs)
                        }
                    }

                    if (config.autoClickSend && config.mode != TypingMode.LINE_BY_LINE) {
                        delay(150L)
                        clickSendButton(sendKeywords)
                    }

                    if (round < config.repeatCount && config.repeatIntervalMs > 0L) {
                        delay(config.repeatIntervalMs)
                    }
                }

                updateState(
                    TypingState(
                        status = TypingStatus.COMPLETED,
                        currentStep = steps.size,
                        totalSteps = steps.size,
                        currentRound = config.repeatCount,
                        totalRounds = config.repeatCount,
                        message = "全部完成，共输入 ${config.repeatCount} 轮"
                    )
                )
            } catch (_: CancellationException) {
                // State updated by stopTypingInternal.
            } catch (t: Throwable) {
                updateState(
                    TypingState(
                        status = TypingStatus.ERROR,
                        message = "执行异常：${t.message ?: t.javaClass.simpleName}"
                    )
                )
            }
        }
        return true
    }

    private suspend fun waitIfPaused() {
        while (paused) {
            delay(150L)
        }
    }

    private fun togglePauseInternal() {
        val cur = _typingState.value
        if (!cur.isActive) return
        paused = !paused
        updateState(
            cur.copy(
                status = if (paused) TypingStatus.PAUSED else TypingStatus.TYPING,
                message = if (paused) "已暂停" else "继续输入中"
            )
        )
    }

    private fun stopTypingInternal(reason: String) {
        paused = false
        typingJob?.cancel()
        typingJob = null
        updateState(TypingState(status = TypingStatus.IDLE, message = reason))
    }

    private fun findTargetInputNode(): AccessibilityNodeInfo? {
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
            if (focused.isEditable) return focused
        }

        val appWindows = windows.orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.isFocused || it.isActive }

        for (win in appWindows) {
            val root = win.root ?: continue
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
                if (focused.isEditable) return focused
            }
        }

        for (win in appWindows) {
            val root = win.root ?: continue
            findEditableFallback(root)?.let { return it }
        }

        return rootInActiveWindow?.let { findEditableFallback(it) }
    }

    private fun findEditableFallback(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visibleEditable: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isVisibleToUser) {
                if (node.isFocused) return node
                if (visibleEditable == null) visibleEditable = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return visibleEditable
    }

    private fun readCurrentNodeText(node: AccessibilityNodeInfo): String {
        if (node.isShowingHintText) return ""
        return node.text?.toString().orEmpty()
    }

    private fun setNodeText(node: AccessibilityNodeInfo, value: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, value.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, value.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
        return ok
    }

    private suspend fun pastePiece(node: AccessibilityNodeInfo, piece: String): Boolean {
        return withContext(Dispatchers.Main.immediate) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("AutoTyping", piece))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
    }

    private fun clickSendButton(keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return false
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            windows.orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { it.root }
                .forEach { add(it) }
        }

        for (root in roots) {
            val candidate = findSendNode(root, keywords)
            if (candidate != null) {
                if (performClickUpward(candidate)) return true
            }
        }
        return false
    }

    private fun findSendNode(
        root: AccessibilityNodeInfo,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var partialMatch: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEnabled && !node.isEditable) {
                val label = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                for (kw in keywords) {
                    if (label.equals(kw, ignoreCase = true) || desc.equals(kw, ignoreCase = true)) {
                        return node
                    }
                    if (partialMatch == null &&
                        (label.contains(kw, ignoreCase = true) || desc.contains(kw, ignoreCase = true))
                    ) {
                        partialMatch = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return partialMatch
    }

    private fun performClickUpward(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.isEnabled) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    companion object {
        @Volatile
        private var instance: AutoTypingAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _overlayVisible = MutableStateFlow(false)
        val overlayVisible: StateFlow<Boolean> = _overlayVisible.asStateFlow()

        private val _typingState = MutableStateFlow(TypingState())
        val typingState: StateFlow<TypingState> = _typingState.asStateFlow()

        fun isServiceEnabled(context: Context): Boolean {
            if (_isConnected.value) return true
            val expected = ComponentName(context, AutoTypingAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expected) return true
            }
            return false
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

        fun showOverlay(): Boolean = instance?.showOverlayInternal() ?: false

        fun hideOverlay() {
            instance?.hideOverlayInternal()
        }

        fun startTyping(config: TypingConfig): Boolean =
            instance?.startTypingInternal(config) ?: false

        fun togglePause() {
            instance?.togglePauseInternal()
        }

        fun stopTyping() {
            instance?.stopTypingInternal("已停止")
        }
    }
}
