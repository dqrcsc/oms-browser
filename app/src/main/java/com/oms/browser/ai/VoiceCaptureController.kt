package com.oms.browser.ai

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Pure-Kotlin 16kHz 16-bit Mono RIFF/WAVE encoder for compact multimodal LLM audio input.
 */
object WavAudioCodec {
    fun encodePcm16MonoToWav(pcmBytes: ByteArray, sampleRate: Int = 16_000): ByteArray {
        val byteRate = sampleRate * 2 // mono * 16-bit (2 bytes)
        val totalDataLen = pcmBytes.size + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
            putInt(totalDataLen)
            put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
            put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
            putInt(16) // Subchunk1Size for PCM
            putShort(1) // AudioFormat = 1 (PCM)
            putShort(1) // NumChannels = 1 (Mono)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // BlockAlign = 2 bytes
            putShort(16) // BitsPerSample = 16
            put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
            putInt(pcmBytes.size)
        }.array()

        return ByteArray(44 + pcmBytes.size).also { out ->
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcmBytes, 0, out, 44, pcmBytes.size)
        }
    }
}

sealed class VoiceCaptureState {
    data object Idle : VoiceCaptureState()
    data class Listening(
        val level: Float,
        val partialTranscript: String = "",
        val elapsedDeciseconds: Int = 0
    ) : VoiceCaptureState()
    data class Processing(val hint: String = "✦ AI 正在识别语音并构造检索式…") : VoiceCaptureState()
    data class Error(val message: String) : VoiceCaptureState()
}

/**
 * Dual-mode voice capture controller:
 * 1. When a live multimodal/Whisper LLM is configured, captures clean 16kHz mono PCM WAV with
 *    automatic silence endpointing (VAD) so mixed Chinese + English jargon (`arXiv`, `KV Cache`, `LoRA`)
 *    is recognized directly by Gemini/Whisper.
 * 2. Otherwise falls back to Android system [SpeechRecognizer] when available on device.
 */
class VoiceCaptureController(
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow<VoiceCaptureState>(VoiceCaptureState.Idle)
    val state: StateFlow<VoiceCaptureState> = _state.asStateFlow()

    private var recordJob: Job? = null
    @Volatile
    private var stopRequested = false
    @Volatile
    private var cancelled = false

    private var speechRecognizer: SpeechRecognizer? = null

    fun startCapture(
        preferRawWavCapture: Boolean,
        onWavCaptured: (ByteArray) -> Unit,
        onSystemTranscriptCaptured: (String) -> Unit
    ) {
        cancel()
        cancelled = false
        stopRequested = false

        if (preferRawWavCapture) {
            startPcmWavCapture(onWavCaptured)
        } else if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
            startSystemSpeechRecognizer(onSystemTranscriptCaptured)
        } else {
            // Fallback to WAV capture so error message clearly guides user if no system ASR exists
            startPcmWavCapture(onWavCaptured)
        }
    }

    fun finishAndSubmit() {
        stopRequested = true
        runCatching { speechRecognizer?.stopListening() }
    }

    fun cancel() {
        cancelled = true
        stopRequested = true
        recordJob?.cancel()
        recordJob = null
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        _state.value = VoiceCaptureState.Idle
    }

    fun markProcessing(hint: String = "✦ AI 正在理解语音并直达检索…") {
        _state.value = VoiceCaptureState.Processing(hint)
    }

    fun markIdle() {
        _state.value = VoiceCaptureState.Idle
    }

    fun markError(message: String) {
        _state.value = VoiceCaptureState.Error(message)
    }

    @SuppressLint("MissingPermission")
    private fun startPcmWavCapture(onWavCaptured: (ByteArray) -> Unit) {
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            _state.value = VoiceCaptureState.Error("当前设备麦克风初始化失败")
            return
        }

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, 6400)
            )
        }.getOrNull()

        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder?.release() }
            _state.value = VoiceCaptureState.Error("无法访问麦克风，请检查录音权限")
            return
        }

        recordJob = scope.launch(Dispatchers.IO) {
            val pcmOut = ByteArrayOutputStream(64_000)
            val shortBuf = ShortArray(1600) // 100ms per frame at 16kHz
            val byteFrame = ByteArray(shortBuf.size * 2)
            var speechDetectedFrames = 0
            var trailingSilenceFrames = 0
            var totalFrames = 0

            try {
                recorder.startRecording()
                _state.value = VoiceCaptureState.Listening(level = 0.08f, elapsedDeciseconds = 0)

                while (isActive && !stopRequested && !cancelled && totalFrames < 200) { // Max 20.0s
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue
                    totalFrames++

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val sample = shortBuf[i].toInt()
                        byteFrame[i * 2] = (sample and 0xFF).toByte()
                        byteFrame[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
                        sumSq += sample.toDouble() * sample.toDouble()
                    }
                    pcmOut.write(byteFrame, 0, read * 2)

                    val rms = sqrt(sumSq / read) / 32768.0
                    val normalizedLevel = (rms * 6.5).toFloat().coerceIn(0.05f, 1.0f)
                    _state.value = VoiceCaptureState.Listening(
                        level = normalizedLevel,
                        elapsedDeciseconds = totalFrames
                    )

                    // Lightweight VAD auto-stop: once >= 500ms of clear speech is followed by 1.4s of silence
                    if (rms > 0.022) {
                        speechDetectedFrames++
                        trailingSilenceFrames = 0
                    } else if (speechDetectedFrames >= 5) {
                        trailingSilenceFrames++
                        if (trailingSilenceFrames >= 14) {
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!cancelled) {
                    _state.value = VoiceCaptureState.Error("录音中断：${t.message ?: "未知错误"}")
                }
                return@launch
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }

            if (cancelled) return@launch
            val rawPcm = pcmOut.toByteArray()
            if (rawPcm.size < 4800) { // < 0.15s
                _state.value = VoiceCaptureState.Error("说话时间太短，请再试一次")
                return@launch
            }
            val wav = WavAudioCodec.encodePcm16MonoToWav(rawPcm, sampleRate)
            _state.value = VoiceCaptureState.Processing()
            scope.launch(Dispatchers.Main) {
                onWavCaptured(wav)
            }
        }
    }

    private fun startSystemSpeechRecognizer(onTranscriptCaptured: (String) -> Unit) {
        scope.launch(Dispatchers.Main) {
            val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            if (sr == null) {
                _state.value = VoiceCaptureState.Error("系统语音服务不可用，请先导入 Gemini Key 使用多模态语音检索")
                return@launch
            }
            speechRecognizer = sr
            var latestPartial = ""
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = VoiceCaptureState.Listening(level = 0.15f)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0.06f, 1f)
                    val cur = _state.value
                    val partial = (cur as? VoiceCaptureState.Listening)?.partialTranscript ?: latestPartial
                    _state.value = VoiceCaptureState.Listening(level = norm, partialTranscript = partial)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    _state.value = VoiceCaptureState.Processing("✦ 正在整理检索指令…")
                }
                override fun onError(error: Int) {
                    if (cancelled) return
                    if (latestPartial.isNotBlank()) {
                        onTranscriptCaptured(latestPartial)
                    } else {
                        _state.value = VoiceCaptureState.Error("系统语音未听清（可配置 Gemini Key 获得更准的中英术语识别）")
                    }
                }
                override fun onResults(results: Bundle?) {
                    if (cancelled) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty().ifBlank { latestPartial }
                    if (text.isBlank()) {
                        _state.value = VoiceCaptureState.Error("未识别到语音内容，请重试")
                    } else {
                        _state.value = VoiceCaptureState.Processing()
                        onTranscriptCaptured(text)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        latestPartial = text
                        val cur = _state.value
                        val lvl = (cur as? VoiceCaptureState.Listening)?.level ?: 0.25f
                        _state.value = VoiceCaptureState.Listening(level = lvl, partialTranscript = text)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            }
            sr.startListening(intent)
        }
    }
}
