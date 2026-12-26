package com.bolas.noar

import android.content.Context
import android.graphics.*
import android.media.Image
import com.google.ar.core.Camera
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.hypot

/** Resultado: pontos já fixos no ambiente, abertura da pinça e distância. */
class Hand(val points: Array<FloatArray>, val gap: Float, val z: Float, val time: Long)

/** Roda o rastreamento em uma linha separada do desenho. */
class Tracker(context: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile var busy = false
    @Volatile var result: Hand? = null
    private var seen = 0
    private var lastSeen = 0L
    private val model: HandLandmarker by lazy {
        HandLandmarker.createFromOptions(context, HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(1)
            .setMinHandDetectionConfidence(0.75f).setMinHandPresenceConfidence(0.4f)
            .setMinTrackingConfidence(0.4f).build())
    }

    fun submit(image: Image, camera: Camera, time: Long) {
        busy = true
        val w = image.width
        val h = image.height
        val nv21 = toNv21(image)
        // guarda onde o celular estava no momento da foto
        val pose = camera.pose
        val focal = camera.imageIntrinsics.focalLength
        val center = camera.imageIntrinsics.principalPoint
        val size = camera.imageIntrinsics.imageDimensions
        worker.execute {
            try {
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
                val sx = size[0].toFloat() / w
                val z = focal[0] / sx * m / px
                if (time - lastSeen > 450) {       // ao procurar: ignora o que está longe
                    seen = if (z < 0.75f) seen + 1 else 0
                    if (seen < 2) return@execute
                }
                lastSeen = time
                val points = Array(21) { i ->
                    val d = z + wl[i].z() - wl[0].z()
                    // desfaz a rotação de 90 graus
                    val x = lm[i].y() * size[0]
                    val y = (1 - lm[i].x()) * size[1]
                    pose.transformPoint(floatArrayOf((x - center[0]) * d / focal[0], -(y - center[1]) * d / focal[1], -d))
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

    private fun toNv21(image: Image): ByteArray {
        val w = image.width
        val h = image.height
        val out = ByteArray(w * h * 3 / 2)
        var n = 0
        val y = image.planes[0]
        for (row in 0 until h) for (col in 0 until w) out[n++] = y.buffer.get(row * y.rowStride + col * y.pixelStride)
        val u = image.planes[1]
        val v = image.planes[2]
        for (row in 0 until h / 2) for (col in 0 until w / 2) {
            out[n++] = v.buffer.get(row * v.rowStride + col * v.pixelStride)
            out[n++] = u.buffer.get(row * u.rowStride + col * u.pixelStride)
        }
        return out
    }
}
