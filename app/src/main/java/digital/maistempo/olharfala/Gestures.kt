package digital.maistempo.olharfala

/** Movimentos "crus" percebidos pela câmera (sem saber ainda qual é o lado da pessoa). */
enum class Raw { BOTH, EYE_A, EYE_B, HEAD_POS, HEAD_NEG, BROW, MOUTH }

/**
 * Transforma os sinais da câmera em eventos: um evento sai quando o movimento TERMINA,
 * com a duração (assim, fechar os olhos para descansar não vira escolha sem querer).
 */
class Gestures(private val onEvent: (Raw, Long) -> Unit) {
    private var eyeBase = 0.2f
    private var browBase = 0.1f
    private var jawBase = 0.05f
    private var yawBase = Float.NaN
    var yawThr = 0.12f
    /** Limites próprios de cada olho, medidos na calibração (null = automático). */
    var thrA: Float? = null
    var thrB: Float? = null

    private var eyeState: Raw? = null
    private var eyeStart = 0L
    private var headState: Raw? = null
    private var headStart = 0L
    private var browStart = 0L
    private var mouthStart = 0L

    /** Movimento em andamento (para a barrinha de progresso). */
    fun active(now: Long): Pair<Raw, Long>? {
        eyeState?.let { return Pair(it, now - eyeStart) }
        headState?.let { return Pair(it, now - headStart) }
        if (browStart != 0L) return Pair(Raw.BROW, now - browStart)
        if (mouthStart != 0L) return Pair(Raw.MOUTH, now - mouthStart)
        return null
    }

    fun eyesClosedFor(now: Long): Long = if (eyeState == Raw.BOTH) now - eyeStart else 0L

    fun reset() {
        eyeState = null; headState = null; browStart = 0L; mouthStart = 0L
    }

    private fun end(t: Raw?, start: Long, now: Long) {
        if (t != null && start != 0L) {
            val d = now - start
            if (d >= 150) onEvent(t, d)
        }
    }

    fun update(s: Signals, now: Long) {
        if (!s.face) { reset(); return }

        // ---- olhos ----
        val auto = (eyeBase + 0.3f).coerceIn(0.45f, 0.75f)
        val tA = thrA ?: auto
        val tB = thrB ?: auto
        val a = s.eyeA
        val b = s.eyeB
        val closedA = a > tA
        val closedB = b > tB
        val eye: Raw? = when {
            closedA && closedB -> Raw.BOTH
            closedA && b < tB * 0.85f -> Raw.EYE_A
            closedB && a < tA * 0.85f -> Raw.EYE_B
            else -> null
        }
        if (eye != eyeState) {
            end(eyeState, eyeStart, now)
            eyeState = eye
            eyeStart = if (eye != null) now else 0L
        }
        if (eye == null) eyeBase = eyeBase * 0.97f + ((a + b) / 2f) * 0.03f

        // ---- cabeça ----
        if (yawBase.isNaN()) yawBase = s.yaw
        val d = s.yaw - yawBase
        val head: Raw? = when {
            d > yawThr -> Raw.HEAD_POS
            d < -yawThr -> Raw.HEAD_NEG
            else -> null
        }
        if (head != headState) {
            end(headState, headStart, now)
            headState = head
            headStart = if (head != null) now else 0L
        }
        if (kotlin.math.abs(d) < 0.06f) yawBase = yawBase * 0.97f + s.yaw * 0.03f

        // ---- sobrancelhas ----
        val thrB = (browBase + 0.25f).coerceIn(0.3f, 0.85f)
        if (s.brow > thrB) {
            if (browStart == 0L) browStart = now
        } else {
            end(Raw.BROW, browStart, now)
            browStart = 0L
            browBase = browBase * 0.97f + s.brow * 0.03f
        }

        // ---- boca ----
        val thrM = (jawBase + 0.25f).coerceIn(0.25f, 0.85f)
        if (s.jaw > thrM) {
            if (mouthStart == 0L) mouthStart = now
        } else {
            end(Raw.MOUTH, mouthStart, now)
            mouthStart = 0L
            jawBase = jawBase * 0.97f + s.jaw * 0.03f
        }
    }
}
