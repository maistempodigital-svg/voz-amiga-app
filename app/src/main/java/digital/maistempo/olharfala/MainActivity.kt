package digital.maistempo.olharfala

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Uma tecla. action: L:<letra>, P:<frase>, W:<palavra>, SPACE, DEL, SPEAK, CLEAR, SOS, BACK */
class Cell(var label: String, var action: String)

class KeyRow(val cells: MutableList<Cell>, val views: MutableList<TextView>, val container: LinearLayout, val isSuggestion: Boolean = false)

class MainActivity : AppCompatActivity() {

    // ---------- ajustes (guardados no celular) ----------
    private var stepMs = 1300L        // quanto tempo a luz fica em cada linha/letra
    private var blinkMs = 500L        // quanto tempo precisa fechar os olhos para valer

    // ---------- estado da varredura ----------
    private val rows = ArrayList<KeyRow>()
    private lateinit var suggestionRow: KeyRow
    private var mode = 0              // 0 = escolhendo linha, 1 = escolhendo tecla
    private var rowIdx = -1
    private var colIdx = -1
    private var colLoops = 0
    private var started = false
    private var paused = false
    private var holdUntil = 0L
    private val typed = StringBuilder()
    private val learned = HashMap<String, Int>()

    // ---------- rosto / piscada ----------
    private var faceSeenAt = 0L
    private var positionOkSince = 0L
    private var closedSince = 0L
    private var blinkFired = false
    private var baseline = 0.2f
    private var lastAdvice = ""

    // ---------- emergência ----------
    private var sosActive = false
    private var sosUntil = 0L

    // ---------- peças da tela ----------
    private lateinit var root: LinearLayout
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var positionView: TextView
    private lateinit var eyeBar: ProgressBar
    private lateinit var typedView: TextView
    private lateinit var settingsView: TextView
    private lateinit var pauseBtn: Button
    private lateinit var sosBtn: Button

    private val main = Handler(Looper.getMainLooper())
    private lateinit var executor: ExecutorService
    private var landmarker: FaceLandmarker? = null
    private var lastTs = 0L
    private var tts: TextToSpeech? = null
    private var tone: ToneGenerator? = null
    private var alarmTone: ToneGenerator? = null

    private val prefs by lazy { getSharedPreferences("olharfala", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        stepMs = prefs.getLong("stepMs", 1300L)
        blinkMs = prefs.getLong("blinkMs", 500L)
        prefs.getString("learned", "")?.split(";")?.forEach {
            val p = it.split("=")
            if (p.size == 2) learned[p[0]] = p[1].toIntOrNull() ?: 0
        }
        buildUi()
        executor = Executors.newSingleThreadExecutor()
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) tts?.language = Locale("pt", "BR")
        }
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: Exception) { null }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
        main.post(ticker)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) start()
        else status.text = "Preciso da câmera para ver suas piscadas. Feche e abra o app e toque em Permitir."
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun box(color: Int, radius: Int = 10): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.dp().toFloat()
    }

    // ================= TELA =================
    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1220"))
            setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
        }

        // topo: câmera pequena + avisos
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        top.addView(preview, LinearLayout.LayoutParams(66.dp(), 88.dp()))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8.dp(), 0, 0, 0)
        }
        status = TextView(this).apply {
            text = "Abrindo a câmera…"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        positionView = TextView(this).apply {
            setTextColor(Color.parseColor("#F59E0B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
        }
        eyeBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        info.addView(status)
        info.addView(positionView)
        info.addView(eyeBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10.dp()))
        top.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(top)

        sosBtn = Button(this).apply {
            text = "PARAR ALARME"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(Color.WHITE)
            background = box(Color.parseColor("#991B1B"))
            visibility = View.GONE
            setOnClickListener { stopSos() }
        }
        root.addView(sosBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 70.dp()))

        typedView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            background = box(Color.parseColor("#111827"))
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            minHeight = 56.dp()
            hint = "Sua frase aparece aqui"
            setHintTextColor(Color.parseColor("#6B7280"))
        }
        root.addView(typedView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 6.dp(); bottomMargin = 4.dp()
        })

        // teclado
        val keyboard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun addRow(cells: List<Cell>, isSug: Boolean = false, weight: Float = 1f): KeyRow {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(2.dp(), 2.dp(), 2.dp(), 2.dp())
            }
            val row = KeyRow(cells.toMutableList(), ArrayList(), c, isSug)
            for (cell in cells) {
                val tv = TextView(this).apply {
                    text = cell.label
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 2
                    setPadding(2.dp(), 2.dp(), 2.dp(), 2.dp())
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 36, 1, TypedValue.COMPLEX_UNIT_SP)
                    setOnClickListener { touchCell(row, cell) }
                }
                row.views.add(tv)
                c.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(2.dp(), 0, 2.dp(), 0)
                })
            }
            keyboard.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight))
            rows.add(row)
            return row
        }
        addRow(listOf(
            Cell("Estou com dor", "P:Estou com dor"),
            Cell("Quero água", "P:Quero água"),
            Cell("Chame alguém", "P:Chame alguém, por favor"),
            Cell("Sim", "P:Sim"),
            Cell("Não", "P:Não"),
            Cell("🚨 SOCORRO", "SOS")
        ), weight = 1.1f)
        suggestionRow = addRow(List(4) { Cell("", "") }, isSug = true, weight = 1f)
        for (s in listOf("ABCDEF", "GHIJKL", "MNOPQR", "STUVWX")) addRow(s.map { Cell(it.toString(), "L:$it") })
        addRow(listOf("Y", "Z", "Ç", "Ã", "É", "Õ").map { Cell(it, "L:$it") })
        addRow(listOf(
            Cell("␣ espaço", "SPACE"),
            Cell("⌫ apagar", "DEL"),
            Cell("🔊 falar", "SPEAK"),
            Cell("🗑 limpar", "CLEAR")
        ))
        root.addView(keyboard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ajustes (para o cuidador, por toque)
        settingsView = TextView(this).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        }
        root.addView(settingsView)
        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            minHeight = 0
            minimumHeight = 0
            setPadding(2.dp(), 6.dp(), 2.dp(), 6.dp())
            setOnClickListener { action() }
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pauseBtn = btn("⏸ Pausar") { togglePause() }
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        bar.addView(pauseBtn, lp())
        bar.addView(btn("🐢 Mais lento") { changeStep(250) }, lp())
        bar.addView(btn("🐇 Mais rápido") { changeStep(-250) }, lp())
        bar.addView(btn("👁 Piscada −") { changeBlink(-100) }, lp())
        bar.addView(btn("👁 Piscada +") { changeBlink(100) }, lp())
        root.addView(bar)

        setContentView(root)
        updateSuggestions()
        updateSettingsText()
        render()
    }

    private fun updateSettingsText() {
        settingsView.text = "Luz: %.1f s por passo  •  Piscada: %.1f s de olhos fechados".format(stepMs / 1000f, blinkMs / 1000f)
    }

    private fun changeStep(d: Long) {
        stepMs = (stepMs + d).coerceIn(500L, 4000L)
        prefs.edit().putLong("stepMs", stepMs).apply()
        updateSettingsText()
    }

    private fun changeBlink(d: Long) {
        blinkMs = (blinkMs + d).coerceIn(200L, 2000L)
        prefs.edit().putLong("blinkMs", blinkMs).apply()
        updateSettingsText()
    }

    private fun togglePause() {
        paused = !paused
        pauseBtn.text = if (paused) "▶ Continuar" else "⏸ Pausar"
        if (paused) { mode = 0; rowIdx = -1; colIdx = -1; render() }
        status.text = if (paused) "Pausado. Toque em Continuar." else "Pisque quando a luz chegar onde você quer."
    }

    // ================= DESENHO DA LUZ =================
    private val cNormal = Color.parseColor("#1F2937")
    private val cPhrase = Color.parseColor("#1E3A8A")
    private val cSos = Color.parseColor("#7F1D1D")
    private val cSug = Color.parseColor("#134E4A")
    private val cAction = Color.parseColor("#3B0764")
    private val cRowLit = Color.parseColor("#B45309")
    private val cCellDim = Color.parseColor("#78350F")
    private val cCellLit = Color.parseColor("#16A34A")

    private fun baseColor(r: Int, cell: Cell): Int = when {
        cell.action == "SOS" -> cSos
        r == 0 -> cPhrase
        rows[r].isSuggestion -> cSug
        r == rows.size - 1 -> cAction
        else -> cNormal
    }

    private fun render() {
        for ((r, row) in rows.withIndex()) {
            row.container.background = if (r == rowIdx && mode == 0) box(Color.parseColor("#F59E0B"), 8) else null
            for ((c, v) in row.views.withIndex()) {
                val cell = row.cells[c]
                val color = when {
                    r == rowIdx && mode == 0 -> cRowLit
                    r == rowIdx && mode == 1 && c == colIdx -> cCellLit
                    r == rowIdx && mode == 1 -> cCellDim
                    else -> baseColor(r, cell)
                }
                v.background = box(color, 8)
                v.alpha = if (row.isSuggestion && cell.label.isEmpty()) 0.3f else 1f
            }
        }
        // "voltar" fica na última posição ao escolher tecla
        if (mode == 1 && rowIdx >= 0) {
            val n = rows[rowIdx].cells.size
            status.text = if (colIdx == n) "↩ Piscar agora = VOLTAR para as linhas" else "Pisque quando a luz chegar na tecla."
        }
    }

    // ================= VARREDURA =================
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, 100)
        }
    }
    private var lastStep = 0L

    private fun faceVisible(now: Long) = now - faceSeenAt < 700

    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (sosActive) { sosTick(now); return }
        if (!started || paused) return
        if (!faceVisible(now)) {
            if (rowIdx != -1 || mode != 0) { mode = 0; rowIdx = -1; colIdx = -1; render() }
            status.text = "Não estou vendo seu rosto. A luz espera você voltar."
            return
        }
        if (now < holdUntil) return
        val wait = if (mode == 1 && colIdx == 0) (stepMs * 1.4).toLong() else stepMs
        if (now - lastStep < wait) return
        lastStep = now
        if (mode == 0) {
            // acha a próxima linha que não esteja vazia
            var next = rowIdx
            do {
                next = (next + 1) % rows.size
            } while (rows[next].isSuggestion && rows[next].cells.all { it.label.isEmpty() })
            rowIdx = next
            status.text = "Pisque quando a luz chegar na linha da sua letra."
        } else {
            val row = rows[rowIdx]
            var next = colIdx
            do {
                next++
                if (next > row.cells.size) { next = 0; colLoops++ }
            } while (next < row.cells.size && row.cells[next].label.isEmpty())
            if (colLoops >= 2) { mode = 0; colIdx = -1; status.text = "Voltei para as linhas." }
            else colIdx = next
        }
        render()
    }

    private fun onBlink() {
        if (sosActive) { stopSos(); return }
        if (!started || paused) return
        val now = SystemClock.uptimeMillis()
        if (mode == 0) {
            if (rowIdx < 0) return
            mode = 1
            colIdx = 0
            colLoops = 0
            lastStep = now
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            render()
        } else {
            val row = rows[rowIdx]
            if (colIdx >= row.cells.size) {
                tone?.startTone(ToneGenerator.TONE_PROP_NACK, 120)
            } else {
                doAction(row.cells[colIdx])
            }
            mode = 0
            rowIdx = -1
            colIdx = -1
            holdUntil = now + 1000
            lastStep = 0
            render()
        }
    }

    private fun touchCell(row: KeyRow, cell: Cell) {
        if (cell.label.isEmpty()) return
        doAction(cell)
        mode = 0; rowIdx = -1; colIdx = -1
        holdUntil = SystemClock.uptimeMillis() + 1000
        render()
    }

    // ================= AÇÕES =================
    private fun currentPartial(): String {
        val i = typed.lastIndexOf(" ")
        return typed.substring(i + 1)
    }

    private fun previousWord(): String {
        val t = typed.toString().trimEnd()
        if (!typed.endsWith(" ")) return ""
        val i = t.lastIndexOf(" ")
        return Words.norm(t.substring(i + 1))
    }

    private fun learn(word: String) {
        val w = word.trim().uppercase()
        if (w.length < 2) return
        learned[w] = (learned[w] ?: 0) + 1
        val s = learned.entries.sortedByDescending { it.value }.take(300).joinToString(";") { "${it.key}=${it.value}" }
        prefs.edit().putString("learned", s).apply()
    }

    private fun doAction(cell: Cell) {
        val a = cell.action
        when {
            a.startsWith("L:") -> typed.append(a.substring(2))
            a.startsWith("W:") -> {
                val p = currentPartial()
                typed.setLength(typed.length - p.length)
                val w = a.substring(2)
                typed.append(w).append(" ")
                learn(w)
            }
            a.startsWith("P:") -> speak(a.substring(2))
            a == "SPACE" -> {
                learn(currentPartial())
                if (typed.isNotEmpty() && !typed.endsWith(" ")) typed.append(" ")
            }
            a == "DEL" -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
            a == "SPEAK" -> {
                learn(currentPartial())
                speak(typed.toString())
            }
            a == "CLEAR" -> typed.setLength(0)
            a == "SOS" -> startSos()
        }
        typedView.text = typed.toString()
        updateSuggestions()
        if (!a.startsWith("P:") && a != "SOS" && a != "SPEAK") tone?.startTone(ToneGenerator.TONE_PROP_ACK, 120)
    }

    private fun updateSuggestions() {
        val partial = Words.norm(currentPartial())
        val found = ArrayList<String>()
        if (partial.isEmpty()) {
            val prev = previousWord()
            Words.next[prev]?.let { found.addAll(it) }
            if (prev.isEmpty() && typed.isEmpty()) {
                found.clear(); found.addAll(Words.next[""] ?: emptyList())
            }
        } else {
            val learnedSorted = learned.entries.sortedByDescending { it.value }.map { it.key }
            for (w in learnedSorted + Words.list) {
                val n = Words.norm(w)
                if (n.startsWith(partial) && n != partial && found.none { Words.norm(it) == n }) found.add(w)
                if (found.size >= 4) break
            }
        }
        for (i in 0 until 4) {
            val w = found.getOrNull(i) ?: ""
            suggestionRow.cells[i].label = w
            suggestionRow.cells[i].action = if (w.isEmpty()) "" else "W:$w"
            suggestionRow.views[i].text = w
        }
    }

    private fun speak(s: String) {
        val t = s.trim()
        if (t.isEmpty()) return
        tts?.speak(t.lowercase(Locale("pt", "BR")), TextToSpeech.QUEUE_FLUSH, null, "fala")
    }

    // ================= EMERGÊNCIA =================
    private fun startSos() {
        sosActive = true
        sosUntil = SystemClock.uptimeMillis() + 60_000
        sosBtn.visibility = View.VISIBLE
        status.text = "ALARME LIGADO. Pisque ou toque em PARAR ALARME."
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) { }
        if (alarmTone == null) alarmTone = try { ToneGenerator(AudioManager.STREAM_ALARM, 100) } catch (e: Exception) { null }
        lastSosBeep = 0L
        lastSosSpeak = 0L
    }

    private var lastSosBeep = 0L
    private var lastSosSpeak = 0L

    private fun sosTick(now: Long) {
        if (now > sosUntil) { stopSos(); return }
        val flash = (now / 400) % 2 == 0L
        root.setBackgroundColor(if (flash) Color.parseColor("#B91C1C") else Color.parseColor("#0B1220"))
        if (now - lastSosBeep > 1200) {
            lastSosBeep = now
            alarmTone?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 1000)
        }
        if (now - lastSosSpeak > 6000) {
            lastSosSpeak = now
            tts?.speak("Socorro! Preciso de ajuda!", TextToSpeech.QUEUE_FLUSH, null, "sos")
        }
    }

    private fun stopSos() {
        sosActive = false
        alarmTone?.stopTone()
        tts?.stop()
        sosBtn.visibility = View.GONE
        root.setBackgroundColor(Color.parseColor("#0B1220"))
        status.text = "Alarme desligado."
        mode = 0; rowIdx = -1; colIdx = -1
        holdUntil = SystemClock.uptimeMillis() + 2000
        render()
    }

    // ================= CÂMERA + ROSTO =================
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
                main.post {
                    startCamera()
                    status.text = "Ajuste a posição: rosto inteiro na câmera, uns 40 a 50 cm."
                }
            } catch (e: Exception) {
                main.post { status.text = "Erro ao carregar o leitor de rosto: ${e.message}" }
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
                    // claridade média da imagem
                    val small = Bitmap.createScaledBitmap(up, 16, 12, false)
                    var sum = 0L
                    for (y in 0 until 12) for (x in 0 until 16) {
                        val c = small.getPixel(x, y)
                        sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
                    }
                    val light = sum / (16 * 12).toFloat()

                    var ts = SystemClock.uptimeMillis()
                    if (ts <= lastTs) ts = lastTs + 1
                    lastTs = ts
                    val res = landmarker?.detectForVideo(BitmapImageBuilder(up).build(), ts)
                    val lms = res?.faceLandmarks()
                    if (lms != null && lms.isNotEmpty()) {
                        val p = lms[0]
                        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
                        for (l in p) {
                            minX = min(minX, l.x()); maxX = max(maxX, l.x())
                            minY = min(minY, l.y()); maxY = max(maxY, l.y())
                        }
                        var blink = 0f
                        val bs = res.faceBlendshapes()
                        if (bs.isPresent && bs.get().isNotEmpty()) {
                            var l = 0f; var r = 0f
                            for (cat in bs.get()[0]) {
                                if (cat.categoryName() == "eyeBlinkLeft") l = cat.score()
                                if (cat.categoryName() == "eyeBlinkRight") r = cat.score()
                            }
                            blink = (l + r) / 2f
                        }
                        val fw = maxX - minX
                        val cx = (minX + maxX) / 2f
                        val cy = (minY + maxY) / 2f
                        main.post { onFace(blink, fw, cx, cy, light) }
                    } else {
                        main.post { onNoFace(light) }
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

    private fun onNoFace(light: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - faceSeenAt > 700) {
            positionOkSince = 0L
            closedSince = 0L
            eyeBar.progress = 0
            setAdvice(if (light < 50f) "💡 Está escuro: acenda uma luz de frente para o rosto." else "🙂 Coloque o rosto na frente da câmera.")
        }
    }

    private fun setAdvice(s: String) {
        if (s != lastAdvice) { positionView.text = s; lastAdvice = s }
    }

    private fun onFace(blink: Float, faceW: Float, cx: Float, cy: Float, light: Float) {
        val now = SystemClock.uptimeMillis()
        faceSeenAt = now

        // ---- ajudante de posição ----
        val advice = when {
            light < 50f -> "💡 Pouca luz: acenda uma luz de frente para o rosto."
            faceW < 0.28f -> "↕ Chegue um pouco mais perto."
            faceW > 0.75f -> "↕ Afaste um pouco o celular."
            cx < 0.3f || cx > 0.7f -> "↔ Centralize o rosto na câmera."
            cy < 0.25f || cy > 0.75f -> "↕ Ajuste a altura do celular (rosto no meio)."
            else -> ""
        }
        val ok = advice.isEmpty()
        setAdvice(if (ok) "✅ Posição boa" else advice)
        if (ok) { if (positionOkSince == 0L) positionOkSince = now } else positionOkSince = 0L
        if (!started && positionOkSince != 0L && now - positionOkSince > 1500) {
            started = true
            beepStart()
            status.text = "Pronto! Feche os olhos por meio segundo quando a luz chegar onde você quer."
        }

        // ---- piscada longa (de propósito) ----
        val thr = (baseline + 0.3f).coerceIn(0.45f, 0.75f)
        if (blink > thr) {
            if (closedSince == 0L) closedSince = now
            val held = now - closedSince
            eyeBar.progress = ((held * 100) / blinkMs).toInt().coerceAtMost(100)
            if (!blinkFired && held >= blinkMs) {
                blinkFired = true
                onBlink()
            }
        } else {
            closedSince = 0L
            blinkFired = false
            eyeBar.progress = 0
            baseline = baseline * 0.97f + blink * 0.03f
        }
    }

    private fun beepStart() {
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        executor.shutdown()
        try { landmarker?.close() } catch (e: Exception) {}
        tts?.shutdown()
        tone?.release()
        alarmTone?.release()
    }
}
