package ru.acamera.watch;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Persistent OpenGL ES 2.0 video pipeline (adapted from GPLv3 android-airplay-server).
 * MediaCodec always decodes into this class's long-lived input SurfaceTexture.
 * Switching between fullscreen viewfinder, Workout background, and floating mini-viewfinder
 * simply rebinds the output EGL window surface without restarting MediaCodec or waiting for keyframes.
 */
public final class VideoPipeline {
    private static final String TAG = "ACam.GL";

    private static final String VERT =
            "attribute vec2 aPos;\n"
            + "attribute vec2 aTex;\n"
            + "uniform mat4 uTexMatrix;\n"
            + "varying vec2 vTex;\n"
            + "void main() {\n"
            + "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "  vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n"
            + "}\n";

    private static final String FRAG =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float;\n"
            + "varying vec2 vTex;\n"
            + "uniform samplerExternalOES sTex;\n"
            + "void main() {\n"
            + "  gl_FragColor = texture2D(sTex, vTex);\n"
            + "}\n";

    private static final FloatBuffer POS = makeBuffer(new float[] {
            -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f
    });
    private static final FloatBuffer TEX = makeBuffer(new float[] {
            0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f
    });

    private final Object lock = new Object();
    private Thread thread;
    private volatile boolean running = false;

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLConfig config;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private int winW = 0;
    private int winH = 0;

    private int oesTex = 0;
    private int program = 0;
    private int aPos = 0;
    private int aTex = 0;
    private int uTexMatrix = 0;
    private final float[] texMatrix = new float[16];
    private boolean hasFrame = false;

    private SurfaceTexture surfaceTexture;
    private volatile Surface inputSurface;

    private volatile boolean frameAvailable = false;
    private Surface pendingDisplay = null;
    private boolean displayDirty = false;
    private volatile int videoW = 0;
    private volatile int videoH = 0;

    private static FloatBuffer makeBuffer(float[] arr) {
        FloatBuffer fb = ByteBuffer.allocateDirect(arr.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        fb.put(arr);
        fb.position(0);
        return fb;
    }

    public Surface getInputSurface() {
        return inputSurface;
    }

    public void start() {
        synchronized (lock) {
            if (running) return;
            running = true;
            thread = new Thread(this::loop, "ACamVideoGL");
            thread.start();
            while (inputSurface == null && running) {
                try { lock.wait(); } catch (InterruptedException ignored) {}
            }
        }
    }

    public void setDisplaySurface(Surface surface) {
        synchronized (lock) {
            pendingDisplay = surface;
            displayDirty = true;
            lock.notifyAll();
            // When detaching a Surface, wait (bounded) so ACamVideoGL destroys EGLSurface
            // BEFORE caller calls surface.release(), preventing native EGL_BAD_SURFACE / SIGSEGV!
            if (surface == null && running && Thread.currentThread() != thread) {
                long deadline = SystemClock.elapsedRealtime() + 450L;
                while (displayDirty && running) {
                    long rem = deadline - SystemClock.elapsedRealtime();
                    if (rem <= 0L) break;
                    try { lock.wait(rem); } catch (InterruptedException ignored) { break; }
                }
            }
        }
    }

    public void setVideoSize(int w, int h) {
        videoW = w;
        videoH = h;
        SurfaceTexture st = surfaceTexture;
        if (st != null && w > 0 && h > 0) {
            try { st.setDefaultBufferSize(w, h); } catch (Throwable ignored) {}
        }
    }

    public void resetFrameState() {
        synchronized (lock) {
            hasFrame = false;
        }
    }

    public void release() {
        Thread t;
        synchronized (lock) {
            if (!running) return;
            running = false;
            pendingDisplay = null;
            displayDirty = true;
            lock.notifyAll();
            t = thread;
            thread = null;
        }
        if (t != null) {
            try { t.join(2000L); } catch (InterruptedException ignored) {}
        }
    }

    private void loop() {
        try {
            initEgl();
            initGl();
        } catch (Throwable t) {
            Log.e(TAG, "EGL/GL init failed", t);
            synchronized (lock) {
                running = false;
                lock.notifyAll();
            }
            return;
        }

        Matrix.setIdentityM(texMatrix, 0);
        synchronized (lock) {
            inputSurface = new Surface(surfaceTexture);
            lock.notifyAll();
        }

        while (true) {
            Surface newDisplay = null;
            boolean displayChanged = false;
            boolean doFrame = false;
            synchronized (lock) {
                while (running && !frameAvailable && !displayDirty) {
                    try { lock.wait(); } catch (InterruptedException ignored) {}
                }
                if (!running) break;
                if (displayDirty) {
                    newDisplay = pendingDisplay;
                    displayChanged = true;
                    displayDirty = false;
                }
                if (frameAvailable) {
                    frameAvailable = false;
                    doFrame = true;
                }
            }
            if (displayChanged) {
                bindDisplay(newDisplay);
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
            if (doFrame) consumeAndDraw();
        }

        releaseGl();
    }

    private void initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] vers = new int[2];
        EGL14.eglInitialize(display, vers, 0, vers, 1);

        int[] attribs = new int[] {
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0);
        if (configs[0] == null) throw new IllegalStateException("No EGLConfig");
        config = configs[0];

        int[] ctxAttribs = new int[] { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);

        int[] pbAttribs = new int[] { EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE };
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, pbAttribs, 0);
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
    }

    private void initGl() {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERT);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAG);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);

        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix");

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        oesTex = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        surfaceTexture = new SurfaceTexture(oesTex);
        if (videoW > 0 && videoH > 0) {
            surfaceTexture.setDefaultBufferSize(videoW, videoH);
        }
        surfaceTexture.setOnFrameAvailableListener(st -> {
            synchronized (lock) {
                frameAvailable = true;
                lock.notifyAll();
            }
        });
    }

    private int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }

    private void bindDisplay(Surface surface) {
        if (window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
            EGL14.eglDestroySurface(display, window);
            window = EGL14.EGL_NO_SURFACE;
        }
        if (surface == null || !surface.isValid()) return;
        try {
            int[] attribs = new int[] { EGL14.EGL_NONE };
            window = EGL14.eglCreateWindowSurface(display, config, surface, attribs, 0);
            if (window == EGL14.EGL_NO_SURFACE) {
                Log.w(TAG, "eglCreateWindowSurface failed: " + EGL14.eglGetError());
                return;
            }
            EGL14.eglMakeCurrent(display, window, window, context);
            int[] q = new int[1];
            EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, q, 0);
            winW = q[0];
            EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, q, 0);
            winH = q[0];
            // Immediately repaint last frame so returning from Workout shows picture instantly!
            if (hasFrame) render();
        } catch (Throwable t) {
            Log.w(TAG, "bindDisplay error: " + t.getMessage());
            window = EGL14.EGL_NO_SURFACE;
        }
    }

    private void consumeAndDraw() {
        if (surfaceTexture == null) return;
        try {
            if (window == EGL14.EGL_NO_SURFACE) {
                // Keep consuming frames offscreen while minimized so MediaCodec never stalls!
                EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
                surfaceTexture.updateTexImage();
                surfaceTexture.getTransformMatrix(texMatrix);
                hasFrame = true;
                return;
            }
            EGL14.eglMakeCurrent(display, window, window, context);
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
            hasFrame = true;
            render();
        } catch (Throwable t) {
            Log.w(TAG, "consumeAndDraw error: " + t.getMessage());
        }
    }

    private void render() {
        if (window == EGL14.EGL_NO_SURFACE || winW <= 0 || winH <= 0) return;
        GLES20.glViewport(0, 0, winW, winH);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, POS);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, TEX);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aTex);
        if (!EGL14.eglSwapBuffers(display, window)) {
            int err = EGL14.eglGetError();
            Log.w(TAG, "eglSwapBuffers failed err=0x" + Integer.toHexString(err) + " -> unbinding dead surface");
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
            EGL14.eglDestroySurface(display, window);
            window = EGL14.EGL_NO_SURFACE;
        }
    }

    private void releaseGl() {
        if (surfaceTexture != null) {
            try { surfaceTexture.release(); } catch (Throwable ignored) {}
            surfaceTexture = null;
        }
        if (inputSurface != null) {
            try { inputSurface.release(); } catch (Throwable ignored) {}
            inputSurface = null;
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window);
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer);
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
        }
        window = EGL14.EGL_NO_SURFACE;
        pbuffer = EGL14.EGL_NO_SURFACE;
        context = EGL14.EGL_NO_CONTEXT;
        display = EGL14.EGL_NO_DISPLAY;
    }
}
