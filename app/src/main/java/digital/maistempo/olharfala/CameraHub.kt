package digital.maistempo.olharfala

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** O que a câmera percebeu em um quadro. Valores "raw" (sem saber qual é o lado da pessoa). */
data class Signals(
    val face: Boolean,
    val eyeA: Float = 0f,      // eyeBlinkLeft do MediaPipe
    val eyeB: Float = 0f,      // eyeBlinkRight do MediaPipe
    val brow: Float = 0f,
    val jaw: Float = 0f,
    val yaw: Float = 0f,
    val faceW: Float = 0f,
    val cx: Float = 0f,
    val cy: Float = 0f,
    val light: Float = 0f
)

/**
 * Uma única câmera para o app inteiro: a tela do Olhar Fala e o controle do celular
 * (serviço de acessibilidade) recebem os mesmos sinais, sem brigar pela câmera.
 */
object CameraHub {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: FaceLandmarker? = null
    private var lastTs = 0L
    private var appCtx: Context? = null
    private var provider: ProcessCameraProvider? = null
    private var owner: HubOwner? = null
    private var previewView: PreviewView? = null
    private val users = HashSet<String>()
    private val listeners = LinkedHashMap<String, (Signals) -> Unit>()
    var onError: ((String) -> Unit)? = null

    private class HubOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    fun listen(key: String, l: (Signals) -> Unit) { listeners[key] = l }
    fun unlisten(key: String) { listeners.remove(key) }

    /** Um "usuário" (tela ou serviço) pede a câmera. */
    fun acquire(ctx: Context, who: String) {
        appCtx = ctx.applicationContext
        users.add(who)
        if (owner == null) start()
    }

    fun release(who: String) {
        users.remove(who)
        if (users.isEmpty()) stop()
    }

    fun setPreview(pv: PreviewView?) {
        previewView = pv
        bind()
    }

    private fun start() {
        val ctx = appCtx ?: return
        owner = HubOwner().also { it.registry.currentState = Lifecycle.State.RESUMED }
        executor.execute {
            try {
                if (landmarker == null) {
                    val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").setDelegate(Delegate.CPU).build())
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumFaces(1)
                        .setOutputFaceBlendshapes(true)
                        .setMinFaceDetectionConfidence(0.4f)
                        .setMinFacePresenceConfidence(0.4f)
                        .setMinTrackingConfidence(0.4f)
                        .build()
                    landmarker = FaceLandmarker.createFromOptions(ctx, opts)
                }
                main.post {
                    val f = ProcessCameraProvider.getInstance(ctx)
                    f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(ctx))
                }
            } catch (e: Exception) {
                main.post { onError?.invoke(e.message ?: "erro") }
            }
        }
    }

    private fun stop() {
        try { provider?.unbindAll() } catch (e: Exception) {}
        owner?.registry?.currentState = Lifecycle.State.DESTROYED
        owner = null
    }

    @Suppress("DEPRECATION")
    private fun bind() {
        val p = provider ?: return
        val o = owner ?: return
        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(480, 640))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(executor) { proxy ->
            try {
                val s = analyze(proxy.toBitmap(), proxy.imageInfo.rotationDegrees)
                main.post { for (l in listeners.values.toList()) l(s) }
            } catch (e: Exception) {
            } finally {
                proxy.close()
            }
        }
        try {
            p.unbindAll()
            val pv = previewView
            if (pv != null) {
                val prev = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                p.bindToLifecycle(o, CameraSelector.DEFAULT_FRONT_CAMERA, prev, analysis)
            } else {
                p.bindToLifecycle(o, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            }
        } catch (e: Exception) {
            onError?.invoke(e.message ?: "camera")
        }
    }

    private fun analyze(bmp: Bitmap, rot: Int): Signals {
        val up = if (rot != 0) {
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } else bmp
        val small = Bitmap.createScaledBitmap(up, 16, 12, false)
        var sum = 0L
        for (y in 0 until 12) for (x in 0 until 16) {
            val c = small.getPixel(x, y)
            sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
        }
        val light = sum / 192f
        var ts = SystemClock.uptimeMillis()
        if (ts <= lastTs) ts = lastTs + 1
        lastTs = ts
        val res = landmarker?.detectForVideo(BitmapImageBuilder(up).build(), ts) ?: return Signals(false, light = light)
        val lms = res.faceLandmarks()
        if (lms.isEmpty()) return Signals(false, light = light)
        val p = lms[0]
        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
        for (l in p) {
            minX = min(minX, l.x()); maxX = max(maxX, l.x())
            minY = min(minY, l.y()); maxY = max(maxY, l.y())
        }
        val m = HashMap<String, Float>()
        val bs = res.faceBlendshapes()
        if (bs.isPresent && bs.get().isNotEmpty()) for (cat in bs.get()[0]) m[cat.categoryName()] = cat.score()
        val brow = ((m["browInnerUp"] ?: 0f) + ((m["browOuterUpLeft"] ?: 0f) + (m["browOuterUpRight"] ?: 0f)) / 2f) / 2f
        val yaw = if (p.size > 454) {
            val w = p[454].x() - p[234].x()
            if (kotlin.math.abs(w) < 1e-4f) 0f else (p[1].x() - (p[234].x() + p[454].x()) / 2f) / w
        } else 0f
        return Signals(true, m["eyeBlinkLeft"] ?: 0f, m["eyeBlinkRight"] ?: 0f, brow, m["jawOpen"] ?: 0f, yaw,
            maxX - minX, (minX + maxX) / 2f, (minY + maxY) / 2f, light)
    }
}
