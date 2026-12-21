package digital.maistempo.olharfala

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.concurrent.ExecutorService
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
    val yaw: Float = 0f,       // nariz em relação ao meio do rosto (na imagem)
    val faceW: Float = 0f,
    val cx: Float = 0f,
    val cy: Float = 0f,
    val light: Float = 0f
)

class Vision(private val act: AppCompatActivity, private val preview: PreviewView, private val onSignals: (Signals) -> Unit) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var landmarker: FaceLandmarker? = null
    private var lastTs = 0L
    var onError: ((String) -> Unit)? = null

    fun start() {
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
                landmarker = FaceLandmarker.createFromOptions(act, opts)
                main.post { startCamera() }
            } catch (e: Exception) {
                main.post { onError?.invoke(e.message ?: "erro") }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(act)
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
                    val res = landmarker?.detectForVideo(BitmapImageBuilder(up).build(), ts)
                    val lms = res?.faceLandmarks()
                    val s = if (res != null && lms != null && lms.isNotEmpty()) {
                        val p = lms[0]
                        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
                        for (l in p) {
                            minX = min(minX, l.x()); maxX = max(maxX, l.x())
                            minY = min(minY, l.y()); maxY = max(maxY, l.y())
                        }
                        val m = HashMap<String, Float>()
                        val bs = res.faceBlendshapes()
                        if (bs.isPresent && bs.get().isNotEmpty()) {
                            for (cat in bs.get()[0]) m[cat.categoryName()] = cat.score()
                        }
                        val brow = ((m["browInnerUp"] ?: 0f) + ((m["browOuterUpLeft"] ?: 0f) + (m["browOuterUpRight"] ?: 0f)) / 2f) / 2f
                        val yaw = if (p.size > 454) {
                            val w = p[454].x() - p[234].x()
                            if (kotlin.math.abs(w) < 1e-4f) 0f else (p[1].x() - (p[234].x() + p[454].x()) / 2f) / w
                        } else 0f
                        Signals(
                            true,
                            m["eyeBlinkLeft"] ?: 0f, m["eyeBlinkRight"] ?: 0f,
                            brow, m["jawOpen"] ?: 0f, yaw,
                            maxX - minX, (minX + maxX) / 2f, (minY + maxY) / 2f, light
                        )
                    } else Signals(false, light = light)
                    main.post { onSignals(s) }
                } catch (e: Exception) {
                    // ignora quadro com problema
                } finally {
                    proxy.close()
                }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(act, CameraSelector.DEFAULT_FRONT_CAMERA, prev, analysis)
            } catch (e: Exception) {
                onError?.invoke(e.message ?: "camera")
            }
        }, ContextCompat.getMainExecutor(act))
    }

    fun stop() {
        executor.shutdown()
        try { landmarker?.close() } catch (e: Exception) {}
    }
}
