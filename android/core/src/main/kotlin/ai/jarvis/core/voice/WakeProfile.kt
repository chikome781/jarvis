package ai.jarvis.core.voice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v3.1 — a personal "Hey Jarvis" profile, like the "Hey Google" voice match
 * setup: the user says the phrase ~5 times, and for each take we keep
 *   - the best openWakeWord score it reached (how well the generic model
 *     hears HIS accent), and
 *   - the embedding summary at that moment (what HIS "Hey Jarvis" sounds like).
 *
 * At run time a wake needs BOTH a score above the personal score threshold
 * (lower than the generic 0.5 when his accent scores lower) AND an embedding
 * close to one of his takes, or a very confident generic score.
 *
 * Honest limits: openWakeWord's embeddings are not a speaker-ID model, so the
 * similarity gate is a light filter (it rejects clearly different sounds such
 * as unrelated Persian sentences, measured ~0.89–0.94 vs ≥0.97 for his takes
 * on test clips); it cannot tell his voice from another person saying the
 * same phrase. The main gain is the accent-calibrated score threshold.
 */
class WakeProfile(
    val templates: List<FloatArray>,
    val scoreThreshold: Float,
    val simThreshold: Float,
) {
    /** Highest cosine similarity of [summary] to any enrolled take. */
    fun similarity(summary: FloatArray): Float = templates.maxOfOrNull { cosine(it, summary) } ?: 0f

    /** The personal decision for one chunk. */
    fun accepts(score: Float, summary: () -> FloatArray, strongScore: Float = 0.8f): Boolean {
        if (score < scoreThreshold && score < strongScore) return false
        val sim = similarity(summary())
        if (score >= scoreThreshold && sim >= simThreshold) return true
        return score >= strongScore && sim >= simThreshold - 0.15f
    }

    fun serialize(): String = buildString {
        append("v1;").append(scoreThreshold).append(';').append(simThreshold)
        for (t in templates) { append(';'); append(t.joinToString(",") { "%.5f".format(java.util.Locale.ROOT, it) }) }
    }

    companion object {
        const val MIN_TAKES = 3

        fun parse(s: String?): WakeProfile? = runCatching {
            if (s.isNullOrBlank()) return null
            val p = s.split(';')
            require(p[0] == "v1")
            val temps = p.drop(3).map { row -> row.split(',').map { it.toFloat() }.toFloatArray() }
            require(temps.isNotEmpty() && temps.all { it.size == WakeWordDetector.EMB_DIM })
            WakeProfile(temps, p[1].toFloat(), p[2].toFloat())
        }.getOrNull()

        fun normalize(v: FloatArray): FloatArray {
            var n = 0.0
            for (x in v) n += x * x
            val d = sqrt(n).toFloat().takeIf { it > 1e-6f } ?: return v
            for (i in v.indices) v[i] /= d
            return v
        }

        fun cosine(a: FloatArray, b: FloatArray): Float {
            var dot = 0.0; var na = 0.0; var nb = 0.0
            for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
            if (na == 0.0 || nb == 0.0) return 0f
            return (dot / (sqrt(na) * sqrt(nb))).toFloat()
        }

        /**
         * Builds the profile from enrollment takes. [baseThreshold] is the
         * sensitivity from Settings (the personal threshold never goes above it).
         */
        fun build(takes: List<Take>, baseThreshold: Float = WakeWordDetector.DEFAULT_THRESHOLD): WakeProfile {
            require(takes.size >= MIN_TAKES) { "need at least $MIN_TAKES takes" }
            // His weakest take sets the bar: a wake may score as low as ~35 % of
            // it (never above the generic threshold). The embedding check below
            // is what keeps that lower bar from waking on other words.
            val weakest = takes.minOf { it.bestScore }
            val scoreThr = (weakest * 0.35f).coerceIn(minOf(0.15f, baseThreshold), baseThreshold)
            // How consistent are his takes with each other? Accept anything
            // about as close to one take as the takes are to each other.
            val sims = takes.indices.map { i ->
                takes.indices.filter { it != i }.maxOf { j -> cosine(takes[i].summary, takes[j].summary) }
            }
            val simThr = (sims.minOrNull()!! - 0.04f).coerceIn(0.85f, 0.97f)
            return WakeProfile(takes.map { it.summary }, scoreThr, simThr)
        }

        /**
         * Runs one recorded take through a fresh detector and returns the best
         * score and the embedding summary at that moment (or, if the generic
         * model never fired on it, at the end of the loudest stretch).
         */
        fun analyzeTake(detector: WakeWordDetector, pcm: ShortArray, length: Int = pcm.size): Take? {
            detector.reset()
            // Lead in with ~1.4 s of silence so the warm-up period passes before the phrase.
            val lead = ShortArray(WakeWordDetector.CHUNK * 18)
            detector.accept(lead)
            val all = ShortArray(length + WakeWordDetector.CHUNK * 6)
            System.arraycopy(pcm, 0, all, 0, length)
            var best = -1f
            var bestSummary: FloatArray? = null
            val summaries = ArrayList<FloatArray>()
            var lastVoiced = -1
            var voicedChunks = 0
            var i = 0
            val chunk = ShortArray(WakeWordDetector.CHUNK)
            while (i + WakeWordDetector.CHUNK <= all.size) {
                System.arraycopy(all, i, chunk, 0, WakeWordDetector.CHUNK)
                val s = detector.processChunk(chunk)
                val sum = detector.embeddingSummary()
                summaries += sum
                if (Endpointer.rms(chunk) > 300) { voicedChunks++; lastVoiced = summaries.size - 1 }
                if (s > best) { best = s; bestSummary = sum }
                i += WakeWordDetector.CHUNK
            }
            if (voicedChunks < 3) return null // nothing was said
            // If the generic model never fired on his take, use the moment
            // just after the phrase ended (the window then covers all of it).
            val summary = if (best >= 0.05f) bestSummary else summaries[minOf(lastVoiced + 2, summaries.size - 1)]
            return summary?.let { Take(max(best, 0f), it) }
        }
    }

    class Take(val bestScore: Float, val summary: FloatArray)
}

/** Adds the personal profile on top of [WakeTrigger]'s debounce. */
fun WakeTrigger.offerPersonal(score: Float, profile: WakeProfile?, summary: () -> FloatArray): Boolean {
    if (profile == null) return offer(score)
    if (score < 0f) return false
    val accepted = profile.accepts(score, summary)
    // Feed the trigger a score that is above/below its own threshold according
    // to the personal decision, so patience and cooldown still apply.
    return offer(if (accepted) max(threshold, 1f) else min(score, threshold - 0.001f))
}
