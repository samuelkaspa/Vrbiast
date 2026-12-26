package com.bolas.noar

import android.content.Context
import android.graphics.*
import android.media.Image
import android.opengl.Matrix as GLMatrix
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.hypot

/** Resultado: pontos já fixos no ambiente, abertura da pinça e distância. */
class Hand(val points: Array<FloatArray>, val gap: Float, val z: Float, val time: Long)

/** Roda o rastreamento em uma linha separada do desenho. */
class Tracker(private val context: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile var busy = false
    @Volatile var result: Hand? = null
    private var seen = 0
    private var lastSeen = 0L

    // tenta a placa de vídeo; se não der, usa o processador
    private val model: HandLandmarker by lazy {
        runCatching { create(Delegate.GPU) }.getOrElse { create(Delegate.CPU) }
    }

    private fun create(delegate: Delegate) = HandLandmarker.createFromOptions(context,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").setDelegate(delegate).build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(1)
            .setMinHandDetectionConfidence(0.75f).setMinHandPresenceConfidence(0.4f)
            .setMinTrackingConfidence(0.4f).build())

    private fun copy(plane: Image.Plane): ByteArray {
        val b = plane.buffer
        return ByteArray(b.remaining()).also { b.get(it) }
    }

    fun submit(image: Image, frame: Frame, time: Long) {
        busy = true
        val w = image.width
        val h = image.height
        val (py, pu, pv) = image.planes
        val y = copy(py)
        val u = copy(pu)
        val v = copy(pv)
        val yRow = py.rowStride
        val uvRow = pu.rowStride
        val uvStep = pu.pixelStride

        // onde três cantos da imagem aparecem na tela
        val camera = frame.camera
        val corners = buffer(floatArrayOf(0f, 0f, w.toFloat(), 0f, 0f, h.toFloat()))
        val onScreen = buffer(FloatArray(6))
        frame.transformCoordinates2d(Coordinates2d.IMAGE_PIXELS, corners,
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, onScreen)
        val s = FloatArray(6) { onScreen.get(it) }
        // mesmas matrizes usadas para desenhar, no momento da foto
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.01f, 20f)
        val view = FloatArray(16)
        camera.getViewMatrix(view, 0)
        val toWorld = FloatArray(16)
        GLMatrix.invertM(toWorld, 0, view, 0)
        val focal = camera.imageIntrinsics.focalLength[0] * w / camera.imageIntrinsics.imageDimensions[0]

        worker.execute {
            try {
                val nv21 = ByteArray(w * h * 3 / 2)
                for (row in 0 until h) System.arraycopy(y, row * yRow, nv21, row * w, w)
                var n = w * h
                for (row in 0 until h / 2) for (col in 0 until w / 2) {
                    val i = row * uvRow + col * uvStep
                    nv21[n++] = v[i]
                    nv21[n++] = u[i]
                }
                val jpg = ByteArrayOutputStream()
                YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 90, jpg)
                val raw = BitmapFactory.decodeByteArray(jpg.toByteArray(), 0, jpg.size())
                val bitmap = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { postRotate(90f) }, true)
                val res = model.detectForVideo(BitmapImageBuilder(bitmap).build(), time)
                if (res.landmarks().isEmpty()) {
                    if (time - lastSeen > 450) seen = 0
                    return@execute
                }
                val lm = res.landmarks()[0]
                val wl = res.worldLandmarks()[0]
                var px = 0f
                var m = 0f
                for ((i, j) in listOf(0 to 5, 0 to 17, 5 to 17, 0 to 9)) {
                    px += hypot((lm[i].x() - lm[j].x()) * h, (lm[i].y() - lm[j].y()) * w)
                    m += hypot(wl[i].x() - wl[j].x(), wl[i].y() - wl[j].y())
                }
                val medida = focal * m / px
                val antes = result
                val z = if (antes != null && time - antes.time < 450) antes.z * 0.8f + medida * 0.2f else medida
                if (time - lastSeen > 450) {       // ao procurar: ignora o que está longe
                    seen = if (z < 0.75f) seen + 1 else 0
                    if (seen < 2) return@execute
                }
                lastSeen = time
                val points = Array(21) { i ->
                    val d = z + wl[i].z() - wl[0].z()
                    // desfaz a rotação: posição na imagem original (0 a 1)
                    val ix = lm[i].y()
                    val iy = 1 - lm[i].x()
                    // imagem -> tela
                    val nx = s[0] + ix * (s[2] - s[0]) + iy * (s[4] - s[0])
                    val ny = s[1] + ix * (s[3] - s[1]) + iy * (s[5] - s[1])
                    // tela + distância -> ambiente
                    val local = floatArrayOf((nx + proj[8]) * d / proj[0], (ny + proj[9]) * d / proj[5], -d, 1f)
                    val world = FloatArray(4)
                    GLMatrix.multiplyMV(world, 0, toWorld, 0, local, 0)
                    floatArrayOf(world[0], world[1], world[2])
                }
                val dx = wl[4].x() - wl[8].x()
                val dy = wl[4].y() - wl[8].y()
                val dz = wl[4].z() - wl[8].z()
                result = Hand(points, kotlin.math.sqrt(dx * dx + dy * dy + dz * dz), z, time)
            } finally {
                busy = false
            }
        }
    }
}
