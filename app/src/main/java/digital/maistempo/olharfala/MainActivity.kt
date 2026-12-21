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

enum class Method { TOUCH, BLINK, WINK, HEAD, BROW, MOUTH }

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("olharfala", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var tone: ToneGenerator? = null
    private var alarmTone: ToneGenerator? = null
    private var vision: Vision? = null
    private lateinit var gestures: Gestures

    // ---------- ajustes ----------
    private var method = Method.BLINK
    private var stepMs = 1400L
    private var audio = false
    private var rightEye = Raw.EYE_B
    private var headRight = Raw.HEAD_NEG
    private fun leftEye() = if (rightEye == Raw.EYE_A) Raw.EYE_B else Raw.EYE_A
    private fun headLeft() = if (headRight == Raw.HEAD_POS) Raw.HEAD_NEG else Raw.HEAD_POS
    private fun holdMs(m: Method = method): Long = prefs.getLong("hold_$m", when (m) {
        Method.BLINK -> 500L; Method.WINK -> 250L; Method.HEAD -> 300L
        Method.BROW -> 350L; Method.MOUTH -> 350L; Method.TOUCH -> 0L
    })

    // ---------- tela ----------
    private lateinit var root: LinearLayout
    private lateinit var preview: PreviewView
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var posView: TextView
    private lateinit var holdBar: ProgressBar
    private lateinit var content: FrameLayout
    private lateinit var sosBox: LinearLayout
    private var typedView: TextView? = null
    private var eyesView: TextView? = null

    private enum class Screen { REGION, DISCLAIMER, PROFILE, POSITION, ASSESS, RESULT, MAIN, LIST, KEYBOARD, PRACTICE, SETTINGS }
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
        buildShell()
        tts = TextToSpeech(this) { st -> if (st == TextToSpeech.SUCCESS) tts?.language = I18n.locale() }
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (e: Exception) { null }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startVision()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)

        when {
            !prefs.contains("region") -> showRegion()
            !prefs.getBoolean("accepted", false) -> showDisclaimer(false)
            !prefs.getBoolean("setup", false) -> showProfile()
            else -> showMain()
        }
        main.post(ticker)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startVision()
        else status.text = I18n.t("permission")
    }

    private fun startVision() {
        if (vision != null) return
        vision = Vision(this, preview) { s -> onSignals(s) }.also {
            it.onError = { e -> status.text = e }
            it.start()
        }
    }

    private fun loadPrefs() {
        val code = prefs.getString("region", "BR")
        I18n.region = I18n.regions.firstOrNull { it.code == code } ?: I18n.regions[0]
        I18n.female = prefs.getBoolean("female", false)
        method = try { Method.valueOf(prefs.getString("method", "BLINK")!!) } catch (e: Exception) { Method.BLINK }
        stepMs = prefs.getLong("stepMs", 1400L)
        audio = prefs.getBoolean("audio", false)
        rightEye = if (prefs.getString("rightEye", "EYE_B") == "EYE_A") Raw.EYE_A else Raw.EYE_B
        headRight = if (prefs.getString("headRight", "HEAD_NEG") == "HEAD_POS") Raw.HEAD_POS else Raw.HEAD_NEG
    }

    // ================================================================
    // Estrutura fixa: topo (câmera, avisos, ajustes) + conteúdo
    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun box(color: Int, r: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = r.dp().toFloat() }

    private val cBg = Color.parseColor("#0B1220")
    private val cCard = Color.parseColor("#1F2937")
    private val cBlue = Color.parseColor("#1E3A8A")
    private val cRed = Color.parseColor("#991B1B")
    private val cTeal = Color.parseColor("#134E4A")
    private val cPurple = Color.parseColor("#3B0764")
    private val cRowLit = Color.parseColor("#B45309")
    private val cCellDim = Color.parseColor("#78350F")
    private val cLit = Color.parseColor("#16A34A")

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            setPadding(6.dp(), 6.dp(), 6.dp(), 6.dp())
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        top.addView(preview, LinearLayout.LayoutParams(54.dp(), 72.dp()))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(8.dp(), 0, 4.dp(), 0) }
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTypeface(typeface, Typeface.BOLD)
        }
        status = TextView(this).apply { setTextColor(Color.parseColor("#D1D5DB")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        posView = TextView(this).apply { setTextColor(Color.parseColor("#F59E0B")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }
        holdBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        info.addView(titleView); info.addView(status); info.addView(posView)
        info.addView(holdBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 8.dp()))
        top.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val gear = Button(this).apply {
            text = "⚙️"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            background = box(cCard)
            setOnLongClickListener { if (prefs.getBoolean("setup", false)) showSettings(); true }
            setOnClickListener { status.text = I18n.t("settings_hint") }
        }
        top.addView(gear, LinearLayout.LayoutParams(48.dp(), 48.dp()))
        root.addView(top)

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
        typedView = null
        eyesView = null
        scanOn = false
        gridItems.clear(); gridViews.clear()
        onBack = null
        resetScan()
    }

    private fun tv(text: String, size: Float = 16f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 4.dp(), 0, 4.dp())
    }

    private fun bigButton(text: String, color: Int = cBlue, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        background = box(color)
        setPadding(10.dp(), 12.dp(), 10.dp(), 12.dp())
        setOnClickListener { onClick() }
    }

    private fun column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(4.dp(), 0, 4.dp(), 0) }

    private fun scroll(inner: View) = ScrollView(this).apply { addView(inner) }

    private fun LinearLayout.addSpaced(v: View) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 8.dp() })
    }

    // ================================================================
    // TELAS DE CONFIGURAÇÃO (feitas pelo responsável, por toque)
    private fun showRegion() {
        val col = column()
        col.addSpaced(tv("🌎 " + I18n.t("choose_region"), 18f, bold = true))
        for (r in I18n.regions) {
            col.addSpaced(bigButton("${r.flag}  ${r.name}  (${r.variant})") {
                I18n.region = r
                prefs.edit().putString("region", r.code).apply()
                tts?.language = I18n.locale()
                if (prefs.getBoolean("setup", false)) showSettings()
                else showDisclaimer(false)
            })
        }
        setPage(scroll(col), I18n.t("app_name"))
        screen = Screen.REGION
    }

    private fun showDisclaimer(fromSettings: Boolean) {
        val col = column()
        col.addSpaced(tv(I18n.t("disc_title"), 18f, Color.parseColor("#F59E0B"), true))
        col.addSpaced(tv(I18n.t("disc_body"), 15f))
        col.addSpaced(tv("• " + I18n.t(I18n.region.privacyKey), 15f))
        if (fromSettings) {
            col.addSpaced(bigButton(I18n.t("close")) { showSettings() })
        } else {
            val check = CheckBox(this).apply {
                text = I18n.t("disc_check"); setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            col.addSpaced(check)
            val go = bigButton(I18n.t("continue"), cLit) {
                if (check.isChecked) {
                    prefs.edit().putBoolean("accepted", true).putLong("acceptedAt", System.currentTimeMillis()).apply()
                    showProfile()
                }
            }
            go.isEnabled = false; go.alpha = 0.4f
            check.setOnCheckedChangeListener { _, c -> go.isEnabled = c; go.alpha = if (c) 1f else 0.4f }
            col.addSpaced(go)
        }
        setPage(scroll(col), I18n.t("app_name"))
        screen = Screen.DISCLAIMER
    }

    private val abilityKeys = listOf("ab_touch", "ab_head", "ab_blink", "ab_brow", "ab_mouth")

    private fun showProfile() {
        val col = column()
        col.addSpaced(tv(I18n.t("profile_title"), 18f, bold = true))
        val name = EditText(this).apply {
            hint = I18n.t("name_hint"); setText(prefs.getString("name", ""))
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        col.addSpaced(name)
        var group: RadioGroup? = null
        if (I18n.lang != "en") {
            col.addSpaced(tv(I18n.t("gender_q"), 15f))
            val g = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
            g.addView(RadioButton(this).apply { id = 1; text = I18n.t("gender_m"); setTextColor(Color.WHITE) })
            g.addView(RadioButton(this).apply { id = 2; text = I18n.t("gender_f"); setTextColor(Color.WHITE) })
            g.check(if (I18n.female) 2 else 1)
            col.addSpaced(g)
            group = g
        }
        col.addSpaced(tv(I18n.t("abilities_q"), 15f))
        val checks = abilityKeys.map { k ->
            CheckBox(this).apply {
                text = I18n.t(k); setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                isChecked = prefs.getBoolean(k, k != "ab_touch")
            }
        }
        checks.forEach { col.addSpaced(it) }
        col.addSpaced(bigButton(I18n.t("continue"), cLit) {
            val e = prefs.edit().putString("name", name.text.toString().trim())
            group?.let { I18n.female = it.checkedRadioButtonId == 2; e.putBoolean("female", I18n.female) }
            abilityKeys.forEachIndexed { i, k -> e.putBoolean(k, checks[i].isChecked) }
            e.apply()
            showPosition()
        })
        setPage(scroll(col), I18n.t("app_name"))
        screen = Screen.PROFILE
    }

    private var posLabel: TextView? = null

    private fun showPosition() {
        val col = column()
        col.addSpaced(tv(I18n.t("pos_title"), 18f, bold = true))
        col.addSpaced(tv(I18n.t("pos_tip"), 16f))
        posLabel = tv(I18n.t("pos_noface"), 22f, Color.parseColor("#F59E0B"), true)
        col.addSpaced(posLabel!!)
        col.addSpaced(bigButton(I18n.t("continue"), cLit) { startAssessment() })
        col.addSpaced(bigButton(I18n.t("skip"), cCard) { startAssessment() })
        setPage(scroll(col), I18n.t("app_name"))
        screen = Screen.POSITION
        posOkSince = 0L
    }

    // ================================================================
    // AVALIAÇÃO DOS MOVIMENTOS
    private data class Test(val id: String, val key: String)
    private val tests = ArrayList<Test>()
    private var testIdx = 0
    private var attempt = 0
    private var attemptStart = 0L
    private var attemptActive = false
    private val successes = HashMap<String, Int>()
    private val latency = HashMap<String, Long>()
    private val sideVotes = HashMap<String, HashMap<Raw, Int>>()
    private var assessLabel: TextView? = null
    private var assessInfo: TextView? = null

    private fun startAssessment() {
        if (screen == Screen.ASSESS) return
        tests.clear(); successes.clear(); latency.clear(); sideVotes.clear()
        if (prefs.getBoolean("ab_blink", true)) {
            tests.add(Test("BLINK", "t_blink")); tests.add(Test("WINK_R", "t_wink_r")); tests.add(Test("WINK_L", "t_wink_l"))
        }
        if (prefs.getBoolean("ab_head", true)) { tests.add(Test("HEAD_R", "t_head_r")); tests.add(Test("HEAD_L", "t_head_l")) }
        if (prefs.getBoolean("ab_brow", true)) tests.add(Test("BROW", "t_brow"))
        if (prefs.getBoolean("ab_mouth", true)) tests.add(Test("MOUTH", "t_mouth"))
        val col = column()
        col.addSpaced(tv(I18n.t("assess_intro"), 16f))
        assessLabel = tv("", 26f, Color.parseColor("#F59E0B"), true).apply { gravity = Gravity.CENTER }
        assessInfo = tv("", 18f).apply { gravity = Gravity.CENTER }
        col.addSpaced(assessLabel!!)
        col.addSpaced(assessInfo!!)
        val skipBtn = bigButton(I18n.t("skip"), cCard) { nextTest() }
        setPage(scroll(col), I18n.t("assess_title"))
        eyesLabelInto(col)
        col.addSpaced(skipBtn)
        screen = Screen.ASSESS
        testIdx = -1
        speak(I18n.t("assess_intro"))
        if (tests.isEmpty()) finishAssessment() else main.postDelayed({ nextTest() }, 3500)
    }

    private fun eyesLabelInto(col: LinearLayout) {
        col.addSpaced(tv(I18n.t("eyes_now"), 14f, Color.GRAY))
        val ev = tv("👁️   👁️", 40f).apply { gravity = Gravity.CENTER }
        col.addSpaced(ev)
        eyesView = ev
    }

    private fun nextTest() {
        if (screen != Screen.ASSESS) return
        testIdx++
        attempt = 0
        if (testIdx >= tests.size) { finishAssessment(); return }
        startAttempt()
    }

    private fun startAttempt() {
        if (screen != Screen.ASSESS || testIdx < 0 || testIdx >= tests.size) return
        val t = tests[testIdx]
        attempt++
        if (attempt > 3) { nextTest(); return }
        assessLabel?.text = I18n.t(t.key)
        assessInfo?.text = "${I18n.t("attempt")} $attempt/3"
        speak(I18n.t(t.key))
        attemptStart = SystemClock.uptimeMillis() + 600
        attemptActive = true
        val myTest = testIdx; val myAttempt = attempt
        main.postDelayed({
            if (screen == Screen.ASSESS && attemptActive && testIdx == myTest && attempt == myAttempt) {
                attemptActive = false
                assessInfo?.text = I18n.t("try_again")
                main.postDelayed({ if (testIdx == myTest && attempt == myAttempt) startAttempt() }, 1800)
            }
        }, 8000)
    }

    private fun assessEvent(raw: Raw, dur: Long) {
        if (!attemptActive) return
        val now = SystemClock.uptimeMillis()
        if (now < attemptStart) return
        val t = tests.getOrNull(testIdx) ?: return
        val ok = when (t.id) {
            "BLINK" -> raw == Raw.BOTH && dur >= 300
            "WINK_R", "WINK_L" -> (raw == Raw.EYE_A || raw == Raw.EYE_B) && dur >= 200
            "HEAD_R", "HEAD_L" -> (raw == Raw.HEAD_POS || raw == Raw.HEAD_NEG) && dur >= 150
            "BROW" -> raw == Raw.BROW && dur >= 200
            "MOUTH" -> raw == Raw.MOUTH && dur >= 200
            else -> false
        }
        if (!ok) return
        attemptActive = false
        successes[t.id] = (successes[t.id] ?: 0) + 1
        latency[t.id] = (latency[t.id] ?: 0L) + (now - attemptStart)
        val votes = sideVotes.getOrPut(t.id) { HashMap() }
        votes[raw] = (votes[raw] ?: 0) + 1
        assessInfo?.text = I18n.t("good_job")
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
        speak(I18n.t("good_job").replace("👏", ""))
        val myTest = testIdx; val myAttempt = attempt
        main.postDelayed({ if (testIdx == myTest && attempt == myAttempt) startAttempt() }, 1600)
    }

    private fun majority(id: String): Raw? = sideVotes[id]?.maxByOrNull { it.value }?.key

    private fun finishAssessment() {
        attemptActive = false
        // descobre qual olho / lado da cabeça é o direito da pessoa
        val wr = majority("WINK_R"); val wl = majority("WINK_L")
        var winkOk = false
        if (wr != null || wl != null) {
            rightEye = wr ?: if (wl == Raw.EYE_A) Raw.EYE_B else Raw.EYE_A
            winkOk = wr == null || wl == null || wr != wl
        }
        val hr = majority("HEAD_R"); val hl = majority("HEAD_L")
        var headOk = false
        if (hr != null || hl != null) {
            headRight = hr ?: if (hl == Raw.HEAD_POS) Raw.HEAD_NEG else Raw.HEAD_POS
            headOk = hr == null || hl == null || hr != hl
        }
        prefs.edit().putString("rightEye", rightEye.name).putString("headRight", headRight.name).apply()

        val score = HashMap<Method, Int>()
        score[Method.BLINK] = successes["BLINK"] ?: 0
        score[Method.WINK] = if (winkOk) minOf(successes["WINK_R"] ?: 0, successes["WINK_L"] ?: 0) else 0
        score[Method.HEAD] = if (headOk) minOf(successes["HEAD_R"] ?: 0, successes["HEAD_L"] ?: 0) else 0
        score[Method.BROW] = successes["BROW"] ?: 0
        score[Method.MOUTH] = successes["MOUTH"] ?: 0
        val e = prefs.edit()
        score.forEach { (m, s) -> e.putInt("score_$m", s) }
        e.apply()

        fun lat(vararg ids: String): Long {
            var sum = 0L; var n = 0
            for (id in ids) { sum += latency[id] ?: 0L; n += successes[id] ?: 0 }
            return if (n == 0) Long.MAX_VALUE else sum / n
        }
        val w = score[Method.WINK] ?: 0
        val h = score[Method.HEAD] ?: 0
        val rec: Method? = when {
            prefs.getBoolean("ab_touch", false) -> Method.TOUCH
            w >= 2 || h >= 2 -> {
                val lw = if (w >= 2) lat("WINK_R", "WINK_L") else Long.MAX_VALUE
                val lh = if (h >= 2) lat("HEAD_R", "HEAD_L") else Long.MAX_VALUE
                if (lw <= lh) Method.WINK else Method.HEAD
            }
            else -> listOf(Method.BLINK, Method.BROW, Method.MOUTH)
                .filter { (score[it] ?: 0) >= 2 }
                .maxByOrNull { (score[it] ?: 0) * 10 - if (it == Method.BLINK) 0 else 1 }
        }
        showResult(rec, score)
    }

    private fun methodCard(col: LinearLayout, m: Method, score: Int?, highlight: Boolean, recText: String, onUse: () -> Unit) {
        val stars = if (m == Method.TOUCH || score == null || score < 0) "" else "  " + "★".repeat(score) + "☆".repeat(3 - score)
        col.addSpaced(tv(I18n.t("m_" + m.name.lowercase()) + stars + recText, 17f, bold = true))
        col.addView(tv(I18n.t("md_" + m.name.lowercase()), 14f, Color.parseColor("#D1D5DB")))
        col.addView(bigButton(I18n.t("use_this"), if (highlight) cLit else cCard, onUse))
    }

    private fun showResult(rec: Method?, score: Map<Method, Int>) {
        val col = column()
        col.addSpaced(tv(if (rec != null) I18n.t("result_rec") else I18n.t("rec_none"), 16f))
        val chosen = rec ?: Method.TOUCH
        val order = Method.values().sortedBy { if (it == chosen) 0 else 1 }
        for (m in order) {
            methodCard(col, m, score[m], m == chosen, if (m == chosen) "   " + I18n.t("recommended") else "") { chooseMethod(m) }
        }
        setPage(scroll(col), I18n.t("result_title"))
        screen = Screen.RESULT
    }

    private fun chooseMethod(m: Method) {
        method = m
        prefs.edit().putString("method", m.name).putBoolean("setup", true).apply()
        showMain()
    }

    // ================================================================
    // TELAS DE COMUNICAÇÃO (com varredura)
    private fun statusForMethod(): String = when (method) {
        Method.TOUCH -> I18n.t("st_touch")
        Method.WINK, Method.HEAD -> I18n.t("st_two") + " " + I18n.t("md_" + method.name.lowercase())
        else -> I18n.t("st_auto")
    }

    private fun gridPage(title: String, rows: List<List<Item>>, header: View? = null, back: (() -> Unit)?) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header?.let { col.addView(it) }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val views = ArrayList<List<TextView>>()
        for (row in rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(2.dp(), 2.dp(), 2.dp(), 2.dp()) }
            val vs = ArrayList<TextView>()
            for (item in row) {
                val v = TextView(this).apply {
                    text = item.label; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD); maxLines = 3
                    setPadding(4.dp(), 4.dp(), 4.dp(), 4.dp())
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 10, 34, 1, TypedValue.COMPLEX_UNIT_SP)
                    background = box(item.color, 10)
                    setOnClickListener { perform(item) }
                }
                vs.add(v)
                line.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(3.dp(), 0, 3.dp(), 0) })
            }
            views.add(vs)
            grid.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setPage(col, title, if (resting) I18n.t("rest_on") else statusForMethod())
        gridItems.addAll(rows)
        gridViews.addAll(views)
        rowMode = rows.size > 1 && rows.sumOf { it.size } > 6
        scanOn = method != Method.TOUCH
        onBack = back
        holdUntil = SystemClock.uptimeMillis() + 800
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
            listOf(Item(I18n.t("cat_practice"), cTeal) { showPractice() })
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
            val c = when { n <= 3 -> Color.parseColor("#166534"); n <= 6 -> Color.parseColor("#A16207"); else -> Color.parseColor("#991B1B") }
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
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tvTyped = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            background = box(Color.parseColor("#111827"))
            setPadding(10.dp(), 6.dp(), 10.dp(), 6.dp()); minHeight = 52.dp()
            hint = I18n.t("typed_hint"); setHintTextColor(Color.GRAY)
            text = typed.toString()
        }
        head.addView(tvTyped)
        val sug = computeSuggestions()
        val rows = ArrayList<List<Item>>()
        if (sug.isNotEmpty()) rows.add(sug.map { w -> Item(w, cTeal) { chooseWord(w) } })
        for (r in letterRows()) rows.add(r.map { ch -> Item(ch.toString(), cCard) { typeChar(ch.toString()) } })
        rows.add(listOf(
            Item(I18n.t("kb_space"), cPurple) { typeSpace() },
            Item(I18n.t("kb_del"), cPurple) { if (typed.isNotEmpty()) typed.setLength(typed.length - 1); refreshKeyboard() },
            Item(I18n.t("kb_speak"), cLit) { learnPartial(); say(typed.toString()) },
            Item(I18n.t("kb_clear"), cPurple) { typed.setLength(0); refreshKeyboard() },
            backItem { showMain() }
        ))
        gridPage(I18n.t("cat_write"), rows, head, back = { showMain() })
        typedView = tvTyped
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
    // PRATICAR
    private var practiceTarget: String? = null
    private var practiceStars = 0
    private var practiceLabel: TextView? = null
    private var practiceScore: TextView? = null
    private var practiceStart = 0L

    private fun practiceMoves(): List<String> {
        val all = listOf("BLINK", "WINK_R", "WINK_L", "HEAD_R", "HEAD_L", "BROW", "MOUTH")
        val allowed = all.filter {
            when (it) {
                "BLINK", "WINK_R", "WINK_L" -> prefs.getBoolean("ab_blink", true)
                "HEAD_R", "HEAD_L" -> prefs.getBoolean("ab_head", true)
                "BROW" -> prefs.getBoolean("ab_brow", true)
                else -> prefs.getBoolean("ab_mouth", true)
            }
        }
        return allowed.ifEmpty { listOf("BLINK") }
    }

    private fun testKey(m: String) = when (m) {
        "BLINK" -> "t_blink"; "WINK_R" -> "t_wink_r"; "WINK_L" -> "t_wink_l"
        "HEAD_R" -> "t_head_r"; "HEAD_L" -> "t_head_l"; "BROW" -> "t_brow"; else -> "t_mouth"
    }

    private fun showPractice() {
        val col = column()
        col.addSpaced(tv(I18n.t("practice_intro"), 16f))
        val pl = tv("", 26f, Color.parseColor("#F59E0B"), true).apply { gravity = Gravity.CENTER }
        val ps = tv("", 18f).apply { gravity = Gravity.CENTER }
        col.addSpaced(pl); col.addSpaced(ps)
        val stats = practiceMoves().joinToString("\n") { m ->
            val ok = prefs.getInt("pr_ok_$m", 0); val n = prefs.getInt("pr_n_$m", 0)
            val pct = if (n == 0) "—" else "${ok * 100 / n}%"
            "${I18n.t(testKey(m))}: $pct"
        }
        val stop = bigButton(I18n.t("practice_stop"), cCard) { showMain() }
        setPage(scroll(col), I18n.t("practice_title"))
        eyesLabelInto(col)
        col.addSpaced(tv(stats, 13f, Color.GRAY))
        col.addSpaced(stop)
        practiceLabel = pl; practiceScore = ps
        screen = Screen.PRACTICE
        practiceStars = 0
        practiceTarget = null
        main.postDelayed({ nextPractice() }, 1500)
    }

    private fun nextPractice() {
        if (screen != Screen.PRACTICE) return
        val t = practiceMoves().random()
        practiceTarget = t
        practiceStart = SystemClock.uptimeMillis() + 500
        practiceLabel?.text = I18n.t(testKey(t))
        practiceScore?.text = I18n.t("practice_score").replace("{s}", "⭐".repeat(practiceStars.coerceAtMost(10)) + " ($practiceStars)")
        speak(I18n.t(testKey(t)))
        val my = practiceStart
        main.postDelayed({
            val target = practiceTarget
            if (screen == Screen.PRACTICE && practiceStart == my && target != null) {
                countPractice(target, false)
                practiceTarget = null
                practiceScore?.text = I18n.t("try_again")
                main.postDelayed({ nextPractice() }, 1500)
            }
        }, 9000)
    }

    private fun countPractice(m: String, ok: Boolean) {
        prefs.edit().putInt("pr_n_$m", prefs.getInt("pr_n_$m", 0) + 1)
            .putInt("pr_ok_$m", prefs.getInt("pr_ok_$m", 0) + if (ok) 1 else 0).apply()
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
            countPractice(t, true)
            practiceScore?.text = I18n.t("good_job")
            tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            main.postDelayed({ nextPractice() }, 1300)
        }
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
        col.addSpaced(bigButton(I18n.t("set_lang") + "  (${I18n.region.flag} ${I18n.region.name})") { showRegion() })
        col.addSpaced(bigButton(I18n.t("set_method") + ": " + I18n.t("m_" + method.name.lowercase())) { showMethodChooser() })
        col.addSpaced(bigButton(I18n.t("set_reassess")) { showProfile() })
        col.addSpaced(tv(I18n.t("set_speed").replace("{v}", "%.1f".format(stepMs / 1000f)), 15f))
        col.addSpaced(halfRow(
            bigButton(I18n.t("slower"), cCard) { stepMs = (stepMs + 250).coerceAtMost(5000); save(); showSettings() },
            bigButton(I18n.t("faster"), cCard) { stepMs = (stepMs - 250).coerceAtLeast(500); save(); showSettings() }
        ))
        if (method != Method.TOUCH) {
            col.addSpaced(tv(I18n.t("set_hold").replace("{v}", "%.2f".format(holdMs() / 1000f)), 15f))
            col.addSpaced(halfRow(
                bigButton(I18n.t("shorter"), cCard) { prefs.edit().putLong("hold_$method", (holdMs() - 100).coerceAtLeast(150)).apply(); showSettings() },
                bigButton(I18n.t("longer"), cCard) { prefs.edit().putLong("hold_$method", (holdMs() + 100).coerceAtMost(2500)).apply(); showSettings() }
            ))
        }
        col.addSpaced(bigButton(I18n.t("set_audio").replace("{v}", I18n.t(if (audio) "on" else "off"))) { audio = !audio; save(); showSettings() })
        col.addSpaced(bigButton(I18n.t("set_practice"), cTeal) { showPractice() })
        col.addSpaced(bigButton(I18n.t("set_disclaimer"), cCard) { showDisclaimer(true) })
        col.addSpaced(bigButton(I18n.t("close"), cLit) { showMain() })
        setPage(scroll(col), I18n.t("settings_title"))
        screen = Screen.SETTINGS
    }

    private fun showMethodChooser() {
        val col = column()
        for (m in Method.values()) {
            methodCard(col, m, prefs.getInt("score_$m", -1), m == method, "") { chooseMethod(m) }
        }
        col.addSpaced(bigButton(I18n.t("close"), cCard) { showSettings() })
        setPage(scroll(col), I18n.t("set_method"))
        screen = Screen.SETTINGS
    }

    private fun save() {
        prefs.edit().putLong("stepMs", stepMs).putBoolean("audio", audio).apply()
    }

    // ================================================================
    // VARREDURA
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
        holdUntil = SystemClock.uptimeMillis() + 900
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
                v.background = box(color, 10)
            }
        }
        if (rowMode && level == 1 && sr >= 0 && sc >= gridItems[sr].size) status.text = I18n.t("back")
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
        root.setBackgroundColor(if ((now / 400) % 2 == 0L) Color.parseColor("#B91C1C") else cBg)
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
        root.setBackgroundColor(cBg)
        holdUntil = SystemClock.uptimeMillis() + 1500
    }

    // ================================================================
    // SINAIS DA CÂMERA E EVENTOS
    private fun onSignals(s: Signals) {
        val now = SystemClock.uptimeMillis()
        if (s.face) faceSeenAt = now
        val advice = when {
            !s.face -> if (s.light < 50f) I18n.t("pos_light") else I18n.t("pos_noface")
            s.light < 50f -> I18n.t("pos_light")
            s.faceW < 0.28f -> I18n.t("pos_closer")
            s.faceW > 0.78f -> I18n.t("pos_farther")
            s.cx < 0.3f || s.cx > 0.7f -> I18n.t("pos_center")
            s.cy < 0.25f || s.cy > 0.75f -> I18n.t("pos_height")
            else -> ""
        }
        posView.text = if (advice.isEmpty()) I18n.t("pos_ok") else advice
        if (screen == Screen.POSITION) {
            posLabel?.text = if (advice.isEmpty()) I18n.t("pos_ok") else advice
            if (advice.isEmpty()) {
                if (posOkSince == 0L) posOkSince = now
                if (now - posOkSince > 2000) { posOkSince = 0L; startAssessment() }
            } else posOkSince = 0L
        }
        // olhos ao vivo (avaliação e prática), como num espelho
        eyesView?.let { ev ->
            if (!s.face) ev.text = "🙂 ?"
            else {
                val r = if (rightEye == Raw.EYE_A) s.eyeA else s.eyeB
                val l = if (rightEye == Raw.EYE_A) s.eyeB else s.eyeA
                ev.text = (if (r > 0.5f) "➖" else "👁️") + "   " + (if (l > 0.5f) "➖" else "👁️")
            }
        }
        gestures.update(s, now)

        val act = gestures.active(now)
        val h = holdMs().coerceAtLeast(150)
        holdBar.progress = if (act == null) 0 else ((act.second * 100) / h).toInt().coerceAtMost(100)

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
            Screen.ASSESS -> { assessEvent(raw, dur); return }
            Screen.PRACTICE -> { practiceEvent(raw, dur); return }
            Screen.MAIN, Screen.LIST, Screen.KEYBOARD -> {}
            else -> return
        }
        val hold = holdMs()
        val action: String = when (method) {
            Method.TOUCH -> null
            Method.BLINK -> if (raw == Raw.BOTH && dur in hold..3000) "SEL" else null
            Method.BROW -> if (raw == Raw.BROW && dur >= hold) "SEL" else null
            Method.MOUTH -> if (raw == Raw.MOUTH && dur >= hold) "SEL" else null
            Method.WINK -> when {
                raw == rightEye && dur in hold..3000 -> "SEL"
                raw == leftEye() && dur in 1200..4000 -> "BACK"
                raw == leftEye() && dur >= hold -> "NEXT"
                else -> null
            }
            Method.HEAD -> when {
                raw == headRight && dur >= hold -> "SEL"
                raw == headLeft() && dur >= 1200 -> "BACK"
                raw == headLeft() && dur >= hold -> "NEXT"
                else -> null
            }
        } ?: return

        if (sosActive) { if (action == "SEL") stopSos(); return }
        if (resting) {
            if (action == "SEL") { resting = false; status.text = statusForMethod(); holdUntil = SystemClock.uptimeMillis() + 800 }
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

    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (sosActive) { sosTick(now); return }
        if (!scanOn || resting) return
        if (method != Method.BLINK && method != Method.BROW && method != Method.MOUTH) return
        if (now - faceSeenAt > 800) {
            if (sr != -1 || si != -1 || level != 0) { resetScan(); render() }
            status.text = I18n.t("st_noface")
            return
        }
        if (now < holdUntil) return
        val wait = if (rowMode && level == 1 && sc == 0) (stepMs * 1.4).toLong() else stepMs
        if (now - lastStep < wait) return
        if (status.text.toString() == I18n.t("st_noface")) status.text = statusForMethod()
        lastStep = now
        advance()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        vision?.stop()
        tts?.shutdown()
        tone?.release()
        alarmTone?.release()
    }
}
