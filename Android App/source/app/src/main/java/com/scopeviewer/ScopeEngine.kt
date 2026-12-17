package com.scopeviewer

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SHADER = """#version 310 es
precision highp float;
precision highp int;
layout(local_size_x = 8, local_size_y = 8) in;
uniform highp sampler2D uImage;
uniform ivec2 uSize;
uniform int uRow;
uniform int uColumns;
uniform ivec3 uLuma;
layout(std430, binding = 0) buffer Bins { uint bins[]; };

void main() {
    ivec2 p = ivec2(int(gl_GlobalInvocationID.x), int(gl_GlobalInvocationID.y) + uRow);
    if (p.x >= uSize.x || p.y >= uSize.y) return;
    ivec3 c = ivec3(texelFetch(uImage, p, 0).rgb * 255.0 + 0.5);
    int y = (uLuma.r * c.r + uLuma.g * c.g + uLuma.b * c.b) / 10000;
    int col = p.x * uColumns / uSize.x;
    int plane = uColumns * 256;
    int base = 1024 + col * 256;
    atomicAdd(bins[base + y], 1u);
    atomicAdd(bins[base + plane + c.r], 1u);
    atomicAdd(bins[base + 2 * plane + c.g], 1u);
    atomicAdd(bins[base + 3 * plane + c.b], 1u);
    vec3 f = vec3(c);
    float cb = dot(f, vec3(-0.168736, -0.331264, 0.5)) / 128.0;
    float cr = dot(f, vec3(0.5, -0.418688, -0.081312)) / 128.0;
    int gx = clamp(int((cr + 1.0) * 0.5 * 511.0), 0, 511);
    int gy = clamp(int((cb + 1.0) * 0.5 * 511.0), 0, 511);
    int v = gy * 512 + gx;
    int vec = 1024 + 4 * plane;
    atomicAdd(bins[vec + v], 1u);
    uvec3 q = uvec3(c) >> 2u;
    int waveColour = vec + 262144 + col * 256 + y;
    int vecColour = vec + 262144 + 3 * plane + v;
    for (int k = 0; k < 3; k++) {
        atomicAdd(bins[waveColour + k * plane], q[k]);
        atomicAdd(bins[vecColour + k * 262144], q[k]);
    }
}
"""

private const val STRIP = 512

/** Headless GLES 3.1 compute. All calls must be made on the thread that created it. */
class ScopeEngine {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private val textures = IntArray(2)
    private val sizes = Array(2) { 0 to 0 }
    private var buffer = 0
    val maxTextureSize: Int

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL unavailable" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES3_BIT
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "OpenGL ES 3 is not supported"
        }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        surface = EGL14.eglCreatePbufferSurface(
            display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "Cannot create GL context" }
        val major = IntArray(1)
        val minor = IntArray(1)
        GLES20.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
        GLES20.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
        check(major[0] > 3 || (major[0] == 3 && minor[0] >= 1)) { "This device does not support OpenGL ES 3.1" }
        val max = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0)
        maxTextureSize = max[0]
        program = buildProgram()
    }

    private fun buildProgram(): Int {
        val shader = GLES20.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES20.glShaderSource(shader, SHADER)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(shader)}" }
        val result = GLES20.glCreateProgram()
        GLES20.glAttachShader(result, shader)
        GLES20.glLinkProgram(result)
        GLES20.glDeleteShader(shader)
        GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Program: ${GLES20.glGetProgramInfoLog(result)}" }
        return result
    }

    /** Slot 0 is image A, slot 1 is the comparison image B. */
    fun upload(bitmap: Bitmap, slot: Int = 0) {
        release(slot)
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        checkGl("upload")
        textures[slot] = id[0]
        sizes[slot] = bitmap.width to bitmap.height
    }

    fun has(slot: Int) = textures[slot] != 0

    fun release(slot: Int) {
        if (textures[slot] != 0) GLES20.glDeleteTextures(1, textures, slot)
        textures[slot] = 0
    }

    fun compute(preset: LumaPreset, slot: Int = 0): ScopeBins {
        val texture = textures[slot]
        check(texture != 0) { "No image" }
        val (width, height) = sizes[slot]
        val columns = minOf(width, MAX_COLUMNS)
        val size = ScopeBins.size(columns)
        val bytes = size * 4
        if (buffer == 0) {
            val id = IntArray(1)
            GLES20.glGenBuffers(1, id, 0)
            buffer = id[0]
        }
        GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        val zeros = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, zeros, GLES30.GL_DYNAMIC_READ)
        GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        fun location(name: String) = GLES20.glGetUniformLocation(program, name)
        GLES20.glUniform1i(location("uImage"), 0)
        GLES20.glUniform2i(location("uSize"), width, height)
        GLES20.glUniform1i(location("uColumns"), columns)
        GLES20.glUniform3i(location("uLuma"), preset.r, preset.g, preset.b)
        // Dispatch in strips so a very large image cannot trip the GPU watchdog.
        for (row in 0 until height step STRIP) {
            GLES20.glUniform1i(location("uRow"), row)
            GLES31.glDispatchCompute((width + 7) / 8, (minOf(STRIP, height - row) + 7) / 8, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
            GLES20.glFlush()
        }
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)

        val mapped = GLES30.glMapBufferRange(
            GLES31.GL_SHADER_STORAGE_BUFFER, 0, bytes, GLES30.GL_MAP_READ_BIT,
        ) as ByteBuffer
        val data = IntArray(size)
        mapped.order(ByteOrder.nativeOrder()).asIntBuffer().get(data)
        GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
        checkGl("compute")
        return ScopeBins(columns, data).also(::fillHistograms)
    }

    private fun checkGl(step: String) {
        val error = GLES20.glGetError()
        check(error == GLES20.GL_NO_ERROR) { "GL error 0x${error.toString(16)} during $step" }
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
    }
}
