package digital.maistempo.olharfala

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat

/** Um botão das telas de comunicação. */
class Item(val label: String, val color: Int, val action: () -> Unit)


class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("olharfala", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var tone: ToneGenerator? = null
    private var alarmTone: ToneGenerator? = null
    private var camOk = false
    private var composeMode = false
    private var flash = true
    private lateinit var gestures: Gestures

    // ---------- ajustes ----------
    private var method = Method.BLINK
    private var stepMs = 1500L
    private var audio = false
    private var dark = false
    private var rightEye = Raw.EYE_B
    private var headRight = Raw.HEAD_NEG
    private fun leftEye() = if (rightEye == Raw.EYE_A) Raw.EYE_B else Raw.EYE_A
    private fun headLeft() = if (headRight == Raw.HEAD_POS) Raw.HEAD_NEG else Raw.HEAD_POS
    private fun holdMs(m: Method = method): Long = prefs.getLong("hold_$m", when (m) {
        Method.BLINK -> 500L; Method.WINK -> 250L; Method.HEAD -> 300L
        Method.BROW -> 350L; Method.MOUTH -> 350L; Method.TOUCH -> 0L
    })
    private fun mkey(m: Method = method) = m.name.lowercase()

    // ---------- cores (tema claro / escuro) ----------
    private val bg get() = if (dark) Color.parseColor("#0B1220") else Color.parseColor("#F8FAFC")
    private val ink get() = if (dark) Color.WHITE else Color.parseColor("#0F172A")
    private val sub get() = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#475569")
    private val panel get() = if (dark) Color.parseColor("#111827") else Color.WHITE
    private val cCard get() = if (dark) Color.parseColor("#374151") else Color.parseColor("#64748B")
    private val cBlue = Color.parseColor("#1D4ED8")
    private val cRed = Color.parseColor("#B91C1C")
    private val cTeal = Color.parseColor("#0F766E")
    private val cPurple = Color.parseColor("#6D28D9")
    private val cRowLit = Color.parseColor("#F59E0B")
    private val cCellDim = Color.parseColor("#B45309")
    private val cLit = Color.parseColor("#16A34A")
    private val cWarn = Color.parseColor("#B45309")

    // ---------- tela ----------
    private lateinit var root: LinearLayout
    private lateinit var preview: PreviewView
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var posView: TextView
    private lateinit var holdBar: ProgressBar
    private lateinit var content: FrameLayout
    private lateinit var sosBox: LinearLayout
    private var eyesView: TextView? = null

    private enum class Screen { REGION, DISCLAIMER, PROFILE, METHOD, POSITION, CALIB, TUTORIAL, MAIN, LIST, KEYBOARD, PRACTICE, SETTINGS }
    private var screen = Screen.REGION

    // ---------- varredura ----------
    private val gridItems = ArrayList<List<Item>>()
    private val gridViews = ArrayList<List<TextView>>()
    private var scanOn = false
    private var rowMode = false
    private var level = 0
    private var sr = -1
    private var sc = -1
    private var si = -1
    private var colLoops = 0
    private var lastStep = 0L
    private var holdUntil = 0L
    private var onBack: (() -> Unit)? = null

    // ---------- estado ----------
    private var faceSeenAt = 0L
    private var resting = false
    private var sosActive = false
    private var sosUntil = 0L
    private var lastBeep = 0L
    private var lastSosSpeech = 0L
    private val typed = StringBuilder()
    private var posOkSince = 0L

    // ================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadPrefs()
        gestures = Gestures { raw, dur -> onRaw(raw, dur) }
        Controls.applyEyeThresholds(prefs, gestures)
        buildShell()
        tts = TextToSpeech(this) { st -> if (st == TextToSpeech.SUCCESS) tts?.language = I18n.locale() }
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: Exception) { null }

        camOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!camOk) ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        CameraHub.onError = { e -> status.text = e }

        when {
            !prefs.contains("region") -> showRegion()
            !prefs.getBoolean("accepted", false) -> showDisclaimer(false)
            !prefs.getBoolean("setup", false) -> showProfile()
            prefs.getBoolean("openSettings", false) -> { prefs.edit().putBoolean("openSettings", false).apply(); showSettings() }
            prefs.getString("reopen", "") == "quick" -> { prefs.edit().remove("reopen").apply(); showQuickSettings() }
            else -> showMain()
        }
        main.post(ticker)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: android.content.Intent?) {
        when (i?.getStringExtra("mode")) {
            "compose" -> { composeMode = true; typed.setLength(0); if (prefs.getBoolean("setup", false)) showKeyboard() }
            "sos" -> { if (prefs.getBoolean("setup", false)) { showMain(); startSos() } }
        }
        i?.removeExtra("mode")
    }

    override fun onResume() {
        super.onResume()
        PhoneControlService.activityVisible = true
        startCamera()
    }

    override fun onPause() {
        super.onPause()
        PhoneControlService.activityVisible = false
        CameraHub.setPreview(null)
        CameraHub.unlisten("act")
        CameraHub.release("act")
    }

    private fun startCamera() {
        if (!camOk) return
        CameraHub.listen("act") { s -> onSignals(s) }
        CameraHub.acquire(this, "act")
        CameraHub.setPreview(preview)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) { camOk = true; startCamera() }
        else status.text = I18n.t("permission")
    }

    private fun loadPrefs() {
        val code = prefs.getString("region", "BR")
        I18n.region = I18n.regions.firstOrNull { it.code == code } ?: I18n.regions[0]
        I18n.female = prefs.getBoolean("female", false)
        method = try { Method.valueOf(prefs.getString("method", "BLINK")!!) } catch (e: Exception) { Method.BLINK }
        stepMs = prefs.getLong("stepMs", 1500L)
        audio = prefs.getBoolean("audio", false)
        dark = prefs.getBoolean("dark", false)
        flash = prefs.getBoolean("flash", true)
        rightEye = if (prefs.getString("rightEye", "EYE_B") == "EYE_A") Raw.EYE_A else Raw.EYE_B
        headRight = if (prefs.getString("headRight", "HEAD_NEG") == "HEAD_POS") Raw.HEAD_POS else Raw.HEAD_NEG
    }

    // ================================================================
    // Estrutura fixa: topo simples + conteúdo
    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun box(color: Int, r: Int = 14) = GradientDrawable().apply { setColor(color); cornerRadius = r.dp().toFloat() }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(8.dp(), 8.dp(), 8.dp(), 8.dp())
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        top.addView(preview, LinearLayout.LayoutParams(44.dp(), 58.dp()))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(10.dp(), 0, 6.dp(), 0) }
        titleView = TextView(this).apply {
            setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTypeface(typeface, Typeface.BOLD)
        }
        status = TextView(this).apply { setTextColor(sub); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 2 }
        info.addView(titleView); info.addView(status)
        top.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val gear = Button(this).apply {
            text = "⚙️"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            background = box(if (dark) Color.parseColor("#1F2937") else Color.parseColor("#E2E8F0"))
            setOnLongClickListener { if (prefs.getBoolean("setup", false)) showSettings(); true }
            setOnClickListener { status.text = I18n.t("settings_hint") }
        }
        top.addView(gear, LinearLayout.LayoutParams(48.dp(), 48.dp()))
        root.addView(top)

        // aviso de posição/luz: só aparece quando há algo a corrigir
        posView = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            background = box(cWarn, 10)
            setPadding(12.dp(), 8.dp(), 12.dp(), 8.dp())
            visibility = View.GONE
        }
        root.addView(posView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 6.dp() })

        holdBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(holdBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 6.dp()).apply { topMargin = 4.dp() })

        sosBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 6.dp(), 0, 6.dp())
        }
        root.addView(sosBox)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = 6.dp() })
        setContentView(root)
    }

    private fun setPage(v: View, title: String, st: String = "") {
        content.removeAllViews()
        content.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        titleView.text = title
        status.text = st
        eyesView = null
        scanOn = false
        gridItems.clear(); gridViews.clear()
        onBack = null
        resetScan()
    }

    private fun tv(text: String, size: Float = 17f, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 4.dp(), 0, 4.dp())
    }

    private fun bigButton(text: String, color: Int = cBlue, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        background = box(color)
        setPadding(12.dp(), 14.dp(), 12.dp(), 14.dp())
        setOnClickListener { onClick() }
    }

    private fun column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(4.dp(), 0, 4.dp(), 16.dp()) }

    private fun scroll(inner: View) = ScrollView(this).apply { addView(inner) }

    private fun LinearLayout.addSpaced(v: View, gap: Int = 10) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap.dp() })
    }

    // ================================================================
    // CONFIGURAÇÃO (feita pelo responsável, por toque)
    private fun showRegion() {
        val col = column()
        for (r in I18n.regions) {
            col.addSpaced(bigButton("${r.flag}  ${r.name}", cCard) {
                I18n.region = r
                prefs.edit().putString("region", r.code).apply()
                tts?.language = I18n.locale()
                if (prefs.getBoolean("setup", false)) showSettings() else showDisclaimer(false)
            }, 8)
        }
        setPage(scroll(col), "🌎 " + I18n.t("choose_region"))
        screen = Screen.REGION
    }

    private fun showDisclaimer(fromSettings: Boolean) {
        val col = column()
        // cada parte dos avisos num cartão, com título em destaque
        for (part in I18n.t("disc_body").split("\n\n")) {
            val lines = part.split("\n", limit = 2)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = box(panel, 12)
                setPadding(14.dp(), 10.dp(), 14.dp(), 10.dp())
            }
            card.addView(tv(lines[0], 16f, cBlue, true))
            if (lines.size > 1) card.addView(tv(lines[1], 16f))
            col.addSpaced(card, 8)
        }
        col.addSpaced(tv(I18n.t(I18n.region.privacyKey), 15f, sub))
        if (fromSettings) {
            col.addSpaced(bigButton(I18n.t("close")) { showSettings() })
        } else {
            // frase à esquerda, caixinha de seleção à direita
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = box(if (dark) Color.parseColor("#1E293B") else Color.parseColor("#DBEAFE"), 12)
                setPadding(14.dp(), 12.dp(), 8.dp(), 12.dp())
            }
            val check = CheckBox(this).apply { scaleX = 1.4f; scaleY = 1.4f }
            row.addView(tv(I18n.t("disc_check"), 17f, ink, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(check, LinearLayout.LayoutParams(56.dp(), 56.dp()))
            row.setOnClickListener { check.isChecked = !check.isChecked }
            col.addSpaced(row, 16)
            val go = bigButton(I18n.t("continue"), cLit) {
                prefs.edit().putBoolean("accepted", true).putLong("acceptedAt", System.currentTimeMillis()).apply()
                showProfile()
            }
            go.isEnabled = false; go.alpha = 0.4f
            check.setOnCheckedChangeListener { _, c -> go.isEnabled = c; go.alpha = if (c) 1f else 0.4f }
            col.addSpaced(go)
        }
        setPage(scroll(col), I18n.t("disc_title"))
        screen = Screen.DISCLAIMER
    }

    private fun showProfile() {
        val col = column()
        val name = EditText(this).apply {
            hint = I18n.t("name_hint"); setText(prefs.getString("name", ""))
            setTextColor(ink); setHintTextColor(sub); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        col.addSpaced(name)
        var group: RadioGroup? = null
        if (I18n.lang != "en") {
            col.addSpaced(tv(I18n.t("gender_q"), 16f, sub))
            val g = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
            g.addView(RadioButton(this).apply { id = 1; text = I18n.t("gender_m"); setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) })
            g.addView(RadioButton(this).apply { id = 2; text = I18n.t("gender_f"); setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) })
            g.check(if (I18n.female) 2 else 1)
            col.addSpaced(g)
            group = g
        }
        col.addSpaced(bigButton(I18n.t("continue"), cLit) {
            val e = prefs.edit().putString("name", name.text.toString().trim())
            group?.let { I18n.female = it.checkedRadioButtonId == 2; e.putBoolean("female", I18n.female) }
            e.apply()
            showChooseMethod()
        })
        setPage(scroll(col), I18n.t("profile_title"))
        screen = Screen.PROFILE
    }

    /** O responsável escolhe o jeito de controlar. */
    private fun showChooseMethod() {
        val col = column()
        col.addSpaced(tv(I18n.t("choose_method_hint"), 16f, sub))
        for (m in Method.values()) {
            val b = bigButton(I18n.t("m_" + mkey(m)), if (m == method && prefs.getBoolean("setup", false)) cLit else cBlue) {
                method = m
                prefs.edit().putString("method", m.name).apply()
                if (m == Method.TOUCH) finishSetup() else showPosition()
            }
            col.addSpaced(b, 12)
            col.addView(tv(I18n.t("md_" + mkey(m)), 14f, sub))
        }
        setPage(scroll(col), I18n.t("choose_method_title"))
        screen = Screen.METHOD
    }

    private var posLabel: TextView? = null

    private fun showPosition() {
        val col = column()
        col.addSpaced(tv(I18n.t("pos_tip"), 18f))
        val pl = tv(I18n.t("pos_noface"), 24f, cWarn, true).apply { gravity = Gravity.CENTER }
        col.addSpaced(pl, 24)
        col.addSpaced(bigButton(I18n.t("continue"), cLit) { startCalibration() }, 24)
        setPage(scroll(col), I18n.t("pos_title"))
        posLabel = pl
        screen = Screen.POSITION
        posOkSince = 0L
    }

    // ================================================================
    // CALIBRAÇÃO: uma vez cada movimento do jeito escolhido
    private val calibSteps = ArrayList<String>()
    private var calibIdx = 0
    private var calibActive = false
    private var calibStart = 0L
    private val calibRaw = HashMap<String, Raw>()
    private var calibLabel: TextView? = null
    private var calibInfo: TextView? = null
    private var calibButtons: LinearLayout? = null

    private fun stepsFor(m: Method) = when (m) {
        Method.BLINK -> listOf("BLINK")
        Method.WINK -> listOf("WINK_R", "WINK_L")
        Method.HEAD -> listOf("HEAD_R", "HEAD_L")
        Method.BROW -> listOf("BROW")
        Method.MOUTH -> listOf("MOUTH")
        Method.TOUCH -> emptyList()
    }

    private fun testKey(m: String) = when (m) {
        "BLINK" -> "t_blink"; "WINK_R" -> "t_wink_r"; "WINK_L" -> "t_wink_l"
        "HEAD_R" -> "t_head_r"; "HEAD_L" -> "t_head_l"; "BROW" -> "t_brow"; else -> "t_mouth"
    }

    private fun startCalibration() {
        if (screen == Screen.CALIB) return
        calibSteps.clear(); calibSteps.addAll(stepsFor(method)); calibRaw.clear()
        val col = column()
        val l = tv("", 28f, cWarn, true).apply { gravity = Gravity.CENTER }
        val i = tv("", 20f).apply { gravity = Gravity.CENTER }
        col.addSpaced(l, 20); col.addSpaced(i)
        val btns = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        btns.addSpaced(bigButton(I18n.t("retry"), cBlue) { calibIdx = 0; calibRaw.clear(); runCalibStep() })
        btns.addSpaced(bigButton(I18n.t("other_method"), cCard) { showChooseMethod() })
        setPage(scroll(col), I18n.t("calib_title"))
        eyesLabelInto(col)
        col.addSpaced(btns, 20)
        calibLabel = l; calibInfo = i; calibButtons = btns
        screen = Screen.CALIB
        calibIdx = 0
        if (calibSteps.isEmpty()) finishSetup() else main.postDelayed({ runCalibStep() }, 800)
    }

    private fun eyesLabelInto(col: LinearLayout) {
        val ev = tv("👁️   👁️", 40f).apply { gravity = Gravity.CENTER }
        col.addSpaced(ev, 20)
        eyesView = ev
    }

    private fun runCalibStep() {
        if (screen != Screen.CALIB) return
        calibButtons?.visibility = View.GONE
        val step = calibSteps[calibIdx]
        calibLabel?.text = I18n.t(testKey(step))
        calibInfo?.text = I18n.t("calib_wait")
        speak(I18n.t(testKey(step)))
        calibStart = SystemClock.uptimeMillis() + 900
        cbN = 0; cbA = 0f; cbB = 0f; cbSince = 0L; cbSide = null
        calibActive = true
        val my = calibStart
        main.postDelayed({
            if (screen == Screen.CALIB && calibActive && calibStart == my) {
                calibActive = false
                calibInfo?.text = I18n.t("calib_fail")
                calibButtons?.visibility = View.VISIBLE
            }
        }, 10_000)
    }

    private fun calibEvent(raw: Raw, dur: Long) {
        if (!calibActive || SystemClock.uptimeMillis() < calibStart) return
        val step = calibSteps.getOrNull(calibIdx) ?: return
        if (step == "BLINK" || step.startsWith("WINK")) return // olhos: medidos direto pelos sinais (calibSignals)
        val ok = when (step) {
            "HEAD_R", "HEAD_L" -> (raw == Raw.HEAD_POS || raw == Raw.HEAD_NEG) && dur >= 150
            "BROW" -> raw == Raw.BROW && dur >= 200
            else -> raw == Raw.MOUTH && dur >= 200
        }
        if (ok) calibSuccess(step, raw)
    }

    // ---- olhos: cada olho tem a sua medida (alguns olhos fecham menos que o outro) ----
    private var cbN = 0
    private var cbA = 0f
    private var cbB = 0f
    private var cbSince = 0L
    private var cbSide: Raw? = null
    private var cbPeakA = 0f
    private var cbPeakB = 0f

    private fun calibSignals(s: Signals, now: Long) {
        if (!calibActive || !s.face) return
        val step = calibSteps.getOrNull(calibIdx) ?: return
        if (step != "BLINK" && !step.startsWith("WINK")) return
        if (now < calibStart) {
            // olhos abertos: medida de base de cada olho
            cbA = (cbA * cbN + s.eyeA) / (cbN + 1); cbB = (cbB * cbN + s.eyeB) / (cbN + 1); cbN++
            cbSince = 0L; cbSide = null; cbPeakA = 0f; cbPeakB = 0f
            return
        }
        val da = s.eyeA - cbA
        val db = s.eyeB - cbB
        val side: Raw? = if (step == "BLINK") {
            if (da > 0.2f && db > 0.2f) Raw.BOTH else null
        } else when {
            da > 0.15f && da - db > 0.1f -> Raw.EYE_A
            db > 0.15f && db - da > 0.1f -> Raw.EYE_B
            else -> null
        }
        if (side == null || side != cbSide) {
            cbSide = side; cbSince = if (side != null) now else 0L
            cbPeakA = s.eyeA; cbPeakB = s.eyeB
            return
        }
        cbPeakA = maxOf(cbPeakA, s.eyeA); cbPeakB = maxOf(cbPeakB, s.eyeB)
        if (now - cbSince >= 220) {
            val e = prefs.edit()
            fun thr(base: Float, peak: Float) = (base + (peak - base) * 0.5f).coerceIn(0.12f, 0.85f)
            when (side) {
                Raw.BOTH -> { e.putFloat("thrA", thr(cbA, cbPeakA)); e.putFloat("thrB", thr(cbB, cbPeakB)) }
                Raw.EYE_A -> e.putFloat("thrA", thr(cbA, cbPeakA))
                else -> e.putFloat("thrB", thr(cbB, cbPeakB))
            }
            e.apply()
            Controls.applyEyeThresholds(prefs, gestures)
            calibSuccess(step, side)
        }
    }

    private fun calibSuccess(step: String, raw: Raw) {
        calibActive = false
        calibRaw[step] = raw
        // um olho / cabeça: os dois lados precisam ser diferentes
        if ((step == "WINK_L" && calibRaw["WINK_R"] == raw) || (step == "HEAD_L" && calibRaw["HEAD_R"] == raw)) {
            calibInfo?.text = I18n.t("same_eye")
            calibButtons?.visibility = View.VISIBLE
            return
        }
        calibInfo?.text = I18n.t("calib_ok")
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
        speak(I18n.t("good_job").replace("👏", ""))
        calibIdx++
        if (calibIdx >= calibSteps.size) {
            calibRaw["WINK_R"]?.let { rightEye = it }
            calibRaw["HEAD_R"]?.let { headRight = it }
            prefs.edit().putString("rightEye", rightEye.name).putString("headRight", headRight.name).apply()
            PhoneControlService.instance?.reloadSettings()
            main.postDelayed({ finishSetup() }, 1400)
        } else main.postDelayed({ runCalibStep() }, 1600)
    }

    private fun finishSetup() {
        prefs.edit().putBoolean("setup", true).putString("method", method.name).apply()
        showTutorial()
    }

    /** Instruções claras do jeito escolhido. */
    private fun showTutorial() {
        val col = column()
        col.addSpaced(tv(I18n.t("m_" + mkey()), 22f, cBlue, true))
        col.addSpaced(tv(I18n.t("tut_" + mkey()), 20f), 16)
        col.addSpaced(bigButton(I18n.t("start"), cLit) { showMain() }, 24)
        setPage(scroll(col), I18n.t("tut_title"))
        screen = Screen.TUTORIAL
        speak(I18n.t("tut_" + mkey()).replace("\n", " "))
    }

    // ================================================================
    // TELAS DE COMUNICAÇÃO (com a luz)
    private fun gridPage(title: String, rows: List<List<Item>>, header: View? = null, back: (() -> Unit)?) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header?.let { col.addView(it) }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val views = ArrayList<List<TextView>>()
        val touch = method == Method.TOUCH
        for (row in rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 3.dp(), 0, 3.dp()) }
            val vs = ArrayList<TextView>()
            for (item in row) {
                val v = TextView(this).apply {
                    text = item.label; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD); maxLines = 3
                    setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 12, 34, 1, TypedValue.COMPLEX_UNIT_SP)
                    background = box(item.color, 14)
                    if (touch) setOnClickListener { perform(item) }
                }
                vs.add(v)
                line.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(3.dp(), 0, 3.dp(), 0) })
            }
            views.add(vs)
            grid.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // legenda fixa: como escolher
        col.addView(TextView(this).apply {
            text = I18n.t("leg_" + mkey())
            setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = box(panel, 12)
            setPadding(8.dp(), 10.dp(), 8.dp(), 10.dp())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 6.dp() })
        setPage(col, title, if (resting) I18n.t("rest_on") else "")
        gridItems.addAll(rows)
        gridViews.addAll(views)
        rowMode = rows.size > 1 && rows.sumOf { it.size } > 6
        scanOn = method != Method.TOUCH
        onBack = back
        holdUntil = SystemClock.uptimeMillis() + 1000
        render()
    }

    private fun backItem(to: () -> Unit) = Item(I18n.t("back"), cCard, to)

    private fun showMain() {
        val name = prefs.getString("name", "") ?: ""
        val hello = I18n.t("hello").replace("{name}", if (name.isEmpty()) "" else ", $name")
        val rows = listOf(
            listOf(Item(I18n.t("cat_sos"), cRed) { startSos() }, Item(I18n.t("cat_pain"), cBlue) { showPainBody() }),
            listOf(Item(I18n.t("cat_urgent"), cBlue) { showList("cat_urgent", I18n.urgent, sos = true) },
                Item(I18n.t("cat_body"), cBlue) { showList("cat_body", I18n.body) }),
            listOf(Item(I18n.t("cat_talk"), cBlue) { showList("cat_talk", I18n.talk) },
                Item(I18n.t("cat_family"), cBlue) { showList("cat_family", I18n.family) }),
            listOf(Item(I18n.t("cat_routine"), cBlue) { showList("cat_routine", I18n.routine) },
                Item(I18n.t("cat_write"), cPurple) { showKeyboard() }),
            listOf(Item(I18n.t("cat_settings"), cCard) { showQuickSettings() })
        )
        gridPage(hello, rows, back = null)
        screen = Screen.MAIN
    }

    private fun showList(titleKey: String, keys: List<String>, sos: Boolean = false) {
        val items = ArrayList<Item>()
        if (sos) items.add(Item(I18n.t("cat_sos"), cRed) { startSos() })
        for (k in keys) {
            val txt = I18n.t(k)
            items.add(Item(txt, cBlue) { say(txt) })
        }
        items.add(backItem { showMain() })
        gridPage(I18n.t(titleKey), items.chunked(2), back = { showMain() })
        screen = Screen.LIST
    }

    private fun showPainBody() {
        val items = I18n.bodyParts.map { k ->
            Item(I18n.t("bpl" + k.substring(2)), cBlue) { showPainLevel(k) }
        } + backItem { showMain() }
        gridPage(I18n.t("pain_where"), items.chunked(3), back = { showMain() })
        screen = Screen.LIST
    }

    private fun showPainLevel(part: String) {
        fun lvl(n: Int): Item {
            val c = when { n <= 3 -> Color.parseColor("#15803D"); n <= 6 -> Color.parseColor("#CA8A04"); else -> cRed }
            val word = when { n == 0 -> ""; n <= 3 -> I18n.t("lvl_light"); n <= 6 -> I18n.t("lvl_mid"); else -> I18n.t("lvl_strong") }
            return Item(if (word.isEmpty()) "$n" else "$n\n$word", c) {
                say(I18n.t("pain_sentence").replace("{part}", I18n.t(part)).replace("{n}", "$n"))
            }
        }
        val rows = listOf(
            (0..3).map { lvl(it) },
            (4..7).map { lvl(it) },
            (8..10).map { lvl(it) } + backItem { showPainBody() }
        )
        gridPage(I18n.t("pain_level"), rows, back = { showPainBody() })
        screen = Screen.LIST
    }

    // ---------------- teclado ----------------
    private fun letterRows(): List<String> = when (I18n.lang) {
        "es" -> listOf("ABCDEF", "GHIJKL", "MNÑOPQ", "RSTUVW", "XYZÁÉÍÓÚ")
        "en" -> listOf("ABCDEF", "GHIJKL", "MNOPQR", "STUVWX", "YZ'.?")
        else -> listOf("ABCDEF", "GHIJKL", "MNOPQR", "STUVWX", "YZÇÃÉÕ")
    }

    private fun showKeyboard() {
        val tvTyped = TextView(this).apply {
            setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            background = box(panel, 12)
            setPadding(12.dp(), 8.dp(), 12.dp(), 8.dp()); minHeight = 54.dp()
            hint = I18n.t("typed_hint"); setHintTextColor(sub)
            text = typed.toString()
        }
        val sug = computeSuggestions()
        val rows = ArrayList<List<Item>>()
        if (sug.isNotEmpty()) rows.add(sug.map { w -> Item(w, cTeal) { chooseWord(w) } })
        for (r in letterRows()) rows.add(r.map { ch -> Item(ch.toString(), cCard) { typeChar(ch.toString()) } })
        rows.add(listOf(
            Item(I18n.t("kb_space"), cPurple) { typeSpace() },
            Item(I18n.t("kb_del"), cPurple) { if (typed.isNotEmpty()) typed.setLength(typed.length - 1); refreshKeyboard() },
            Item(I18n.t("kb_speak"), cLit) { learnPartial(); say(typed.toString()) },
            Item(I18n.t("kb_clear"), cPurple) { typed.setLength(0); refreshKeyboard() },
            backItem { composeMode = false; showMain() }
        ))
        if (composeMode) rows.add(0, listOf(Item(I18n.t("kb_insert"), cLit) { insertIntoApp() }))
        gridPage(I18n.t("cat_write"), rows, tvTyped, back = { showMain() })
        screen = Screen.KEYBOARD
    }

    private fun refreshKeyboard() { main.post { if (screen == Screen.KEYBOARD) showKeyboard() } }

    private fun typeChar(c: String) { typed.append(c); refreshKeyboard() }

    private fun typeSpace() {
        learnPartial()
        if (typed.isNotEmpty() && !typed.endsWith(" ")) typed.append(" ")
        refreshKeyboard()
    }

    private fun partial(): String = typed.substring(typed.lastIndexOf(" ") + 1)

    private fun chooseWord(w: String) {
        typed.setLength(typed.length - partial().length)
        typed.append(w).append(" ")
        learn(w)
        refreshKeyboard()
    }

    private fun learnPartial() = learn(partial())

    private fun learned(): MutableMap<String, Int> {
        val m = HashMap<String, Int>()
        prefs.getString("learned_${I18n.lang}", "")?.split(";")?.forEach {
            val p = it.split("="); if (p.size == 2) m[p[0]] = p[1].toIntOrNull() ?: 0
        }
        return m
    }

    private fun learn(w0: String) {
        val w = w0.trim().uppercase()
        if (w.length < 2) return
        val m = learned()
        m[w] = (m[w] ?: 0) + 1
        prefs.edit().putString("learned_${I18n.lang}", m.entries.sortedByDescending { it.value }.take(300).joinToString(";") { "${it.key}=${it.value}" }).apply()
    }

    private fun computeSuggestions(): List<String> {
        val p = Words.norm(partial())
        val out = ArrayList<String>()
        if (p.isEmpty()) {
            val t = typed.toString().trimEnd()
            val prev = if (t.isEmpty()) "" else Words.norm(t.substring(t.lastIndexOf(" ") + 1))
            Words.next(I18n.lang)[prev]?.let { out.addAll(it) }
        } else {
            val cand = learned().entries.sortedByDescending { it.value }.map { it.key } + Words.list(I18n.lang)
            for (w in cand) {
                val n = Words.norm(w)
                if (n.startsWith(p) && n != p && out.none { Words.norm(it) == n }) out.add(w)
                if (out.size >= 4) break
            }
        }
        return out.take(4)
    }

    // ================================================================
    // PRATICAR (aberto pelos ajustes)
    private var practiceTarget: String? = null
    private var practiceStars = 0
    private var practiceLabel: TextView? = null
    private var practiceScore: TextView? = null
    private var practiceStart = 0L

    private fun practiceMoves(): List<String> =
        stepsFor(method).ifEmpty { listOf("BLINK", "WINK_R", "WINK_L") }

    private fun showPractice() {
        val col = column()
        col.addSpaced(tv(I18n.t("practice_intro"), 16f, sub))
        val pl = tv("", 28f, cWarn, true).apply { gravity = Gravity.CENTER }
        val ps = tv("", 20f).apply { gravity = Gravity.CENTER }
        col.addSpaced(pl, 16); col.addSpaced(ps)
        val stop = bigButton(I18n.t("practice_stop"), cCard) { showSettings() }
        setPage(scroll(col), I18n.t("practice_title"))
        eyesLabelInto(col)
        col.addSpaced(stop, 20)
        practiceLabel = pl; practiceScore = ps
        screen = Screen.PRACTICE
        practiceStars = 0
        practiceTarget = null
        main.postDelayed({ nextPractice() }, 1200)
    }

    private fun nextPractice() {
        if (screen != Screen.PRACTICE) return
        val t = practiceMoves().random()
        practiceTarget = t
        practiceStart = SystemClock.uptimeMillis() + 500
        practiceLabel?.text = I18n.t(testKey(t))
        practiceScore?.text = "⭐ $practiceStars"
        speak(I18n.t(testKey(t)))
        val my = practiceStart
        main.postDelayed({
            if (screen == Screen.PRACTICE && practiceStart == my && practiceTarget != null) {
                practiceTarget = null
                practiceScore?.text = I18n.t("try_again")
                main.postDelayed({ nextPractice() }, 1500)
            }
        }, 9000)
    }

    private fun practiceEvent(raw: Raw, dur: Long) {
        val t = practiceTarget ?: return
        if (SystemClock.uptimeMillis() < practiceStart || dur < 200) return
        val expected = when (t) {
            "BLINK" -> Raw.BOTH; "WINK_R" -> rightEye; "WINK_L" -> leftEye()
            "HEAD_R" -> headRight; "HEAD_L" -> headLeft(); "BROW" -> Raw.BROW; else -> Raw.MOUTH
        }
        if (raw == expected) {
            practiceTarget = null
            practiceStars++
            practiceScore?.text = I18n.t("good_job")
            tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            main.postDelayed({ nextPractice() }, 1300)
        }
    }

    // ================================================================
    // AJUSTES RÁPIDOS (a própria pessoa muda com os olhos)
    private fun showQuickSettings() {
        val info = I18n.t("set_speed").replace("{v}", "%.1f".format(stepMs / 1000f)) +
            if (method != Method.TOUCH) "  •  " + I18n.t("set_hold").replace("{v}", "%.2f".format(holdMs() / 1000f)) else ""
        val items = listOf(
            Item(I18n.t("qs_slower"), cBlue) { stepMs = (stepMs + 250).coerceAtMost(5000); save(); showQuickSettings() },
            Item(I18n.t("qs_faster"), cBlue) { stepMs = (stepMs - 250).coerceAtLeast(500); save(); showQuickSettings() },
            Item(I18n.t("qs_longer"), cBlue) { prefs.edit().putLong("hold_$method", (holdMs() + 100).coerceAtMost(2500)).apply(); showQuickSettings() },
            Item(I18n.t("qs_shorter"), cBlue) { prefs.edit().putLong("hold_$method", (holdMs() - 100).coerceAtLeast(150)).apply(); showQuickSettings() },
            Item(I18n.t("qs_audio") + ": " + I18n.t(if (audio) "on" else "off"), cTeal) { audio = !audio; save(); showQuickSettings() },
            Item(I18n.t("qs_theme"), cTeal) { dark = !dark; prefs.edit().putBoolean("dark", dark).putString("reopen", "quick").apply(); recreate() },
            Item(I18n.t("qs_phone"), cPurple) { showPhoneControl() },
            backItem { showMain() }
        )
        gridPage(I18n.t("cat_settings"), items.chunked(2), back = { showMain() })
        status.text = info
        screen = Screen.LIST
    }

    /** Explica o controle do celular e leva às configurações do Android. */
    private fun showPhoneControl() {
        val col = column()
        val on = PhoneControlService.isEnabled(this)
        col.addSpaced(tv(if (on) I18n.t("pc_on") else I18n.t("pc_off"), 20f, if (on) cLit else cWarn, true))
        val c1 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(panel, 12); setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp()) }
        c1.addView(tv(I18n.t("pc_body"), 16f))
        col.addSpaced(c1)
        val c2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(panel, 12); setPadding(14.dp(), 12.dp(), 14.dp(), 12.dp()) }
        c2.addView(tv(I18n.t("pc_steps"), 16f))
        col.addSpaced(c2)
        col.addSpaced(bigButton(I18n.t("pc_open"), cLit) {
            prefs.edit().putBoolean("pcConsent", true).apply()
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) {}
        }, 16)
        col.addSpaced(bigButton(I18n.t("pc_not_now"), cCard) { showMain() })
        setPage(scroll(col), I18n.t("pc_title"))
        screen = Screen.SETTINGS
    }

    private fun insertIntoApp() {
        val text = typed.toString().trim()
        val ok = PhoneControlService.instance?.insertText(text) == true
        composeMode = false
        if (ok) { typed.setLength(0); showMain(); moveTaskToBack(true) }
        else status.text = I18n.t("pc_off")
    }

    // ================================================================
    // AJUSTES DO RESPONSÁVEL
    private fun halfRow(a: Button, b: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp() })
        addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 4.dp() })
    }

    private fun showSettings() {
        stopSos()
        val col = column()
        col.addSpaced(bigButton(I18n.t("set_method") + ": " + I18n.t("m_" + mkey())) { showChooseMethod() })
        if (method != Method.TOUCH) col.addSpaced(bigButton(I18n.t("set_calib")) { showPosition() })
        col.addSpaced(bigButton(I18n.t("set_help")) { showTutorial() })
        col.addSpaced(tv(I18n.t("set_speed").replace("{v}", "%.1f".format(stepMs / 1000f)), 16f, sub), 16)
        col.addSpaced(halfRow(
            bigButton(I18n.t("slower"), cCard) { stepMs = (stepMs + 250).coerceAtMost(5000); save(); showSettings() },
            bigButton(I18n.t("faster"), cCard) { stepMs = (stepMs - 250).coerceAtLeast(500); save(); showSettings() }
        ), 4)
        if (method != Method.TOUCH) {
            col.addSpaced(tv(I18n.t("set_hold").replace("{v}", "%.2f".format(holdMs() / 1000f)), 16f, sub), 16)
            col.addSpaced(halfRow(
                bigButton(I18n.t("shorter"), cCard) { prefs.edit().putLong("hold_$method", (holdMs() - 100).coerceAtLeast(150)).apply(); showSettings() },
                bigButton(I18n.t("longer"), cCard) { prefs.edit().putLong("hold_$method", (holdMs() + 100).coerceAtMost(2500)).apply(); showSettings() }
            ), 4)
        }
        col.addSpaced(bigButton(I18n.t("set_theme").replace("{v}", I18n.t(if (dark) "th_dark" else "th_light")), cCard) {
            dark = !dark
            prefs.edit().putBoolean("dark", dark).putBoolean("openSettings", true).apply()
            recreate()
        }, 16)
        col.addSpaced(bigButton(I18n.t("qs_flash").replace("{v}", I18n.t(if (flash) "on" else "off")), cCard) {
            flash = !flash; prefs.edit().putBoolean("flash", flash).apply(); showSettings()
        })
        col.addSpaced(bigButton(I18n.t("qs_phone"), cPurple) { showPhoneControl() })
        col.addSpaced(bigButton(I18n.t("set_audio").replace("{v}", I18n.t(if (audio) "on" else "off")), cCard) { audio = !audio; save(); showSettings() })
        col.addSpaced(bigButton(I18n.t("set_practice"), cTeal) { showPractice() })
        col.addSpaced(bigButton(I18n.t("set_lang") + "  ${I18n.region.flag}", cCard) { showRegion() })
        col.addSpaced(bigButton(I18n.t("set_disclaimer"), cCard) { showDisclaimer(true) })
        col.addSpaced(bigButton(I18n.t("close"), cLit) { showMain() }, 16)
        setPage(scroll(col), I18n.t("settings_title"))
        screen = Screen.SETTINGS
    }

    private fun save() {
        prefs.edit().putLong("stepMs", stepMs).putBoolean("audio", audio).apply()
    }

    // ================================================================
    // A LUZ (varredura)
    private fun resetScan() { level = 0; sr = -1; sc = -1; si = -1; colLoops = 0; lastStep = 0L }

    private fun total() = gridItems.sumOf { it.size }

    private fun linearPos(i: Int): Pair<Int, Int> {
        var k = i
        for ((r, row) in gridItems.withIndex()) { if (k < row.size) return Pair(r, k); k -= row.size }
        return Pair(0, 0)
    }

    private fun advance() {
        if (gridItems.isEmpty()) return
        if (rowMode) {
            if (level == 0) sr = (sr + 1) % gridItems.size
            else {
                sc++
                if (sc > gridItems[sr].size) { sc = 0; colLoops++ }
                if (colLoops >= 2) { level = 0; sc = -1 }
            }
        } else si = (si + 1) % total()
        render()
        if (audio) speakQuiet(currentLabel())
    }

    private fun currentLabel(): String {
        val raw = when {
            rowMode && level == 0 && sr >= 0 -> gridItems[sr].joinToString(", ") { it.label }
            rowMode && level == 1 && sr >= 0 -> if (sc >= gridItems[sr].size) I18n.t("back") else gridItems[sr][sc].label
            !rowMode && si >= 0 -> linearPos(si).let { gridItems[it.first][it.second].label }
            else -> ""
        }
        return raw.replace(Regex("[^\\p{L}\\p{N}\\s,.?!'¿¡]"), " ").replace("\n", " ").trim()
    }

    private fun selectScan() {
        if (gridItems.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (rowMode) {
            if (level == 0) {
                if (sr < 0) return
                level = 1; sc = 0; colLoops = 0; lastStep = now
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
                render()
                if (audio) speakQuiet(currentLabel())
            } else {
                if (sc >= gridItems[sr].size) { level = 0; sc = -1; render(); return }
                perform(gridItems[sr][sc])
            }
        } else {
            if (si < 0) return
            val (r, c) = linearPos(si)
            perform(gridItems[r][c])
        }
    }

    private fun backScan() {
        if (rowMode && level == 1) { level = 0; sc = -1; render(); return }
        onBack?.invoke()
    }

    private fun perform(item: Item) {
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 100)
        resetScan()
        holdUntil = SystemClock.uptimeMillis() + 1000
        item.action()
        render()
    }

    private fun render() {
        for ((r, row) in gridViews.withIndex()) {
            if (r >= gridItems.size) break
            for ((c, v) in row.withIndex()) {
                val item = gridItems[r][c]
                val color = when {
                    rowMode && level == 0 && r == sr -> cRowLit
                    rowMode && level == 1 && r == sr && c == sc -> cLit
                    rowMode && level == 1 && r == sr -> cCellDim
                    !rowMode && si >= 0 && linearPos(si) == Pair(r, c) -> cLit
                    else -> item.color
                }
                v.background = box(color, 14)
                v.setTextColor(if (color == cRowLit) Color.BLACK else Color.WHITE)
            }
        }
        if (rowMode && level == 1 && sr >= 0 && sc >= gridItems[sr].size) status.text = I18n.t("back")
        else if (status.text.toString() == I18n.t("back")) status.text = ""
    }

    // ================================================================
    // FALA, SOCORRO, DESCANSO
    private fun speak(s: String) {
        val t = s.trim(); if (t.isEmpty()) return
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "f")
    }

    private fun speakQuiet(s: String) {
        if (s.isEmpty()) return
        tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "q")
    }

    private fun say(s: String) {
        val t = s.trim(); if (t.isEmpty()) return
        status.text = "🔊 $t"
        speak(if (screen == Screen.KEYBOARD) t.lowercase(I18n.locale()) else t)
    }

    private fun startSos() {
        sosActive = true
        sosUntil = SystemClock.uptimeMillis() + 60_000
        sosBox.removeAllViews()
        sosBox.addView(tv(I18n.t("sos_on"), 22f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
        sosBox.addView(tv(I18n.t("sos_call"), 16f, Color.WHITE).apply { gravity = Gravity.CENTER })
        sosBox.addView(bigButton(I18n.t("sos_stop"), cRed) { stopSos() })
        sosBox.visibility = View.VISIBLE
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) { }
        if (alarmTone == null) alarmTone = try { ToneGenerator(AudioManager.STREAM_ALARM, 100) } catch (e: Exception) { null }
        lastBeep = 0L; lastSosSpeech = 0L
    }

    private fun sosTick(now: Long) {
        if (now > sosUntil) { stopSos(); return }
        if (flash) root.setBackgroundColor(if ((now / 800) % 2 == 0L) cRed else bg) else root.setBackgroundColor(cRed)
        if (now - lastBeep > 1200) { lastBeep = now; alarmTone?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 1000) }
        if (now - lastSosSpeech > 6000) {
            lastSosSpeech = now
            val who = prefs.getString("name", "") ?: ""
            speak(if (who.isEmpty()) I18n.t("sos_speech") else I18n.t("sos_speech_name").replace("{who}", who))
        }
    }

    private fun stopSos() {
        if (!sosActive) return
        sosActive = false
        alarmTone?.stopTone()
        tts?.stop()
        sosBox.visibility = View.GONE
        root.setBackgroundColor(bg)
        holdUntil = SystemClock.uptimeMillis() + 1500
    }

    // ================================================================
    // SINAIS DA CÂMERA E EVENTOS
    private fun onSignals(s: Signals) {
        val now = SystemClock.uptimeMillis()
        if (s.face) faceSeenAt = now
        val advice = when {
            s.light < 50f -> I18n.t("pos_light")
            s.light > 215f -> I18n.t("pos_bright")
            !s.face -> I18n.t("pos_noface")
            s.faceW < 0.28f -> I18n.t("pos_closer")
            s.faceW > 0.78f -> I18n.t("pos_farther")
            s.cx < 0.3f || s.cx > 0.7f -> I18n.t("pos_center")
            s.cy < 0.25f || s.cy > 0.75f -> I18n.t("pos_height")
            else -> ""
        }
        val showWarn = advice.isNotEmpty() && method != Method.TOUCH && screen !in listOf(Screen.REGION, Screen.DISCLAIMER, Screen.PROFILE, Screen.METHOD, Screen.SETTINGS)
        posView.text = advice
        posView.visibility = if (showWarn) View.VISIBLE else View.GONE
        if (screen == Screen.POSITION) {
            posLabel?.text = if (advice.isEmpty()) I18n.t("pos_ok") else advice
            posLabel?.setTextColor(if (advice.isEmpty()) cLit else cWarn)
            if (advice.isEmpty()) {
                if (posOkSince == 0L) posOkSince = now
                if (now - posOkSince > 2000) { posOkSince = 0L; startCalibration() }
            } else posOkSince = 0L
        }
        // olhos ao vivo (teste e prática), como num espelho
        eyesView?.let { ev ->
            if (!s.face) ev.text = "🙂 ?"
            else {
                val r = if (rightEye == Raw.EYE_A) s.eyeA else s.eyeB
                val l = if (rightEye == Raw.EYE_A) s.eyeB else s.eyeA
                val tr = (if (rightEye == Raw.EYE_A) gestures.thrA else gestures.thrB) ?: 0.5f
                val tl = (if (rightEye == Raw.EYE_A) gestures.thrB else gestures.thrA) ?: 0.5f
                ev.text = (if (r > tr) "➖" else "👁️") + "   " + (if (l > tl) "➖" else "👁️")
            }
        }
        gestures.update(s, now)
        if (screen == Screen.CALIB) calibSignals(s, now)

        val act = gestures.active(now)
        val h = holdMs().coerceAtLeast(150)
        holdBar.progress = if (act == null || method == Method.TOUCH) 0 else ((act.second * 100) / h).toInt().coerceAtMost(100)

        // descanso: olhos fechados por mais de 5 s nos modos de olho
        if ((method == Method.BLINK || method == Method.WINK) && !resting && gestures.eyesClosedFor(now) > 5000 &&
            (screen == Screen.MAIN || screen == Screen.LIST || screen == Screen.KEYBOARD)) {
            resting = true
            resetScan(); render()
            status.text = I18n.t("rest_on")
        }
    }

    private fun onRaw(raw: Raw, dur: Long) {
        when (screen) {
            Screen.CALIB -> { calibEvent(raw, dur); return }
            Screen.PRACTICE -> { practiceEvent(raw, dur); return }
            Screen.MAIN, Screen.LIST, Screen.KEYBOARD -> {}
            else -> return
        }
        val action: String = Controls.action(prefs, raw, dur) ?: return

        if (sosActive) { if (action == "SEL") stopSos(); return }
        if (resting) {
            if (action == "SEL") { resting = false; status.text = ""; holdUntil = SystemClock.uptimeMillis() + 800 }
            return
        }
        if (SystemClock.uptimeMillis() < holdUntil) return
        when (action) {
            "SEL" -> selectScan()
            "NEXT" -> { lastStep = SystemClock.uptimeMillis(); advance() }
            "BACK" -> backScan()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, 100)
        }
    }

    // a luz anda sozinha em todos os modos (menos toque)
    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (sosActive) { sosTick(now); return }
        if (!scanOn || resting || method == Method.TOUCH) return
        if (now - faceSeenAt > 800) {
            if (sr != -1 || si != -1 || level != 0) { resetScan(); render() }
            status.text = I18n.t("st_noface")
            return
        }
        if (status.text.toString() == I18n.t("st_noface")) status.text = ""
        if (now < holdUntil) return
        val wait = if (rowMode && level == 1 && sc == 0) (stepMs * 1.4).toLong() else stepMs
        if (now - lastStep < wait) return
        lastStep = now
        advance()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        tts?.shutdown()
        tone?.release()
        alarmTone?.release()
    }
}
