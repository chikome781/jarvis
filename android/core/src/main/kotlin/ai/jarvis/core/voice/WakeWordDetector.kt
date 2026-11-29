package ai.jarvis.core.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * "Hey Jarvis" wake-word detector — a faithful Kotlin port of openWakeWord's
 * streaming pipeline (https://github.com/dscripka/openWakeWord, Apache-2.0):
 *
 *   16 kHz int16 audio, in 80 ms chunks (1280 samples)
 *     -> melspectrogram.onnx on the last 1280+480 samples  -> 8 frames x 32 mel
 *        (transformed x/10 + 2, as openWakeWord does)
 *     -> embedding_model.onnx on the last 76 mel frames     -> one 96-d embedding
 *     -> hey_jarvis_v0.1.onnx on the last 16 embeddings    -> score 0..1
 *
 * Pure JVM code against the onnxruntime Java API, so the same class runs in a
 * desktop unit test (onnxruntime JVM) and on the phone (onnxruntime-android).
 * All buffers are pre-allocated; one chunk costs three small model calls.
 */
class WakeWordDetector(
    melModel: ByteArray,
    embeddingModel: ByteArray,
    wakeModel: ByteArray,
    threads: Int = 1,
) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val mel: OrtSession = env.createSession(melModel, opts)
    private val emb: OrtSession = env.createSession(embeddingModel, opts)
    private val wake: OrtSession = env.createSession(wakeModel, opts)
    private val melIn = mel.inputNames.first()
    private val embIn = emb.inputNames.first()
    private val wakeIn = wake.inputNames.first()

    // Raw audio context: the current chunk plus 480 samples of history.
    private val raw = FloatArray(CHUNK + CONTEXT)
    private var rawFilled = 0

    // Mel frames ring (76 x 32), initialised to 1.0 like openWakeWord.
    private val melBuf = Array(MEL_WINDOW) { FloatArray(MEL_BINS) { 1f } }
    private var melCount = 0

    // Embedding ring (16 x 96).
    private val embBuf = Array(EMB_WINDOW) { FloatArray(EMB_DIM) }
    private var embCount = 0

    private val pending = ShortArray(CHUNK)
    private var pendingFill = 0
    private var predictions = 0

    /** Clears all history (call after a detection or after the mic was paused). */
    fun reset() {
        rawFilled = 0
        raw.fill(0f)
        for (r in melBuf) r.fill(1f)
        melCount = 0
        for (r in embBuf) r.fill(0f)
        embCount = 0
        pendingFill = 0
        predictions = 0
    }

    /**
     * Feeds any number of samples. Returns the highest score produced by the
     * complete 80 ms chunks inside them, or -1 if no chunk completed.
     */
    fun accept(samples: ShortArray, offset: Int = 0, length: Int = samples.size): Float {
        var best = -1f
        var i = offset
        val end = offset + length
        while (i < end) {
            val n = minOf(CHUNK - pendingFill, end - i)
            System.arraycopy(samples, i, pending, pendingFill, n)
            pendingFill += n
            i += n
            if (pendingFill == CHUNK) {
                pendingFill = 0
                val s = processChunk(pending)
                if (s > best) best = s
            }
        }
        return best
    }

    /** One 1280-sample chunk -> score (0 during the ~1.3 s warm-up). */
    fun processChunk(chunk: ShortArray): Float {
        require(chunk.size == CHUNK)
        // Shift the 480-sample context to the front, append the new chunk.
        if (rawFilled >= CONTEXT) System.arraycopy(raw, rawFilled - CONTEXT, raw, 0, CONTEXT)
        val ctx = minOf(rawFilled, CONTEXT)
        for (k in 0 until CHUNK) raw[ctx + k] = chunk[k].toFloat()
        rawFilled = ctx + CHUNK

        // 1. melspectrogram on [context + chunk]
        val frames = runMel(raw, rawFilled)
        for (f in frames) pushMel(f)

        // 2. embedding of the newest 76 frames
        // (openWakeWord pre-fills the mel buffer with 1.0, so this is valid
        // from the first chunk; the warm-up below hides the early scores.)
        pushEmb(runEmbedding())

        // 3. wake model on the newest 16 embeddings
        if (embCount < EMB_WINDOW) return 0f
        val score = runWake()
        predictions++
        return if (predictions <= WARMUP_PREDICTIONS) 0f else score
    }

    private fun runMel(audio: FloatArray, n: Int): List<FloatArray> {
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(audio, 0, n), longArrayOf(1, n.toLong()))
        t.use {
            mel.run(mapOf(melIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r[0].value as Array<Array<Array<FloatArray>>> // [time,1,frames,32]
                val frames = out[0][0]
                return frames.map { fr -> FloatArray(MEL_BINS) { b -> fr[b] / 10f + 2f } }
            }
        }
    }

    private fun pushMel(frame: FloatArray) {
        // keep the newest MEL_WINDOW frames, oldest first
        for (k in 0 until MEL_WINDOW - 1) System.arraycopy(melBuf[k + 1], 0, melBuf[k], 0, MEL_BINS)
        System.arraycopy(frame, 0, melBuf[MEL_WINDOW - 1], 0, MEL_BINS)
        melCount++
    }

    private val embInput = FloatArray(MEL_WINDOW * MEL_BINS)
    private fun runEmbedding(): FloatArray {
        for (k in 0 until MEL_WINDOW) System.arraycopy(melBuf[k], 0, embInput, k * MEL_BINS, MEL_BINS)
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(embInput), longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1))
        t.use {
            emb.run(mapOf(embIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r[0].value as Array<Array<Array<FloatArray>>> // [1,1,1,96]
                return out[0][0][0].copyOf()
            }
        }
    }

    private fun pushEmb(e: FloatArray) {
        for (k in 0 until EMB_WINDOW - 1) System.arraycopy(embBuf[k + 1], 0, embBuf[k], 0, EMB_DIM)
        System.arraycopy(e, 0, embBuf[EMB_WINDOW - 1], 0, EMB_DIM)
        embCount++
    }

    private val wakeInput = FloatArray(EMB_WINDOW * EMB_DIM)
    private fun runWake(): Float {
        for (k in 0 until EMB_WINDOW) System.arraycopy(embBuf[k], 0, wakeInput, k * EMB_DIM, EMB_DIM)
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(wakeInput), longArrayOf(1, EMB_WINDOW.toLong(), EMB_DIM.toLong()))
        t.use {
            wake.run(mapOf(wakeIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r[0].value as Array<FloatArray>
                return out[0][0]
            }
        }
    }

    /**
     * v3.1: L2-normalised mean of the newest [n] embeddings — a compact
     * "what the last second sounded like" vector, used by the personal
     * verifier built during "Hey Jarvis" enrollment.
     */
    fun embeddingSummary(n: Int = EMB_WINDOW): FloatArray {
        val k = n.coerceIn(1, EMB_WINDOW)
        val out = FloatArray(EMB_DIM)
        for (r in EMB_WINDOW - k until EMB_WINDOW) for (d in 0 until EMB_DIM) out[d] += embBuf[r][d]
        return WakeProfile.normalize(out)
    }

    override fun close() {
        runCatching { mel.close() }
        runCatching { emb.close() }
        runCatching { wake.close() }
        runCatching { opts.close() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK = 1280
        const val CONTEXT = 480
        const val MEL_BINS = 32
        const val MEL_WINDOW = 76
        const val EMB_DIM = 96
        const val EMB_WINDOW = 16
        const val WARMUP_PREDICTIONS = 5
        const val DEFAULT_THRESHOLD = 0.5f
    }
}

/**
 * Turns a stream of per-chunk scores into discrete "wake" events:
 * the score must reach [threshold] on [patience] consecutive chunks, and
 * after a trigger nothing fires again for [refractoryChunks] (~2 s).
 */
class WakeTrigger(
    var threshold: Float = WakeWordDetector.DEFAULT_THRESHOLD,
    private val patience: Int = 1,
    private val refractoryChunks: Int = 25,
) {
    private var streak = 0
    private var cooldown = 0

    fun reset() { streak = 0; cooldown = 0 }

    fun offer(score: Float): Boolean {
        if (score < 0f) return false
        if (cooldown > 0) { cooldown--; return false }
        streak = if (score >= threshold) streak + 1 else 0
        if (streak >= patience) {
            streak = 0
            cooldown = refractoryChunks
            return true
        }
        return false
    }
}
