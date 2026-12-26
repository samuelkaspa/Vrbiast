package com.bolas.noar

import android.opengl.GLES11Ext
import android.opengl.GLES20.*
import android.opengl.Matrix
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

fun buffer(a: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

private fun program(vs: String, fs: String): Int {
    val p = glCreateProgram()
    for ((type, src) in listOf(GL_VERTEX_SHADER to vs, GL_FRAGMENT_SHADER to fs)) {
        val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s); glAttachShader(p, s)
    }
    glLinkProgram(p); return p
}

/** Desenha a imagem da câmera, as esferas e as linhas da mão. */
class Draw {
    val cameraTexture: Int
    private val bg: Int
    private val solid: Int
    private val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadBuf = buffer(quad)
    private val uv = buffer(FloatArray(8))
    private val sphere: FloatBuffer
    private val count: Int

    init {
        val t = IntArray(1); glGenTextures(1, t, 0); cameraTexture = t[0]
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        bg = program(
            "attribute vec2 p; attribute vec2 t; varying vec2 v; void main(){v=t; gl_Position=vec4(p,0.,1.);}",
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; uniform samplerExternalOES s; void main(){gl_FragColor=texture2D(s,v);}")
        solid = program(
            "attribute vec3 p; uniform mat4 m; varying float l; void main(){l=0.55+0.45*max(dot(normalize(p+0.0001),normalize(vec3(1.,2.,1.))),0.); gl_Position=m*vec4(p,1.);}",
            "precision mediump float; uniform vec3 c; uniform float lit; varying float l; void main(){gl_FragColor=vec4(c*mix(1.,l,lit),1.);}")
        val v = ArrayList<Float>()
        fun point(a: Int, b: Int) {
            val th = PI * a / 12; val ph = 2 * PI * b / 16
            v.add((sin(th) * cos(ph)).toFloat()); v.add(cos(th).toFloat()); v.add((sin(th) * sin(ph)).toFloat())
        }
        for (a in 0 until 12) for (b in 0 until 16) {
            point(a, b); point(a + 1, b); point(a, b + 1)
            point(a, b + 1); point(a + 1, b); point(a + 1, b + 1)
        }
        sphere = buffer(v.toFloatArray()); count = v.size / 3
    }

    fun background(frame: Frame) {
        quadBuf.position(0); uv.position(0)
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quadBuf,
            Coordinates2d.TEXTURE_NORMALIZED, uv)
        quadBuf.position(0); uv.position(0)
        glDisable(GL_DEPTH_TEST); glUseProgram(bg)
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        val p = glGetAttribLocation(bg, "p"); val t = glGetAttribLocation(bg, "t")
        glVertexAttribPointer(p, 2, GL_FLOAT, false, 0, quadBuf); glEnableVertexAttribArray(p)
        glVertexAttribPointer(t, 2, GL_FLOAT, false, 0, uv); glEnableVertexAttribArray(t)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(p); glDisableVertexAttribArray(t)
        glEnable(GL_DEPTH_TEST)
    }

    private fun shape(mvp: FloatArray, data: FloatBuffer, n: Int, mode: Int, r: Float, g: Float, b: Float, lit: Float) {
        glUseProgram(solid)
        glUniformMatrix4fv(glGetUniformLocation(solid, "m"), 1, false, mvp, 0)
        glUniform3f(glGetUniformLocation(solid, "c"), r, g, b)
        glUniform1f(glGetUniformLocation(solid, "lit"), lit)
        val p = glGetAttribLocation(solid, "p")
        glVertexAttribPointer(p, 3, GL_FLOAT, false, 0, data); glEnableVertexAttribArray(p)
        glDrawArrays(mode, 0, n)
        glDisableVertexAttribArray(p)
    }

    fun ball(viewProj: FloatArray, at: FloatArray, radius: Float, r: Float, g: Float, b: Float) {
        val model = FloatArray(16); val mvp = FloatArray(16)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, at[0], at[1], at[2])
        Matrix.scaleM(model, 0, radius, radius, radius)
        Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)
        shape(mvp, sphere, count, GL_TRIANGLES, r, g, b, 1f)
    }

    fun lines(viewProj: FloatArray, points: FloatArray) =
        shape(viewProj, buffer(points), points.size / 3, GL_LINES, 1f, 1f, 1f, 0f)
}
