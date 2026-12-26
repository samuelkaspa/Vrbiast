package com.bolas.noar

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.widget.*
import com.google.ar.core.*
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

private class Ball(val anchor: Anchor, val note: Int) { var inside = true; var flash = 0L }
private class Button(val view: TextView, val color: Int, val create: Boolean) {
    var anchor: Anchor? = null; var inside = true
}

class MainActivity : Activity(), GLSurfaceView.Renderer {
    private var session: Session? = null
    private lateinit var surface: GLSurfaceView
    private lateinit var message: TextView
    private lateinit var buttons: List<Button>
    private lateinit var tracker: Tracker
    private lateinit var draw: Draw
    private var width = 1
    private var height = 1
    private var installAsked = false

    private val balls = ArrayList<Ball>()
    private var creating = true
    private var pinch = false
    private var total = 0
    private var smooth: Array<FloatArray>? = null
    private var lastHand: Hand? = null
    private var lastFrame = 0L
    private val notes = intArrayOf(262, 294, 330, 392, 440, 523, 587, 659)
    private val links = intArrayOf(0,1,1,2,2,3,3,4,0,5,5,6,6,7,7,8,5,9,9,10,10,11,11,12,9,13,13,14,14,15,15,16,13,17,17,18,18,19,19,20,0,17)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        surface = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setRenderer(this@MainActivity)
        }
        message = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xAA000000.toInt())
            textSize = 18f; gravity = Gravity.CENTER; setPadding(24, 60, 24, 24)
            text = "Mova o celular devagar"
        }
        fun button(label: String, color: Int, create: Boolean) = Button(TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 18f; setTextColor(Color.WHITE)
            visibility = View.INVISIBLE
        }, color, create)
        buttons = listOf(button("ON", 0xFF00BB44.toInt(), true), button("OFF", 0xFFDD2222.toInt(), false))
        val root = FrameLayout(this)
        root.addView(surface)
        buttons.forEach { root.addView(it.view, FrameLayout.LayoutParams(170, 170)) }
        root.addView(message, FrameLayout.LayoutParams(-1, -2))
        setContentView(root)
        paint()
        tracker = Tracker(applicationContext)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this, !installAsked) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installAsked = true
                    return
                }
                session = Session(this).also { s ->
                    s.configure(Config(s).apply {
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                        focusMode = Config.FocusMode.AUTO
                    })
                }
            }
            session?.resume()
            surface.onResume()
        } catch (e: Exception) {
            message.text = "Erro no AR: ${e.javaClass.simpleName}"
        }
    }

    override fun onPause() {
        super.onPause()
        surface.onPause()
        session?.pause()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { draw = Draw() }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        val frame: Frame
        try {
            s.setCameraTextureName(draw.cameraTexture)
            @Suppress("DEPRECATION")
            s.setDisplayGeometry(windowManager.defaultDisplay.rotation, width, height)
            frame = s.update()
        } catch (e: Exception) { return }
        draw.background(frame)
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING) { say("Mova o celular devagar"); return }

        val now = SystemClock.uptimeMillis()
        if (!tracker.busy) {
            try { frame.acquireCameraImage().use { tracker.submit(it, camera, now) } }
            catch (e: Exception) { /* imagem ainda não disponível */ }
        }

        val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16)
        camera.getViewMatrix(view, 0)
        camera.getProjectionMatrix(proj, 0, 0.01f, 20f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        if (buttons[0].anchor == null) buttons.forEachIndexed { i, b ->
            val local = Pose.makeTranslation(if (i == 0) -0.08f else 0.08f, 0.08f, -0.4f)
            b.anchor = s.createAnchor(camera.displayOrientedPose.compose(local).extractTranslation())
        }
        placeButtons(vp)

        val step = min(now - lastFrame, 100L)
        lastFrame = now
        val hand = tracker.result?.takeIf { now - it.time < 450 }
        if (hand == null) {
            smooth = null; pinch = false
            say("Não vejo a mão. Mostre ela inteira, com boa luz.")
        } else {
            val pts = smooth ?: Array(21) { hand.points[it].copyOf() }.also { smooth = it }
            for (i in 0 until 21) {
                // tremida pequena: suaviza muito; movimento grande: segue rápido
                val k = 1f - exp(-step / if (distance(hand.points[i], pts[i]) < 0.02f) 200f else 60f)
                for (a in 0..2) pts[i][a] += (hand.points[i][a] - pts[i][a]) * k
            }
            interact(s, hand, pts, camera.pose.translation, now)
            pts.forEachIndexed { i, p ->
                if (i == 8) draw.ball(vp, p, 0.012f, 0f, 1f, 0.27f) else draw.ball(vp, p, 0.006f, 1f, 1f, 1f)
            }
            val line = FloatArray(links.size * 3)
            links.forEachIndexed { i, j -> pts[j].copyInto(line, i * 3) }
            draw.lines(vp, line)
        }

        for (b in balls) {
            val p = b.anchor.pose.translation
            if (now < b.flash) draw.ball(vp, p, 0.04f, 1f, 1f, 0.2f) else draw.ball(vp, p, 0.03f, 0f, 0.67f, 1f)
        }
    }

    private fun distance(a: FloatArray, b: FloatArray) =
        sqrt((a[0] - b[0]).pow(2) + (a[1] - b[1]).pow(2) + (a[2] - b[2]).pow(2))

    private fun mid(a: FloatArray, b: FloatArray) = FloatArray(3) { (a[it] + b[it]) / 2 }

    private fun interact(s: Session, hand: Hand, pts: Array<FloatArray>, eye: FloatArray, now: Long) {
        val body = pts.toMutableList()
        for (i in links.indices step 2) body.add(mid(pts[links[i]], pts[links[i + 1]]))
        fun closest(o: FloatArray) = body.minByOrNull { distance(it, o) }!!

        if (hand !== lastHand) {   // pinça só é avaliada com leitura nova
            lastHand = hand
            val closed = hand.gap < if (pinch) 0.055f else 0.03f
            val nearButton = buttons.any { distance(pts[8], it.anchor!!.pose.translation) <= 0.08f }
            if (closed && !pinch && !nearButton) {
                val pos = mid(pts[4], pts[8])
                val near = balls.minByOrNull { distance(it.anchor.pose.translation, pos) }
                val d = near?.let { distance(it.anchor.pose.translation, pos) } ?: 100f
                if (creating && d >= 0.08f) {
                    val ball = Ball(s.createAnchor(Pose.makeTranslation(pos[0], pos[1], pos[2])), notes[total++ % 8])
                    balls.add(ball)
                    beep(ball.note)
                } else if (!creating && near != null && d < 0.06f) {
                    balls.remove(near)
                    near.anchor.detach()
                    beep(150); vibrate()
                }
            }
            pinch = closed
        }

        var text = "Mão a ${(hand.z * 100).roundToInt()} cm. " +
            if (creating) "Faça pinça para criar" else "Faça pinça numa bola para apagar"
        var best = 0.25f
        fun guide(target: FloatArray, prefix: String) {
            val q = closest(target)
            val d = distance(q, target)
            if (d >= best) return
            best = d
            val diff = distance(target, eye) - distance(q, eye)
            text = prefix + if (abs(diff) < 0.03f) "PROFUNDIDADE CERTA"
            else (if (diff > 0) "Mais FUNDO " else "Para TRÁS ") + (abs(diff) * 100).roundToInt() + " cm"
        }
        for (b in buttons) {
            val p = b.anchor!!.pose.translation
            val d = distance(closest(p), p)
            if (!b.inside && d < 0.045f) {
                b.inside = true
                if (creating != b.create) {
                    creating = b.create; paint(); beep(if (creating) 660 else 220); vibrate()
                }
            } else if (d > 0.065f) b.inside = false
            guide(p, "Botão ${b.view.text}: ")
        }
        for (b in balls) {
            val p = b.anchor.pose.translation
            val d = distance(closest(p), p)
            if (!b.inside && d < 0.045f) { b.inside = true; b.flash = now + 300; beep(b.note); vibrate() }
            else if (d > 0.065f) b.inside = false
            guide(p, "")
        }
        say(text)
    }

    private fun placeButtons(vp: FloatArray) {
        val screen = buttons.map { b ->
            val p = b.anchor!!.pose.translation
            val out = FloatArray(4)
            Matrix.multiplyMV(out, 0, vp, 0, floatArrayOf(p[0], p[1], p[2], 1f), 0)
            out
        }
        runOnUiThread {
            buttons.zip(screen).forEach { (b, o) ->
                b.view.visibility = if (o[3] > 0) View.VISIBLE else View.INVISIBLE
                if (o[3] > 0) {
                    b.view.x = (o[0] / o[3] + 1) / 2 * width - 85
                    b.view.y = (1 - o[1] / o[3]) / 2 * height - 85
                }
            }
        }
    }

    private fun paint() = runOnUiThread {
        for (b in buttons) {
            val active = creating == b.create
            b.view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (active) b.color else 0xFF555555.toInt())
                if (active) setStroke(10, Color.WHITE)
            }
        }
    }

    private fun say(t: String) = runOnUiThread { if (message.text.toString() != t) message.text = t }

    private fun vibrate() = runOnUiThread { surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }

    private fun beep(freq: Int) {
        val rate = 22050
        val data = ShortArray(rate * 2 / 5) { i ->
            (sin(2 * PI * freq * i / rate) * exp(-i / (rate * 0.07)) * 20000).toInt().toShort()
        }
        val track = AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, data.size * 2, AudioTrack.MODE_STATIC)
        track.write(data, 0, data.size)
        track.play()
        surface.postDelayed({ track.release() }, 500)
    }
}
