package digital.maistempo.olharfala

import android.content.Context
import android.content.SharedPreferences

enum class Method { BLINK, WINK, HEAD, BROW, MOUTH, TOUCH }

/** Ajustes compartilhados entre a tela e o controle do celular. */
object Controls {
    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("olharfala", Context.MODE_PRIVATE)

    fun method(p: SharedPreferences): Method =
        try { Method.valueOf(p.getString("method", "BLINK")!!) } catch (e: Exception) { Method.BLINK }

    fun hold(p: SharedPreferences, m: Method): Long = p.getLong("hold_$m", when (m) {
        Method.BLINK -> 500L; Method.WINK -> 250L; Method.HEAD -> 300L
        Method.BROW -> 350L; Method.MOUTH -> 350L; Method.TOUCH -> 0L
    })

    fun rightEye(p: SharedPreferences) = if (p.getString("rightEye", "EYE_B") == "EYE_A") Raw.EYE_A else Raw.EYE_B
    fun headRight(p: SharedPreferences) = if (p.getString("headRight", "HEAD_NEG") == "HEAD_POS") Raw.HEAD_POS else Raw.HEAD_NEG

    /** Aplica os limites de cada olho medidos na calibração. */
    fun applyEyeThresholds(p: SharedPreferences, g: Gestures) {
        val a = p.getFloat("thrA", -1f); val b = p.getFloat("thrB", -1f)
        g.thrA = if (a > 0f) a else null
        g.thrB = if (b > 0f) b else null
    }

    /** O que um movimento significa no jeito escolhido: SEL (escolher), NEXT (pular), BACK (voltar). */
    fun action(p: SharedPreferences, raw: Raw, dur: Long): String? {
        val m = method(p)
        val hold = hold(p, m)
        val re = rightEye(p); val le = if (re == Raw.EYE_A) Raw.EYE_B else Raw.EYE_A
        val hr = headRight(p); val hl = if (hr == Raw.HEAD_POS) Raw.HEAD_NEG else Raw.HEAD_POS
        return when (m) {
            Method.TOUCH -> null
            Method.BLINK -> if (raw == Raw.BOTH && dur in hold..3000) "SEL" else null
            Method.BROW -> if (raw == Raw.BROW && dur >= hold) "SEL" else null
            Method.MOUTH -> if (raw == Raw.MOUTH && dur >= hold) "SEL" else null
            Method.WINK -> when {
                raw == re && dur in hold..3000 -> "SEL"
                raw == le && dur in 1200..4000 -> "BACK"
                raw == le && dur >= hold -> "NEXT"
                else -> null
            }
            Method.HEAD -> when {
                raw == hr && dur >= hold -> "SEL"
                raw == hl && dur >= 1200 -> "BACK"
                raw == hl && dur >= hold -> "NEXT"
                else -> null
            }
        }
    }
}
