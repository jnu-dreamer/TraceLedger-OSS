package com.traceledger.app.capture.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * 零第三方依赖 Android 原生语音识别控制器：
 * - 实时通过 `onRmsChanged` 将麦克风分贝归一化为 0f..1f 声波能量，60fps 驱动 `VoiceParticleRingOrb`；
 * - 实时回调部分转写文本与最终提问文本；
 * - 若机型缺少系统语音识别服务，返回 false 由 UI 优雅降级为语音演示 + 快捷语音指令，永不崩溃。
 */
class VoiceSpeechController(
    private val context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onAudioLevel: (Float) -> Unit,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private var recognizer: SpeechRecognizer? = null

    fun isServiceAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening(): Boolean {
        if (!isServiceAvailable()) {
            onStatusMessage("系统未启用语音识别引擎，已切为粒子声波交互演示")
            return false
        }
        stopListening()
        return runCatching {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    onListeningChanged(true)
                    onStatusMessage("正在聆听 · 实测声波驱动粒子环")
                }

                override fun onBeginningOfSpeech() {
                    onStatusMessage("识别语音中…")
                }

                override fun onRmsChanged(rmsdB: Float) {
                    // Android SpeechRecognizer rmsdB 通常在 -2..10 dB 之间，归一化到 0f..1f
                    val normalized = ((rmsdB + 2f) / 11f).coerceIn(0f, 1f)
                    onAudioLevel(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    onAudioLevel(0f)
                    onStatusMessage("语音结束，正在整理提问…")
                }

                override fun onError(error: Int) {
                    onListeningChanged(false)
                    onAudioLevel(0f)
                    val tip = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "未听清内容，请点麦克风重试"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到说话声"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "请先授予麦克风权限"
                        else -> "语音通道暂不可用（码 $error），可直接点选下方快捷语音"
                    }
                    onStatusMessage(tip)
                }

                override fun onResults(results: Bundle?) {
                    onListeningChanged(false)
                    onAudioLevel(0f)
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    if (text.isNotEmpty()) {
                        onStatusMessage("已语音转写 · 经本地 L1 脱敏分析")
                        onFinalText(text)
                    } else {
                        onStatusMessage("未识别到有效问题，请重试")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    if (text.isNotEmpty()) {
                        onPartialText(text)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer = sr
            sr.startListening(intent)
            true
        }.getOrElse {
            onListeningChanged(false)
            onStatusMessage("语音引擎启动受限，可直接点选下方快捷语音指令")
            false
        }
    }

    fun stopListening() {
        runCatching {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
        onListeningChanged(false)
        onAudioLevel(0f)
    }
}
