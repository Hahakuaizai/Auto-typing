package com.autotyping.app

import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.autotyping.app.databinding.ActivityMainBinding
import com.autotyping.app.model.ConfigStore
import com.autotyping.app.model.TypingConfig
import com.autotyping.app.model.TypingMode
import com.autotyping.app.model.TypingPreset
import com.autotyping.app.model.TypingState
import com.autotyping.app.model.TypingStatus
import com.autotyping.app.service.AutoTypingAccessibilityService
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: ConfigStore
    private var restoringUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configStore = ConfigStore(this)
        binding.topAppBar.subtitle = "v${BuildConfig.VERSION_NAME}"

        restoreConfigToUi(configStore.loadConfig())
        renderPresets(configStore.loadPresets())
        bindInteractions()
        observeServiceState()
    }

    override fun onResume() {
        super.onResume()
        refreshServiceStatusBanner()
    }

    override fun onPause() {
        super.onPause()
        persistCurrentConfig()
    }

    private fun restoreConfigToUi(config: TypingConfig) {
        restoringUi = true
        binding.etTypingText.setText(config.text)

        when (config.mode) {
            TypingMode.CHAR_BY_CHAR -> binding.chipModeChar.isChecked = true
            TypingMode.LINE_BY_LINE -> binding.chipModeLine.isChecked = true
            TypingMode.PASTE_FALLBACK -> binding.chipModePaste.isChecked = true
        }

        val delayVal = ((config.charDelayMs.coerceIn(20L, 1000L) / 10L) * 10L).toFloat()
        binding.sliderCharDelay.value = delayVal
        binding.tvCharDelayLabel.text = "每步间隔：${delayVal.toInt()} ms"

        val jitterVal = ((config.jitterMs.coerceIn(0L, 300L) / 10L) * 10L).toFloat()
        binding.sliderJitter.value = jitterVal
        binding.tvJitterLabel.text = "随机抖动：±${jitterVal.toInt()} ms"

        val startDelayVal = config.startDelaySec.coerceIn(0, 10).toFloat()
        binding.sliderStartDelay.value = startDelayVal
        binding.tvStartDelayLabel.text = "启动倒计时：${startDelayVal.toInt()} 秒"

        binding.etRepeatCount.setText(config.repeatCount.toString())
        binding.etRepeatInterval.setText(config.repeatIntervalMs.toString())
        binding.switchClearBefore.isChecked = config.clearBeforeStart
        binding.switchAutoSend.isChecked = config.autoClickSend
        binding.etSendKeywords.setText(config.sendButtonKeywords)
        restoringUi = false
    }

    private fun collectConfigFromUi(): TypingConfig {
        val mode = when (binding.chipGroupMode.checkedChipId) {
            R.id.chipModeLine -> TypingMode.LINE_BY_LINE
            R.id.chipModePaste -> TypingMode.PASTE_FALLBACK
            else -> TypingMode.CHAR_BY_CHAR
        }
        val repeatCount = binding.etRepeatCount.text?.toString()?.toIntOrNull() ?: 1
        val repeatInterval = binding.etRepeatInterval.text?.toString()?.toLongOrNull() ?: 800L
        val keywords = binding.etSendKeywords.text?.toString().orEmpty()

        return TypingConfig(
            text = binding.etTypingText.text?.toString().orEmpty(),
            mode = mode,
            charDelayMs = binding.sliderCharDelay.value.roundToInt().toLong(),
            jitterMs = binding.sliderJitter.value.roundToInt().toLong(),
            startDelaySec = binding.sliderStartDelay.value.roundToInt(),
            repeatCount = repeatCount,
            repeatIntervalMs = repeatInterval,
            clearBeforeStart = binding.switchClearBefore.isChecked,
            autoClickSend = binding.switchAutoSend.isChecked,
            sendButtonKeywords = keywords
        ).sanitized()
    }

    private fun persistCurrentConfig() {
        if (restoringUi) return
        configStore.saveConfig(collectConfigFromUi())
    }

    private fun bindInteractions() {
        binding.btnOpenAccessibility.setOnClickListener {
            AutoTypingAccessibilityService.openAccessibilitySettings(this)
        }

        binding.btnToggleOverlay.setOnClickListener {
            if (!AutoTypingAccessibilityService.isConnected.value) {
                toast("请先开启「自动打字助手」无障碍服务")
                AutoTypingAccessibilityService.openAccessibilitySettings(this)
                return@setOnClickListener
            }
            persistCurrentConfig()
            if (AutoTypingAccessibilityService.overlayVisible.value) {
                AutoTypingAccessibilityService.hideOverlay()
            } else {
                val shown = AutoTypingAccessibilityService.showOverlay()
                if (!shown) {
                    toast("无法显示悬浮条，请确认无障碍服务处于运行状态")
                }
            }
        }

        binding.btnStartPause.setOnClickListener {
            if (!AutoTypingAccessibilityService.isConnected.value) {
                toast("请先开启无障碍服务")
                AutoTypingAccessibilityService.openAccessibilitySettings(this)
                return@setOnClickListener
            }
            val current = AutoTypingAccessibilityService.typingState.value
            if (current.isActive) {
                AutoTypingAccessibilityService.togglePause()
            } else {
                val cfg = collectConfigFromUi()
                configStore.saveConfig(cfg)
                if (cfg.text.isBlank()) {
                    toast("请先输入要自动打出的文本")
                    return@setOnClickListener
                }
                AutoTypingAccessibilityService.startTyping(cfg)
            }
        }

        binding.btnStop.setOnClickListener {
            AutoTypingAccessibilityService.stopTyping()
        }

        binding.btnClearText.setOnClickListener {
            binding.etTypingText.setText("")
            persistCurrentConfig()
        }

        binding.btnSavePreset.setOnClickListener {
            val text = binding.etTypingText.text?.toString().orEmpty()
            if (text.isBlank()) {
                toast("当前文本为空，无法保存模板")
                return@setOnClickListener
            }
            promptSavePreset(text)
        }

        binding.sliderCharDelay.addOnChangeListener { _, value, _ ->
            binding.tvCharDelayLabel.text = "每步间隔：${value.toInt()} ms"
            persistCurrentConfig()
        }

        binding.sliderJitter.addOnChangeListener { _, value, _ ->
            binding.tvJitterLabel.text = "随机抖动：±${value.toInt()} ms"
            persistCurrentConfig()
        }

        binding.sliderStartDelay.addOnChangeListener { _, value, _ ->
            binding.tvStartDelayLabel.text = "启动倒计时：${value.toInt()} 秒"
            persistCurrentConfig()
        }

        binding.chipGroupMode.setOnCheckedStateChangeListener { _, _ ->
            persistCurrentConfig()
        }
        binding.switchClearBefore.setOnCheckedChangeListener { _, _ ->
            persistCurrentConfig()
        }
        binding.switchAutoSend.setOnCheckedChangeListener { _, _ ->
            persistCurrentConfig()
        }
        binding.etTypingText.doAfterTextChanged { persistCurrentConfig() }
        binding.etRepeatCount.doAfterTextChanged { persistCurrentConfig() }
        binding.etRepeatInterval.doAfterTextChanged { persistCurrentConfig() }
        binding.etSendKeywords.doAfterTextChanged { persistCurrentConfig() }
    }

    private fun promptSavePreset(text: String) {
        val input = EditText(this).apply {
            hint = "例如：日常回复 / 晚安模板"
            setPadding(48, 32, 48, 16)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("保存快捷模板")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text?.toString().orEmpty()
                val updated = configStore.savePreset(name, text)
                renderPresets(updated)
                toast("模板已保存")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderPresets(presets: List<TypingPreset>) {
        binding.chipGroupPresets.removeAllViews()
        if (presets.isEmpty()) {
            val emptyChip = Chip(this).apply {
                text = "暂无模板"
                isEnabled = false
            }
            binding.chipGroupPresets.addView(emptyChip)
            return
        }
        presets.forEach { preset ->
            val chip = Chip(this).apply {
                text = preset.name
                isCloseIconVisible = true
                setOnClickListener {
                    binding.etTypingText.setText(preset.text)
                    persistCurrentConfig()
                    toast("已填入模板：${preset.name}")
                }
                setOnCloseIconClickListener {
                    val remaining = configStore.deletePreset(preset.id)
                    renderPresets(remaining)
                    toast("已删除模板：${preset.name}")
                }
            }
            binding.chipGroupPresets.addView(chip)
        }
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AutoTypingAccessibilityService.isConnected.collect {
                        refreshServiceStatusBanner()
                    }
                }
                launch {
                    AutoTypingAccessibilityService.overlayVisible.collect { visible ->
                        binding.btnToggleOverlay.text = if (visible) "隐藏悬浮条" else "显示悬浮条"
                    }
                }
                launch {
                    AutoTypingAccessibilityService.typingState.collect { st ->
                        renderTypingState(st)
                    }
                }
            }
        }
    }

    private fun refreshServiceStatusBanner() {
        val connected = AutoTypingAccessibilityService.isConnected.value
        val enabled = AutoTypingAccessibilityService.isServiceEnabled(this)
        when {
            connected -> {
                binding.tvServiceStatus.text = "无障碍服务：运行中"
                binding.tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                binding.btnOpenAccessibility.text = "服务设置"
            }

            enabled -> {
                binding.tvServiceStatus.text = "无障碍服务：已授权（等待连接）"
                binding.tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnOpenAccessibility.text = "检查设置"
            }

            else -> {
                binding.tvServiceStatus.text = "无障碍服务：未开启"
                binding.tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnOpenAccessibility.text = "开启无障碍"
            }
        }
    }

    private fun renderTypingState(st: TypingState) {
        binding.tvTypingStatus.text = st.message
        binding.progressTyping.setProgressCompat(st.progressPercent, true)
        binding.btnStartPause.text = when (st.status) {
            TypingStatus.TYPING, TypingStatus.COUNTDOWN -> "暂停"
            TypingStatus.PAUSED -> "继续"
            else -> "开始打字"
        }
        binding.btnStop.isEnabled = st.isActive
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
