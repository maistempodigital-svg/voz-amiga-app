package digital.maistempo.olharfala

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Token(val value: String, val show: String, val weight: Double)

class MainActivity : AppCompatActivity() {

    // ---------- teclado ----------
    private val allTokens: List<Token> = listOf(
        Token(" ", "␣espaço", 17.0),
        Token("A", "A", 14.6), Token("E", "E", 12.6), Token("O", "O", 10.7),
        Token("S", "S", 7.8), Token("R", "R", 6.5), Token("I", "I", 6.2),
        Token("N", "N", 5.0), Token("D", "D", 5.0), Token("M", "M", 4.7),
        Token("U", "U", 4.6), Token("T", "T", 4.3), Token("C", "C", 3.9),
        Token("#APAGAR", "⌫apagar", 3.5),
        Token("L", "L", 2.8), Token("P", "P", 2.5),
        Token("#FALAR", "🔊falar", 2.2),
        Token("V", "V", 1.7), Token("G", "G", 1.3), Token("H", "H", 1.3),
        Token("Q", "Q", 1.2), Token("B", "B", 1.0), Token("F", "F", 1.0),
        Token("Ç", "Ç", 0.5), Token("Z", "Z", 0.5), Token("J", "J", 0.4),
        Token("Ã", "Ã", 0.4), Token("X", "X", 0.2),
        Token("#LIMPAR", "🗑limpar", 0.15),
        Token("K", "K", 0.05), Token("W", "W", 0.04), Token("Y", "Y", 0.04)
    ).sortedByDescending { it.weight }

    private var current: List<Token> = allTokens
    private var leftGroup: List<Token> = emptyList()
    private var rightGroup: List<Token> = emptyList()
    private val typed = StringBuilder()

    // ---------- olhar ----------
    // Dois sinais: 0 = posição da íris dentro do olho, 1 = "blendshapes" do MediaPipe.
    // Na calibração o app mede os dois e fica com o que separa melhor esquerda e direita.
    private enum class Phase { CAL_CENTER, CAL_LEFT, CAL_RIGHT, TYPING }

    private val nSig = 2
    private var phase = Phase.CAL_CENTER
    private var phaseStart = 0L
    private var phaseSeen = 0L          // tempo com rosto visível nesta etapa
    private var lastFrame = 0L
    private val calSamples = Array(3) { ArrayList<FloatArray>() }
    private val smooth = FloatArray(nSig) { Float.NaN }

    private var sig = 0
    private var cCenter = 0f
    private var cLeft = 0f
    private var cRight = 0f

    private var sensitivity = 0.5f
    private val dwellMs = 800L
    private val longBlinkMs = 1200L
    private val phaseMs = 3500L

    private var armed = false
    private var centerSince = 0L
    private var dwellDir = 0
    private var dwellStart = 0L
    private var blinkStart = 0L
    private var blinkFired = false
    private var lastFace = 0L

    // ---------- peças ----------
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var typedView: TextView
    private lateinit var dirView: TextView
    private lateinit var sensView: TextView
    private lateinit var bar: GazeBar
    private lateinit var leftPanel: PanelView
    private lateinit var rightPanel: PanelView

    private val main = Handler(Looper.getMainLooper())
    private lateinit var executor: ExecutorService
    private var landmarker: FaceLandmarker? = null
    private var lastTs = 0L
    private var tts: TextToSpeech? = null
    private var tone: ToneGenerator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        executor = Executors.newSingleThreadExecutor()
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) tts?.language = Locale("pt", "BR")
        }
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (e: Exception) { null }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) start()
        else status.text = "Preciso da câmera para ver seus olhos. Feche e abra o app e toque em Permitir."
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    // Tela deitada: grupo da ESQUERDA | meio (texto, câmera, botões) | grupo da DIREITA
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0B1220"))
            setPadding(4.dp(), 4.dp(), 4.dp(), 4.dp())
        }

        leftPanel = PanelView(this).apply { setOnClickListener { if (phase == Phase.TYPING) choose(-1) } }
        rightPanel = PanelView(this).apply { setOnClickListener { if (phase == Phase.TYPING) choose(1) } }

        val scroll = ScrollView(this)
        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(6.dp(), 0, 6.dp(), 0)
        }
        scroll.addView(mid)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        top.addView(preview, LinearLayout.LayoutParams(96.dp(), 72.dp()))
        status = TextView(this).apply {
            text = "Abrindo a câmera…"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(8.dp(), 0, 0, 0)
        }
        top.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mid.addView(top)

        typedView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp())
            minHeight = 52.dp()
            hint = "Sua frase aparece aqui"
            setHintTextColor(Color.parseColor("#6B7280"))
        }
        mid.addView(typedView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 6.dp()
        })

        dirView = TextView(this).apply {
            text = "—"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        mid.addView(dirView)

        bar = GazeBar(this)
        mid.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 34.dp()))

        mid.addView(TextView(this).apply {
            text = "Olhe para o lado e segure • Feche os olhos 1 s = voltar"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        })

        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { action() }
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(btn("Calibrar") { startCalibration() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row1.addView(btn("Voltar") { goBack() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row1.addView(btn("Falar") { speakTyped() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mid.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sensView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        row2.addView(btn("− fácil") { changeSens(-0.1f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row2.addView(sensView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        row2.addView(btn("+ firme") { changeSens(0.1f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mid.addView(row2)
        updateSensText()

        root.addView(leftPanel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f))
        root.addView(rightPanel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        setContentView(root)
    }

    private fun changeSens(d: Float) {
        sensitivity = (sensitivity + d).coerceIn(0.2f, 0.9f)
        bar.threshold = sensitivity
        bar.invalidate()
        updateSensText()
    }

    private fun updateSensText() {
        sensView.text = "Olhar até: ${(sensitivity * 100).toInt()}%"
    }

    // ---------- câmera + MediaPipe ----------
    private fun start() {
        executor.execute {
            try {
                val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(
                        BaseOptions.builder()
                            .setModelAssetPath("face_landmarker.task")
                            .setDelegate(Delegate.CPU)
                            .build()
                    )
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumFaces(1)
                    .setOutputFaceBlendshapes(true)
                    .setMinFaceDetectionConfidence(0.4f)
                    .setMinFacePresenceConfidence(0.4f)
                    .setMinTrackingConfidence(0.4f)
                    .build()
                landmarker = FaceLandmarker.createFromOptions(this, opts)
                main.post { startCamera(); startCalibration() }
            } catch (e: Exception) {
                main.post { status.text = "Erro ao carregar o leitor de olhos: ${e.message}" }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(960, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                try {
                    val bmp = proxy.toBitmap()
                    val rot = proxy.imageInfo.rotationDegrees
                    val up = if (rot != 0) {
                        val m = Matrix().apply { postRotate(rot.toFloat()) }
                        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                    } else bmp
                    var ts = SystemClock.uptimeMillis()
                    if (ts <= lastTs) ts = lastTs + 1
                    lastTs = ts
                    val res = landmarker?.detectForVideo(BitmapImageBuilder(up).build(), ts)
                    val lms = res?.faceLandmarks()
                    val bs = res?.faceBlendshapes()
                    if (lms != null && lms.isNotEmpty() && lms[0].size >= 478) {
                        val p = lms[0]
                        // íris dentro do olho: 0 = num canto, 1 = no outro (nos dois olhos, mesma direção na imagem)
                        fun ratio(a: Int, b: Int, iris: Int): Float {
                            val x1 = min(p[a].x(), p[b].x())
                            val x2 = max(p[a].x(), p[b].x())
                            val w = x2 - x1
                            return if (w < 1e-4f) 0.5f else (p[iris].x() - x1) / w
                        }
                        val irisSig = (ratio(33, 133, 468) + ratio(362, 263, 473)) / 2f - 0.5f
                        var blendSig = 0f
                        var blink = 0f
                        if (bs != null && bs.isPresent && bs.get().isNotEmpty()) {
                            val m = HashMap<String, Float>()
                            for (cat in bs.get()[0]) m[cat.categoryName()] = cat.score()
                            val toA = (m["eyeLookOutLeft"] ?: 0f) + (m["eyeLookInRight"] ?: 0f)
                            val toB = (m["eyeLookInLeft"] ?: 0f) + (m["eyeLookOutRight"] ?: 0f)
                            blendSig = (toA - toB) / 2f
                            blink = ((m["eyeBlinkLeft"] ?: 0f) + (m["eyeBlinkRight"] ?: 0f)) / 2f
                        }
                        val s = floatArrayOf(irisSig, blendSig)
                        main.post { onGaze(s, blink) }
                    } else {
                        main.post { onNoFace() }
                    }
                } catch (e: Exception) {
                    // ignora quadro com problema
                } finally {
                    proxy.close()
                }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, prev, analysis)
            } catch (e: Exception) {
                status.text = "Não consegui abrir a câmera da frente: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- calibração ----------
    private fun startCalibration() {
        phase = Phase.CAL_CENTER
        resetPhase()
        for (l in calSamples) l.clear()
        for (i in 0 until nSig) smooth[i] = Float.NaN
        current = allTokens
        refreshCalibrationUi()
    }

    private fun resetPhase() {
        phaseStart = SystemClock.uptimeMillis()
        phaseSeen = 0L
        lastFrame = 0L
    }

    private fun refreshCalibrationUi() {
        leftPanel.progress = 0f
        rightPanel.progress = 0f
        bar.active = false
        when (phase) {
            Phase.CAL_CENTER -> {
                status.text = "Calibrando 1/3: olhe para o MEIO da tela. Não mexa a cabeça."
                leftPanel.text = ""; rightPanel.text = ""
                leftPanel.highlight = false; rightPanel.highlight = false
                leftPanel.dim = true; rightPanel.dim = true
                dirView.text = "● OLHE AQUI ●"
                dirView.setTextColor(Color.parseColor("#F59E0B"))
            }
            Phase.CAL_LEFT -> {
                status.text = "Calibrando 2/3: olhe para o canto ESQUERDO (só os olhos)."
                leftPanel.text = "← OLHE AQUI"; rightPanel.text = ""
                leftPanel.highlight = true; rightPanel.highlight = false
                leftPanel.dim = false; rightPanel.dim = true
                dirView.text = ""
            }
            Phase.CAL_RIGHT -> {
                status.text = "Calibrando 3/3: olhe para o canto DIREITO (só os olhos)."
                leftPanel.text = ""; rightPanel.text = "OLHE AQUI →"
                leftPanel.highlight = false; rightPanel.highlight = true
                leftPanel.dim = true; rightPanel.dim = false
                dirView.text = ""
            }
            Phase.TYPING -> {}
        }
    }

    private fun onNoFace() {
        val now = SystemClock.uptimeMillis()
        lastFrame = 0L
        if (now - lastFace > 600) {
            status.text = "Não estou vendo seu rosto. Celular deitado e parado, uns 40 cm do rosto, com luz de frente."
            bar.active = false
            dirView.text = "rosto não encontrado"
            dirView.setTextColor(Color.parseColor("#EF4444"))
            leftPanel.progress = 0f; rightPanel.progress = 0f
            dwellDir = 0
        }
    }

    private fun onGaze(raw: FloatArray, blink: Float) {
        val now = SystemClock.uptimeMillis()
        val wasLost = now - lastFace > 600
        lastFace = now
        for (i in 0 until nSig) {
            smooth[i] = if (smooth[i].isNaN()) raw[i] else smooth[i] + 0.4f * (raw[i] - smooth[i])
        }

        if (phase != Phase.TYPING) {
            if (wasLost) refreshCalibrationUi()
            // só conta o tempo em que o rosto está sendo visto
            if (lastFrame != 0L) phaseSeen += (now - lastFrame).coerceAtMost(200)
            lastFrame = now
            val idx = phase.ordinal
            if (phaseSeen > 1200 && blink < 0.55f) calSamples[idx].add(smooth.copyOf())
            val prog = (phaseSeen.toFloat() / phaseMs).coerceIn(0f, 1f)
            when (phase) {
                Phase.CAL_LEFT -> leftPanel.progress = prog
                Phase.CAL_RIGHT -> rightPanel.progress = prog
                else -> { leftPanel.progress = prog; rightPanel.progress = prog }
            }
            if (phaseSeen >= phaseMs) {
                if (calSamples[idx].size < 6) { calSamples[idx].clear(); resetPhase(); return }
                when (phase) {
                    Phase.CAL_CENTER -> phase = Phase.CAL_LEFT
                    Phase.CAL_LEFT -> phase = Phase.CAL_RIGHT
                    Phase.CAL_RIGHT -> { finishCalibration(); return }
                    else -> {}
                }
                resetPhase()
                beep()
                refreshCalibrationUi()
            }
            return
        }

        // ---- digitando ----
        val h = smooth[sig]
        val pl = (h - cCenter) / (cLeft - cCenter)
        val pr = (h - cCenter) / (cRight - cCenter)
        bar.value = if (pr > pl) pr.coerceAtMost(1.3f) else -pl.coerceAtMost(1.3f)
        if (wasLost) status.text = "Olhe para o lado do grupo que tem a sua letra."

        val blinking = blink > 0.6f
        if (blinking) {
            if (blinkStart == 0L) blinkStart = now
            if (!blinkFired && now - blinkStart >= longBlinkMs) {
                blinkFired = true
                goBack()
            }
            setProgress(0, 0f)
            dwellDir = 0
            armed = false
            centerSince = 0L
            dirView.text = "olhos fechados"
            dirView.setTextColor(Color.parseColor("#9CA3AF"))
            return
        } else {
            blinkStart = 0L
            blinkFired = false
        }

        val dir = when {
            pl > sensitivity -> -1
            pr > sensitivity -> 1
            else -> 0
        }
        dirView.text = when (dir) { -1 -> "← ESQUERDA"; 1 -> "DIREITA →"; else -> "● centro" }
        dirView.setTextColor(if (dir == 0) Color.parseColor("#9CA3AF") else Color.parseColor("#22C55E"))
        bar.active = dir != 0 && armed

        if (!armed) {
            if (dir == 0) {
                if (centerSince == 0L) centerSince = now
                if (now - centerSince > 200) armed = true
            } else centerSince = 0L
            setProgress(0, 0f)
            return
        }

        if (dir == 0) {
            dwellDir = 0
            setProgress(0, 0f)
            return
        }
        if (dir != dwellDir) {
            dwellDir = dir
            dwellStart = now
        }
        val p = (now - dwellStart).toFloat() / dwellMs
        setProgress(dir, p)
        if (p >= 1f) {
            armed = false
            centerSince = 0L
            dwellDir = 0
            choose(dir)
        }
    }

    private fun stats(list: List<FloatArray>, s: Int): Pair<Float, Float> {
        val m = list.map { it[s] }.average().toFloat()
        val v = list.map { (it[s] - m) * (it[s] - m) }.average().toFloat()
        return Pair(m, sqrt(v))
    }

    private fun finishCalibration() {
        var best = -1
        var bestScore = 0f
        val res = Array(nSig) { FloatArray(3) }
        for (s in 0 until nSig) {
            val (c, sc) = stats(calSamples[0], s)
            val (l, sl) = stats(calSamples[1], s)
            val (r, sr) = stats(calSamples[2], s)
            res[s][0] = c; res[s][1] = l; res[s][2] = r
            val opposite = (l - c) * (r - c) < 0
            val noise = (sc + sl + sr) / 3f + 1e-4f
            val score = min(abs(l - c), abs(r - c)) / noise
            if (opposite && score > bestScore) { bestScore = score; best = s }
        }
        if (best < 0 || bestScore < 0.8f) {
            status.text = "Não deu para diferenciar os lados. Chegue o celular um pouco mais perto, com luz de frente, e mexa bem os olhos até os cantos."
            dirView.text = "vamos de novo"
            dirView.setTextColor(Color.parseColor("#EF4444"))
            tone?.startTone(ToneGenerator.TONE_PROP_NACK, 200)
            phase = Phase.CAL_CENTER
            phaseSeen = -100000L
            main.postDelayed({ startCalibration() }, 3500)
            return
        }
        sig = best
        cCenter = res[best][0]; cLeft = res[best][1]; cRight = res[best][2]
        phase = Phase.TYPING
        armed = false
        centerSince = 0L
        beep()
        val q = when {
            bestScore >= 4f -> "ótima"
            bestScore >= 2f -> "boa"
            else -> "fraca (se errar muito, calibre de novo mais perto)"
        }
        status.text = "Calibrado! Leitura $q. Olhe para o lado do grupo que tem a sua letra."
        leftPanel.highlight = false; rightPanel.highlight = false
        leftPanel.dim = false; rightPanel.dim = false
        current = allTokens
        showGroups()
    }

    // ---------- teclado ----------
    private fun split(items: List<Token>): Pair<List<Token>, List<Token>> {
        val total = items.sumOf { it.weight }
        var acc = 0.0
        var best = 1
        var bestDiff = Double.MAX_VALUE
        for (i in 1 until items.size) {
            acc += items[i - 1].weight
            val d = abs(total / 2 - acc)
            if (d < bestDiff) { bestDiff = d; best = i }
        }
        return Pair(items.subList(0, best), items.subList(best, items.size))
    }

    private fun showGroups() {
        val (l, r) = split(current)
        leftGroup = l
        rightGroup = r
        leftPanel.text = l.joinToString(" ") { it.show }
        rightPanel.text = r.joinToString(" ") { it.show }
        setProgress(0, 0f)
    }

    private fun setProgress(dir: Int, p: Float) {
        leftPanel.progress = if (dir < 0) p else 0f
        rightPanel.progress = if (dir > 0) p else 0f
    }

    private fun choose(dir: Int) {
        val group = if (dir < 0) leftGroup else rightGroup
        if (group.isEmpty()) return
        if (group.size == 1) {
            apply(group[0])
            current = allTokens
        } else {
            current = group
            beep()
        }
        showGroups()
    }

    private fun apply(t: Token) {
        when (t.value) {
            "#APAGAR" -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
            "#FALAR" -> speakTyped()
            "#LIMPAR" -> typed.setLength(0)
            else -> typed.append(t.value)
        }
        typedView.text = typed.toString()
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 120)
    }

    private fun goBack() {
        if (phase != Phase.TYPING) return
        current = allTokens
        showGroups()
        tone?.startTone(ToneGenerator.TONE_PROP_NACK, 150)
        status.text = "Voltei para o começo."
    }

    private fun speakTyped() {
        val s = typed.toString().trim()
        if (s.isEmpty()) return
        tts?.speak(s.lowercase(Locale("pt", "BR")), TextToSpeech.QUEUE_FLUSH, null, "fala")
    }

    private fun beep() {
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
        try { landmarker?.close() } catch (e: Exception) {}
        tts?.shutdown()
        tone?.release()
    }
}
