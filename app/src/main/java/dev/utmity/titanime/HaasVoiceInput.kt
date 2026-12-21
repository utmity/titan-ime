package dev.utmity.titanime

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Local Haas speech input: record 16kHz mono PCM16, then transcribe in one
 * batch on stop. Mirrors [VoiceInput]'s session shape (start/status/result,
 * cancel invalidates late callbacks) so the service can swap engines without
 * touching the existing startup path. Recording runs on its own thread and
 * transcription on a single-thread executor; all callbacks are delivered on
 * the main thread. The model is loaded lazily on first use and kept resident
 * for the process lifetime.
 */
internal class HaasVoiceInput(private val context: Context) {
    private val gate = VoiceSessionGate()
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile private var recording = false
    @Volatile private var transcribing = false
    private var recordThread: Thread? = null
    private var samples = ShortArray(0)
    private var sampleCount = 0

    val active get() = recording || transcribing

    /** True when the native engine is packaged and a verified model exists. */
    fun ready(): Boolean =
        HaasNative.available && HaasModelPolicy.installed(context.filesDir) != null

    // Caller (TitanImeService) checks RECORD_AUDIO before starting; lint
    // cannot see across that boundary.
    @SuppressLint("MissingPermission")
    fun start(status: (String) -> Unit, result: (String) -> Unit) {
        cancel()
        val installed = HaasModelPolicy.installed(context.filesDir)
        if (!HaasNative.available || installed == null) {
            status("Haasモデルが未取得です。設定から取り込んでください")
            return
        }
        val token = gate.token()
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            status("マイクを開けません")
            return
        }
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE * 2),
            )
        } catch (_: SecurityException) {
            status("マイク権限がありません")
            return
        } catch (_: IllegalArgumentException) {
            status("マイクを開けません")
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            status("マイクを開けません")
            return
        }
        samples = ShortArray(SAMPLE_RATE * INITIAL_SECONDS)
        sampleCount = 0
        recording = true
        status("聞き取り中…（もう一度押すと認識）")
        // Warm the model up while the user speaks so stop-to-text stays short.
        executor.execute { ensureModelLoaded(installed.second.path) }
        recordThread = Thread {
            val chunk = ShortArray(SAMPLE_RATE / 10)
            try {
                recorder.startRecording()
                while (recording) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read <= 0) break
                    val full = synchronized(this) {
                        if (sampleCount + read > samples.size &&
                            samples.size >= SAMPLE_RATE * MAX_SECONDS
                        ) {
                            true
                        } else {
                            if (sampleCount + read > samples.size) {
                                samples = samples.copyOf(
                                    minOf(samples.size * 2, SAMPLE_RATE * MAX_SECONDS),
                                )
                            }
                            chunk.copyInto(samples, sampleCount, 0, read)
                            sampleCount += read
                            false
                        }
                    }
                    if (full) {
                        recording = false
                        main.post { if (gate.accepts(token)) stop(status, result) }
                        break
                    }
                }
            } catch (_: Exception) {
                // Fall through to release; stop()/cancel() decides the outcome.
            } finally {
                try { recorder.stop() } catch (_: IllegalStateException) {}
                recorder.release()
            }
        }.apply { name = "haas-record"; start() }
    }

    /** Ends recording and transcribes what was captured. */
    fun stop(status: (String) -> Unit, result: (String) -> Unit) {
        if (!recording) return
        recording = false
        val token = gate.token()
        val captured = synchronized(this) { samples.copyOf(sampleCount) }
        if (captured.size < SAMPLE_RATE / 4) {
            status("音声が短すぎます")
            return
        }
        transcribing = true
        status("認識中…")
        val modelPath = HaasModelPolicy.installed(context.filesDir)?.second?.path
        executor.execute {
            val text = try {
                if (modelPath == null || !ensureModelLoaded(modelPath)) null
                else transcribeSegments(captured)
            } catch (_: Exception) {
                null
            }
            main.post {
                transcribing = false
                if (!gate.consume(token)) return@post
                if (!text.isNullOrBlank()) result(text) else status("認識結果がありません")
            }
        }
    }

    /**
     * Transcribes the capture the way the standalone Haas Voice app does:
     * silence-trimmed, pause-split segments (see [HaasSegmentPolicy])
     * instead of the raw recording, joined in order. Segment texts are
     * trimmed and concatenated without a separator, matching how the
     * standalone app commits successive segments.
     */
    private fun transcribeSegments(captured: ShortArray): String? {
        val segments = HaasSegmentPolicy.segments(captured)
        if (segments.isEmpty()) return null
        val parts = segments.mapNotNull { segment ->
            JSONObject(HaasNative.nativeTranscribePcm16(segment))
                .takeIf { it.optBoolean("ok") }?.optString("text")?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
        return parts.joinToString("").takeIf { it.isNotEmpty() }
    }

    fun cancel() {
        gate.invalidate()
        recording = false
        transcribing = false
    }

    @Volatile private var loadedPath: String? = null

    private fun ensureModelLoaded(path: String): Boolean {
        if (loadedPath == path) return true
        return try {
            val reply = JSONObject(HaasNative.nativeLoadModel(path, THREADS))
            if (reply.optBoolean("ok")) {
                loadedPath = path
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val INITIAL_SECONDS = 30
        const val MAX_SECONDS = 120
        const val THREADS = 6
    }
}
