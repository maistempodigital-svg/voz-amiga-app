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
    private enum class Phase { CAL_CENTER, CAL_LEFT, CAL_RIGHT, TYPING }

    private var phase = Phase.CAL_CENTER
    private var phaseStart = 0L
    private val samples = ArrayList<Float>()
    private var cCenter = 0f
    private var cLeft = 0f
    private var cRight = 0f
    private var smoothH = Float.NaN

    private val sensitivity = 0.5f
    private val dwellMs = 700L
    private val longBlinkMs = 1200L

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

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1220"))
            setPadding(10.dp(), 10.dp(), 10.dp(), 10.dp())
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        top.addView(preview, LinearLayout.LayoutParams(96.dp(), 128.dp()))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp(), 0, 0, 0)
        }
        col.addView(TextView(this).apply {
            text = "Olhar Fala • beta"
            setTextColor(Color.parseColor("#22C55E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        status = TextView(this).apply {
            text = "Abrindo a câmera…"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        col.addView(status)
        top.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(top)

        typedView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(14.dp(), 10.dp(), 14.dp(), 10.dp())
            minHeight = 70.dp()
            hint = "O que você escrever com os olhos aparece aqui"
            setHintTextColor(Color.parseColor("#6B7280"))
        }
        root.addView(typedView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 10.dp()
        })

        bar = GazeBar(this)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40.dp()))

        val panels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        leftPanel = PanelView(this).apply { setOnClickListener { if (phase == Phase.TYPING) choose(-1) } }
        rightPanel = PanelView(this).apply { setOnClickListener { if (phase == Phase.TYPING) choose(1) } }
        panels.addView(leftPanel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        panels.addView(rightPanel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(panels, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(TextView(this).apply {
            text = "Olhe bem para o lado e segure • Feche os olhos 1 segundo = voltar"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, 6.dp(), 0, 6.dp())
        })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        }
        buttons.addView(btn("Calibrar de novo") { startCalibration() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(btn("Voltar") { goBack() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(btn("Falar") { speakTyped() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(buttons)

        setContentView(root)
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
                    .setMinFaceDetectionConfidence(0.5f)
                    .setMinFacePresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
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
                .setTargetResolution(Size(480, 640))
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
                    val bs = res?.faceBlendshapes()
                    if (bs != null && bs.isPresent && bs.get().isNotEmpty()) {
                        val m = HashMap<String, Float>()
                        for (cat in bs.get()[0]) m[cat.categoryName()] = cat.score()
                        val toLeft = (m["eyeLookOutLeft"] ?: 0f) + (m["eyeLookInRight"] ?: 0f)
                        val toRight = (m["eyeLookInLeft"] ?: 0f) + (m["eyeLookOutRight"] ?: 0f)
                        val h = toLeft - toRight
                        val blink = ((m["eyeBlinkLeft"] ?: 0f) + (m["eyeBlinkRight"] ?: 0f)) / 2f
                        main.post { onGaze(h, blink) }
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
        phaseStart = SystemClock.uptimeMillis()
        samples.clear()
        smoothH = Float.NaN
        current = allTokens
        refreshCalibrationUi()
    }

    private fun refreshCalibrationUi() {
        leftPanel.progress = 0f
        rightPanel.progress = 0f
        bar.active = false
        when (phase) {
            Phase.CAL_CENTER -> {
                status.text = "Calibrando 1/3: olhe para o MEIO da tela, sem mexer a cabeça."
                leftPanel.text = "●"; rightPanel.text = "●"
                leftPanel.highlight = false; rightPanel.highlight = false
                leftPanel.dim = true; rightPanel.dim = true
            }
            Phase.CAL_LEFT -> {
                status.text = "Calibrando 2/3: olhe bem para a ESQUERDA, só com os olhos."
                leftPanel.text = "← OLHE AQUI"; rightPanel.text = ""
                leftPanel.highlight = true; rightPanel.highlight = false
                leftPanel.dim = false; rightPanel.dim = true
            }
            Phase.CAL_RIGHT -> {
                status.text = "Calibrando 3/3: olhe bem para a DIREITA, só com os olhos."
                leftPanel.text = ""; rightPanel.text = "OLHE AQUI →"
                leftPanel.highlight = false; rightPanel.highlight = true
                leftPanel.dim = true; rightPanel.dim = false
            }
            Phase.TYPING -> {}
        }
    }

    private fun onNoFace() {
        val now = SystemClock.uptimeMillis()
        if (now - lastFace > 600) {
            status.text = "Não estou vendo seu rosto. Deixe o celular parado, na altura dos olhos, com boa luz."
            bar.active = false
            leftPanel.progress = 0f; rightPanel.progress = 0f
            dwellDir = 0
            if (phase != Phase.TYPING) { phaseStart = now; samples.clear() }
        }
    }

    private fun onGaze(rawH: Float, blink: Float) {
        val now = SystemClock.uptimeMillis()
        val wasLost = now - lastFace > 600
        lastFace = now
        smoothH = if (smoothH.isNaN()) rawH else smoothH + 0.35f * (rawH - smoothH)
        val h = smoothH

        if (phase != Phase.TYPING) {
            if (wasLost) refreshCalibrationUi()
            val elapsed = now - phaseStart
            if (elapsed > 1000 && blink < 0.45f) samples.add(h)
            val prog = (elapsed / 3000f).coerceIn(0f, 1f)
            when (phase) {
                Phase.CAL_LEFT -> leftPanel.progress = prog
                Phase.CAL_RIGHT -> rightPanel.progress = prog
                else -> { leftPanel.progress = prog; rightPanel.progress = prog }
            }
            if (elapsed >= 3000) {
                if (samples.size < 5) { phaseStart = now; samples.clear(); return }
                val mean = samples.average().toFloat()
                samples.clear()
                when (phase) {
                    Phase.CAL_CENTER -> { cCenter = mean; phase = Phase.CAL_LEFT }
                    Phase.CAL_LEFT -> { cLeft = mean; phase = Phase.CAL_RIGHT }
                    Phase.CAL_RIGHT -> { cRight = mean; finishCalibration() ; return }
                    else -> {}
                }
                phaseStart = now
                beep()
                refreshCalibrationUi()
            }
            return
        }

        // ---- digitando ----
        val pl = (h - cCenter) / (cLeft - cCenter)
        val pr = (h - cCenter) / (cRight - cCenter)
        bar.value = if (pr > pl) pr.coerceAtMost(1.2f) else -pl.coerceAtMost(1.2f)
        if (wasLost) status.text = "Pronto! Olhe para o lado do grupo que tem a sua letra."

        val blinking = blink > 0.5f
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
        bar.active = dir != 0 && armed

        if (!armed) {
            if (dir == 0) {
                if (centerSince == 0L) centerSince = now
                if (now - centerSince > 250) armed = true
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

    private fun finishCalibration() {
        val okLeft = abs(cLeft - cCenter) > 0.12f
        val okRight = abs(cRight - cCenter) > 0.12f
        val opposite = (cLeft - cCenter) * (cRight - cCenter) < 0
        if (!okLeft || !okRight || !opposite) {
            status.text = "Não deu para diferenciar esquerda e direita. Vamos de novo: mexa bem os olhos para os lados."
            beep()
            main.postDelayed({ startCalibration() }, 2500)
            phase = Phase.CAL_CENTER
            phaseStart = SystemClock.uptimeMillis() + 2500
            return
        }
        phase = Phase.TYPING
        armed = false
        centerSince = 0L
        beep()
        status.text = "Pronto! Olhe para o lado do grupo que tem a sua letra."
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
