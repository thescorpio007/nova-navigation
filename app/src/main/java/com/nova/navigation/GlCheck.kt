package com.nova.navigation

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20

/**
 * Build 99: the map engine needs an OpenGL ES 3.0 context. Some devices (car boxes) cannot give one, and the engine then
 * crashes on its own thread at every start. Before the map is made Nova asks for such a context itself; if there is none the
 * map is left off with a clear message instead of a crash loop. A crash of the engine itself is counted per build:
 * the first one makes the next start use the TextureView map, the second one switches the map off until the next update.
 */
object GlCheck {
    private fun sp(c: Context) = c.getSharedPreferences("nova_gl", Context.MODE_PRIVATE)

    private fun sync(c: Context) {
        val p = sp(c)
        val b = BuildInfo.label(c)
        if (p.getString("build", "") != b) p.edit().clear().putString("build", b).commit()
    }

    fun mode(c: Context): Int = try { sync(c); sp(c).getInt("mode", 0) } catch (_: Throwable) { 0 }

    /** The map engine crashed with an OpenGL error. */
    fun noteCrash(c: Context) {
        try { sync(c); sp(c).edit().putInt("mode", sp(c).getInt("mode", 0) + 1).commit() } catch (_: Throwable) {}
    }

    /** Returns null when the map may start, else the notice to show in its place. */
    fun blocked(c: Context): String? {
        if (NovaFlavor.LITE) return null   // Nova Lite draws its own map: no OpenGL ES 3.0 needed
        if (mode(c) >= 2) {
            NovaLog.warn("GL", "The map engine stopped twice with an OpenGL error on this build; map left off")
            return "The map engine stopped twice on this device because of an OpenGL error, so the map is off until the next Nova update. Details are in Issues & history."
        }
        val why = probe()
        if (why != null) {
            NovaLog.warn("GL", "No OpenGL ES 3.0 context on this device: $why")
            return "The map engine cannot start on this device: it needs OpenGL ES 3.0 and this device did not give it. Nova's other screens still work. Details are in Issues & history."
        }
        if (mode(c) == 1) NovaLog.info("GL", "Safe map mode (TextureView) after an OpenGL error")
        return null
    }

    private fun probe(): String? {
        var dpy: EGLDisplay? = null
        var ctx: EGLContext? = null
        var surf: EGLSurface? = null
        try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (dpy == null || dpy == EGL14.EGL_NO_DISPLAY) return "no display"
            val v = IntArray(2)
            if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) return "eglInitialize failed"
            val attrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_STENCIL_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) return "no ES 3.0 configuration (EGL ${v[0]}.${v[1]})"
            ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) return "context not created (EGL error ${EGL14.eglGetError()})"
            surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            if (EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) {
                NovaLog.info("GL", "OpenGL ES ${GLES20.glGetString(GLES20.GL_VERSION)} · ${GLES20.glGetString(GLES20.GL_RENDERER)}")
            }
            return null
        } catch (e: Throwable) {
            return "check failed: ${e.message}"
        } finally {
            try {
                if (dpy != null && dpy != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (surf != null) EGL14.eglDestroySurface(dpy, surf)
                    if (ctx != null && ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                }
            } catch (_: Throwable) {}
        }
    }
}
