package digital.maistempo.olharfala

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Controle do celular inteiro: a luz passa pelos botões de qualquer app
 * e o movimento escolhido (piscada, um olho, cabeça...) toca no botão.
 */
class PhoneControlService : AccessibilityService() {

    companion object {
        var instance: PhoneControlService? = null
        @Volatile var activityVisible = false

        fun isEnabled(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ctx.packageName + "/" + PhoneControlService::class.java.name
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(list)
            for (s in splitter) if (s.equals(me, true) || s.endsWith(PhoneControlService::class.java.name)) return true
            return false
        }
    }

    private class Target(val label: String, val rect: Rect, val node: AccessibilityNodeInfo?, val cmd: String?)
    private class Zone(val name: String, val rect: Rect, val items: List<Target>)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var gestures: Gestures
    private var overlay: Overlay? = null
    private var wm: WindowManager? = null

    private var zones: List<Zone> = emptyList()
    private var level = 0
    private var zi = -1
    private var ii = -1
    private var loops = 0
    private var lastStep = 0L
    private var holdUntil = 0L
    private var paused = false
    private var faceAt = 0L
    private var dirty = true
    private var holdProgress = 0f
    private var pendingEdit: AccessibilityNodeInfo? = null

    private val prefs get() = Controls.prefs(this)

    override fun onServiceConnected() {
        instance = this
        loadI18n()
        startForegroundNotice()
        gestures = Gestures { raw, dur -> onRaw(raw, dur) }
        Controls.applyEyeThresholds(prefs, gestures)
        addOverlay()
        CameraHub.acquire(this, "svc")
        CameraHub.listen("svc") { s -> onSignals(s) }
        main.post(ticker)
    }

    private fun loadI18n() {
        val code = prefs.getString("region", "BR")
        I18n.region = I18n.regions.firstOrNull { it.code == code } ?: I18n.regions[0]
        I18n.female = prefs.getBoolean("female", false)
    }

    private fun startForegroundNotice() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("olhar", "Olhar Fala", NotificationManager.IMPORTANCE_LOW))
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "olhar") else @Suppress("DEPRECATION") Notification.Builder(this)
            val n = b.setSmallIcon(R.drawable.ic_launcher).setContentTitle("Olhar Fala").setContentText(I18n.t("notif_text")).setOngoing(true).build()
            if (Build.VERSION.SDK_INT >= 30) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            else startForeground(7, n)
        } catch (e: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.packageName?.toString() == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            dirty = true
            if (level == 1) { level = 0; zi = -1; ii = -1 }
            overlay?.invalidate()
        } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && level == 0) {
            dirty = true
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    private fun cleanup() {
        if (instance == null) return
        instance = null
        main.removeCallbacksAndMessages(null)
        CameraHub.unlisten("svc")
        CameraHub.release("svc")
        try { overlay?.let { wm?.removeView(it) } } catch (e: Exception) {}
        overlay = null
    }

    // ---------------- sobreposição na tela ----------------
    private fun addOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        overlay = Overlay(this)
        try { wm?.addView(overlay, lp) } catch (e: Exception) { overlay = null }
    }

    private inner class Overlay(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 18 * d; isFakeBoldText = true }

        override fun onDraw(c: Canvas) {
            if (activityVisible) return
            // etiqueta pequena no topo
            val tag = when {
                paused -> "😴 " + I18n.t("svc_paused")
                SystemClock.uptimeMillis() - faceAt > 800 -> "🙂 " + I18n.t("svc_noface")
                level == 0 && zi >= 0 -> "👁 " + zones.getOrNull(zi)?.name.orEmpty()
                level == 1 && zi >= 0 -> "👁 " + (zones.getOrNull(zi)?.items?.getOrNull(ii)?.label ?: I18n.t("back"))
                else -> "👁 Olhar Fala"
            }
            val tw = text.measureText(tag) + 24 * d
            fill.color = Color.parseColor("#FBBF24")
            c.drawRoundRect(RectF(8 * d, 40 * d, 8 * d + tw, 76 * d), 12 * d, 12 * d, fill)
            c.drawText(tag, 20 * d, 64 * d, text)
            // barrinha do movimento
            if (holdProgress > 0f) {
                fill.color = Color.parseColor("#16A34A")
                c.drawRect(0f, 0f, width * holdProgress.coerceAtMost(1f), 8 * d, fill)
            }
            if (paused) return
            if (level == 0) {
                val z = zones.getOrNull(zi) ?: return
                if (z.items.firstOrNull()?.cmd != null) drawCommands(c, z, -1)
                else {
                    fill.color = Color.argb(70, 251, 191, 36)
                    c.drawRect(z.rect, fill)
                    stroke.color = Color.parseColor("#F59E0B"); stroke.strokeWidth = 8 * d
                    c.drawRect(z.rect, stroke)
                }
            } else {
                val z = zones.getOrNull(zi) ?: return
                if (z.items.firstOrNull()?.cmd != null) { drawCommands(c, z, ii); return }
                stroke.color = Color.argb(160, 245, 158, 11); stroke.strokeWidth = 2 * d
                for (t in z.items) c.drawRect(t.rect, stroke)
                val cur = z.items.getOrNull(ii)
                if (cur != null) {
                    fill.color = Color.argb(60, 22, 163, 74)
                    c.drawRect(cur.rect, fill)
                    stroke.color = Color.parseColor("#16A34A"); stroke.strokeWidth = 8 * d
                    c.drawRect(cur.rect, stroke)
                } else {
                    // posição "voltar"
                    val r = RectF(width / 2f - 110 * d, height / 2f - 40 * d, width / 2f + 110 * d, height / 2f + 40 * d)
                    fill.color = Color.parseColor("#16A34A")
                    c.drawRoundRect(r, 16 * d, 16 * d, fill)
                    text.color = Color.WHITE
                    c.drawText(I18n.t("back"), r.left + 24 * d, r.centerY() + 8 * d, text)
                    text.color = Color.BLACK
                }
            }
        }

        private fun drawCommands(c: Canvas, z: Zone, cur: Int) {
            fill.color = Color.argb(235, 15, 23, 42)
            c.drawRoundRect(RectF(z.rect), 20 * d, 20 * d, fill)
            for ((i, t) in z.items.withIndex()) {
                fill.color = if (i == cur) Color.parseColor("#16A34A") else Color.parseColor("#1D4ED8")
                c.drawRoundRect(RectF(t.rect), 14 * d, 14 * d, fill)
                text.color = Color.WHITE
                c.drawText(t.label, t.rect.left + 14 * d, t.rect.exactCenterY() + 7 * d, text)
            }
            if (cur == z.items.size) {
                stroke.color = Color.parseColor("#16A34A"); stroke.strokeWidth = 8 * d
                c.drawRoundRect(RectF(z.rect), 20 * d, 20 * d, stroke)
            }
            text.color = Color.BLACK
        }
    }

    // ---------------- montar as áreas da tela ----------------
    private fun commandZone(): Zone {
        val dm = resources.displayMetrics
        val w = dm.widthPixels; val h = dm.heightPixels
        val d = dm.density
        val panel = Rect((16 * d).toInt(), (h * 0.22f).toInt(), w - (16 * d).toInt(), (h * 0.22f + 4 * 78 * d + 24 * d).toInt())
        val cmds = listOf(
            "BACK" to I18n.t("cmd_back"), "HOME" to I18n.t("cmd_home"),
            "DOWN" to I18n.t("cmd_down"), "UP" to I18n.t("cmd_up"),
            "NOTIF" to I18n.t("cmd_notif"), "APP" to I18n.t("cmd_app"),
            "SOS" to I18n.t("cmd_sos"), "PAUSE" to I18n.t("cmd_pause")
        )
        val items = cmds.mapIndexed { i, (k, label) ->
            val col = i % 2; val row = i / 2
            val cw = (panel.width() - 36 * d) / 2
            val l = (panel.left + 12 * d + col * (cw + 12 * d)).toInt()
            val t = (panel.top + 12 * d + row * 78 * d).toInt()
            Target(label, Rect(l, t, (l + cw).toInt(), (t + 66 * d).toInt()), null, k)
        }
        return Zone(I18n.t("zone_cmd"), panel, items)
    }

    private fun collectTargets(): List<Target> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<Target>()
        val seen = HashSet<String>()
        val dm = resources.displayMetrics
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            if (n.isVisibleToUser && n.isEnabled && (n.isClickable || n.isEditable || n.isCheckable)) {
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.width() > 12 && r.height() > 12 && r.bottom > 0 && r.top < dm.heightPixels && r.left < dm.widthPixels && r.right > 0) {
                    val key = r.flattenToString()
                    if (seen.add(key)) {
                        val label = (n.text ?: n.contentDescription ?: (if (Build.VERSION.SDK_INT >= 26) n.hintText else null))?.toString()?.take(30)
                            ?: n.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ')?.take(30) ?: "•"
                        out.add(Target(label, r, n, null))
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out.sortedWith(compareBy({ it.rect.top / 40 }, { it.rect.left }))
    }

    private fun rebuild() {
        val dm = resources.displayMetrics
        val h = dm.heightPixels; val w = dm.widthPixels
        val t = collectTargets()
        val thirds = listOf(
            I18n.t("zone_top") to Rect(0, 0, w, h / 3),
            I18n.t("zone_mid") to Rect(0, h / 3, w, 2 * h / 3),
            I18n.t("zone_bottom") to Rect(0, 2 * h / 3, w, h)
        )
        val list = ArrayList<Zone>()
        list.add(commandZone())
        for ((name, r) in thirds) {
            val items = t.filter { it.rect.centerY() in r.top until r.bottom }
            if (items.isNotEmpty()) list.add(Zone(name, r, items))
        }
        zones = list
        dirty = false
    }

    // ---------------- luz ----------------
    private val ticker = object : Runnable {
        override fun run() { tick(); main.postDelayed(this, 100) }
    }

    private fun tick() {
        val now = SystemClock.uptimeMillis()
        overlay?.invalidate()
        if (activityVisible || paused || Controls.method(prefs) == Method.TOUCH) return
        if (now - faceAt > 800) return
        if (now < holdUntil) return
        val step = prefs.getLong("stepMs", 1500L)
        val wait = if (level == 1 && ii == 0) (step * 1.4).toLong() else step
        if (now - lastStep < wait) return
        lastStep = now
        advance()
    }

    private fun advance() {
        if (level == 0) {
            if (dirty || zones.isEmpty() || zi + 1 >= zones.size) rebuild()
            zi = (zi + 1) % zones.size
        } else {
            val z = zones.getOrNull(zi) ?: run { level = 0; return }
            ii++
            if (ii > z.items.size) { ii = 0; loops++ }
            if (loops >= 2) { level = 0; ii = -1 }
        }
        overlay?.invalidate()
    }

    private fun select() {
        val now = SystemClock.uptimeMillis()
        if (level == 0) {
            if (zi < 0) return
            level = 1; ii = 0; loops = 0; lastStep = now
        } else {
            val z = zones.getOrNull(zi)
            val t = z?.items?.getOrNull(ii)
            level = 0; zi = -1; ii = -1
            holdUntil = now + 1200
            if (t != null) act(t)
            dirty = true
        }
        overlay?.invalidate()
    }

    private fun back() {
        if (level == 1) { level = 0; ii = -1; overlay?.invalidate(); return }
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    // ---------------- ações ----------------
    private fun act(t: Target) {
        when (t.cmd) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "NOTIF" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "DOWN" -> scroll(true)
            "UP" -> scroll(false)
            "APP" -> openApp(null)
            "SOS" -> openApp("sos")
            "PAUSE" -> { paused = true }
            null -> {
                val n = t.node
                if (n != null && n.isEditable) {
                    n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    pendingEdit = n
                    openApp("compose")
                } else tap(t)
            }
        }
    }

    private fun tap(t: Target) {
        var c = t.node
        while (c != null && !c.isClickable) c = c.parent
        if (c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        val p = Path().apply { moveTo(t.rect.exactCenterX(), t.rect.exactCenterY()) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    private fun scroll(forward: Boolean) {
        val root = rootInActiveWindow
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            if (n.isScrollable && n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                val a = r.width() * r.height()
                if (a > bestArea) { bestArea = a; best = n }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        val ok = best?.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
        if (!ok) {
            val dm = resources.displayMetrics
            val x = dm.widthPixels / 2f
            val y1 = dm.heightPixels * (if (forward) 0.7f else 0.3f)
            val y2 = dm.heightPixels * (if (forward) 0.3f else 0.7f)
            val p = Path().apply { moveTo(x, y1); lineTo(x, y2) }
            dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 350)).build(), null, null)
        }
    }

    private fun openApp(extra: String?) {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (extra != null) putExtra("mode", extra)
        }
        startActivity(i)
    }

    /** Chamado pela tela do teclado: coloca o texto no campo do outro app. */
    fun insertText(text: String): Boolean {
        val n = pendingEdit ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        pendingEdit = null
        return ok
    }

    // ---------------- câmera ----------------
    private fun onSignals(s: Signals) {
        val now = SystemClock.uptimeMillis()
        if (s.face) faceAt = now
        gestures.update(s, now)
        val act = gestures.active(now)
        val h = Controls.hold(prefs, Controls.method(prefs)).coerceAtLeast(150)
        holdProgress = if (act == null || activityVisible) 0f else act.second.toFloat() / h
        val m = Controls.method(prefs)
        if ((m == Method.BLINK || m == Method.WINK) && !paused && !activityVisible && gestures.eyesClosedFor(now) > 5000) {
            paused = true; level = 0; zi = -1; ii = -1
        }
    }

    private fun onRaw(raw: Raw, dur: Long) {
        if (activityVisible) return
        val a = Controls.action(prefs, raw, dur) ?: return
        if (paused) {
            if (a == "SEL") { paused = false; holdUntil = SystemClock.uptimeMillis() + 800; level = 0; zi = -1 }
            return
        }
        if (SystemClock.uptimeMillis() < holdUntil) return
        when (a) {
            "SEL" -> select()
            "NEXT" -> { lastStep = SystemClock.uptimeMillis(); advance() }
            "BACK" -> back()
        }
    }

    /** A tela do Olhar Fala avisa quando muda algum ajuste. */
    fun reloadSettings() {
        loadI18n()
        Controls.applyEyeThresholds(prefs, gestures)
    }
}
