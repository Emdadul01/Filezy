package com.filezy.app.video

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import com.filezy.app.photo.Adjust
import com.filezy.app.photo.ColorEngine
import com.filezy.app.photo.ColorParams
import com.filezy.app.photo.Filter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An EGL context on a window: the encoder's input Surface or the preview's SurfaceTexture. */
class Egl(window: Any, forEncoder: Boolean) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val surface: android.opengl.EGLSurface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "OpenGL could not start" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            if (forEncoder) 0x3142 else EGL14.EGL_NONE, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No OpenGL config" }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        surface = EGL14.eglCreateWindowSurface(display, configs[0], window, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "OpenGL surface failed" }
    }

    fun swap(timeNs: Long = -1) {
        if (timeNs >= 0) EGLExt.eglPresentationTimeANDROID(display, surface, timeNs)
        EGL14.eglSwapBuffers(display, surface)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

/** Draws a video frame with adjust, filter and vignette, then the text picture. Needs a current [Egl]. */
class FrameRenderer {
    private val textures = IntArray(4).also { GLES20.glGenTextures(4, it, 0) }
    val videoTexture: Int get() = textures[0]
    private val lutTexture get() = textures[1]
    private val textTexture get() = textures[2]

    /** A second video input, for the fast preview. */
    val fastTexture: Int get() = textures[3]
    private var hasText = false
    private var color = ColorParams()
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }
    private val videoProgram = program(VERTEX, FRAGMENT)
    private val textProgram = program(TEXT_VERTEX, TEXT_FRAGMENT)

    init {
        setup(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture)
        setup(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, fastTexture)
        setup(GLES20.GL_TEXTURE_2D, lutTexture)
        setup(GLES20.GL_TEXTURE_2D, textTexture)
        setColor(color)
    }

    private fun setup(target: Int, id: Int) {
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    fun setColor(p: ColorParams) {
        color = p
        // the same lookup tables as the photo editor
        val tables = ColorEngine.tables(p)
        val bytes = ByteBuffer.allocateDirect(256 * 4)
        for (i in 0 until 256) {
            bytes.put(tables[0][i].toByte()).put(tables[1][i].toByte()).put(tables[2][i].toByte()).put(-1)
        }
        bytes.position(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexture)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 256, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes
        )
    }

    fun setText(picture: Bitmap?) {
        hasText = picture != null
        if (picture == null) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTexture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, picture, 0)
    }

    /** [rotation] turns the picture clockwise; [videoAspect] is the shape after turning. */
    fun draw(
        matrix: FloatArray, rotation: Int, videoAspect: Float, canvasAspect: Float, fill: Boolean,
        texWidth: Int, texHeight: Int, x: Int, y: Int, width: Int, height: Int, source: Int = videoTexture
    ) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glViewport(x, y, width, height)
        val p = videoProgram
        GLES20.glUseProgram(p)
        fun at(name: String) = GLES20.glGetUniformLocation(p, name)
        val wider = videoAspect > canvasAspect
        if (wider != fill) GLES20.glUniform2f(at("uScale"), 1f, canvasAspect / videoAspect)
        else GLES20.glUniform2f(at("uScale"), videoAspect / canvasAspect, 1f)
        val turn = when ((rotation % 360 + 360) % 360) {
            90 -> floatArrayOf(0f, 1f, -1f, 0f)
            180 -> floatArrayOf(-1f, 0f, 0f, -1f)
            270 -> floatArrayOf(0f, -1f, 1f, 0f)
            else -> floatArrayOf(1f, 0f, 0f, 1f)
        }
        GLES20.glUniformMatrix2fv(at("uTurn"), 1, false, turn, 0)
        GLES20.glUniformMatrix4fv(at("uMatrix"), 1, false, matrix, 0)
        val m = color.filter.m
        GLES20.glUniformMatrix3fv(at("uFilter"), 1, false, floatArrayOf(m[0], m[4], m[8], m[1], m[5], m[9], m[2], m[6], m[10]), 0)
        GLES20.glUniform3f(at("uOffset"), m[3] / 255f, m[7] / 255f, m[11] / 255f)
        GLES20.glUniform1f(at("uStrength"), if (color.filter == Filter.NONE) 0f else color.strength / 100f)
        GLES20.glUniform1f(at("uSat"), 1f + color[Adjust.SATURATION] / 100f)
        GLES20.glUniform1f(at("uFade"), color[Adjust.FADE] / 100f * 80f / 255f)
        GLES20.glUniform1f(at("uVignette"), color[Adjust.VIGNETTE] / 100f)
        GLES20.glUniform1f(at("uSharpen"), color[Adjust.SHARPEN] / 100f * 2f)
        GLES20.glUniform2f(at("uTexel"), 1f / texWidth, 1f / texHeight)
        GLES20.glUniform1f(at("uAspect"), canvasAspect)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexture)
        GLES20.glUniform1i(at("uLut"), 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, source)
        GLES20.glUniform1i(at("uTex"), 0)
        quad(p)
        if (hasText) {
            GLES20.glUseProgram(textProgram)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTexture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(textProgram, "uTex"), 0)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            quad(textProgram)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private fun quad(p: Int) {
        val position = GLES20.glGetAttribLocation(p, "aPos")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        GLES20.glDeleteTextures(4, textures, 0)
        GLES20.glDeleteProgram(videoProgram)
        GLES20.glDeleteProgram(textProgram)
    }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(type: Int, code: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, code)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(p)
        return p
    }

    private companion object {
        const val VERTEX = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform mat2 uTurn;
uniform mat4 uMatrix;
varying vec2 vTex;
varying vec2 vScreen;
void main() {
    vec2 p = uTurn * (aPos * 0.5);
    vTex = (uMatrix * vec4(p + 0.5, 0.0, 1.0)).xy;
    vScreen = aPos * uScale;
    gl_Position = vec4(vScreen, 0.0, 1.0);
}
"""
        const val FRAGMENT = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES uTex;
uniform sampler2D uLut;
uniform mat3 uFilter;
uniform vec3 uOffset;
uniform vec2 uTexel;
uniform float uStrength, uSat, uFade, uVignette, uSharpen, uAspect;
varying vec2 vTex;
varying vec2 vScreen;
float lut(float v) { return v * (255.0 / 256.0) + 0.5 / 256.0; }
void main() {
    vec3 c = texture2D(uTex, vTex).rgb;
    if (uSharpen > 0.0) {
        vec3 around = (texture2D(uTex, vTex + vec2(uTexel.x, 0.0)).rgb + texture2D(uTex, vTex - vec2(uTexel.x, 0.0)).rgb
            + texture2D(uTex, vTex + vec2(0.0, uTexel.y)).rgb + texture2D(uTex, vTex - vec2(0.0, uTexel.y)).rgb) * 0.25;
        c = clamp(c + (c - around) * uSharpen, 0.0, 1.0);
    }
    c = vec3(texture2D(uLut, vec2(lut(c.r), 0.5)).r, texture2D(uLut, vec2(lut(c.g), 0.5)).g,
        texture2D(uLut, vec2(lut(c.b), 0.5)).b);
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    c = clamp(mix(vec3(l), c, uSat), 0.0, 1.0);
    c = mix(c, clamp(uFilter * c + uOffset, 0.0, 1.0), uStrength);
    c = uFade + c * (1.0 - uFade);
    if (uVignette > 0.0) {
        vec2 d = vScreen * vec2(uAspect, 1.0);
        float r = dot(d, d) / (uAspect * uAspect + 1.0);
        c *= 1.0 - uVignette * 0.85 * min(1.0, r * r * 0.6 + r * 0.4);
    }
    gl_FragColor = vec4(c, 1.0);
}
"""
        const val TEXT_VERTEX = """
attribute vec2 aPos;
varying vec2 vTex;
void main() {
    vTex = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""
        const val TEXT_FRAGMENT = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vTex;
void main() { gl_FragColor = texture2D(uTex, vTex); }
"""
    }
}
