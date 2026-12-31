package dev.freebuff.cardisplay;

import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Renders the virtual display's output into the Android Auto surface.
 *
 * The virtual display writes into our SurfaceTexture (input surface). This compositor
 * draws that texture into the visible-area rectangle of the AA surface, so the picture is
 * never stretched by system bars or overlays.
 */
public final class DisplayCompositor implements SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "DisplayCompositor";
    private static final long CURSOR_IDLE_DELAY_MS = 1500L;
    private static final long CURSOR_FADE_MS = 300L;
    private static final long CURSOR_FRAME_MS = 16L;
    private static final long CAPTURE_INTERVAL_MS = 32L;

    private static final String VERTEX_SHADER =
            "attribute vec4 aPosition;\n"
                    + "attribute vec2 aTexCoord;\n"
                    + "uniform mat4 uTexMatrix;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_Position = aPosition;\n"
                    + "    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;\n"
                    + "}\n";

    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "uniform samplerExternalOES sTexture;\n"
                    + "void main() {\n"
                    + "    gl_FragColor = texture2D(sTexture, vTexCoord);\n"
                    + "}\n";

    private static final String VERTEX_SHADER_PLAIN =
            "attribute vec4 aPosition;\n"
                    + "attribute vec2 aTexCoord;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_Position = aPosition;\n"
                    + "    vTexCoord = aTexCoord;\n"
                    + "}\n";

    private static final String FRAGMENT_SHADER_2D =
            "precision mediump float;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "uniform sampler2D sTexture;\n"
                    + "void main() {\n"
                    + "    gl_FragColor = texture2D(sTexture, vTexCoord);\n"
                    + "}\n";

    private final Surface outputSurface;
    private final int outputWidth;
    private final int outputHeight;
    private int inputWidth;
    private int inputHeight;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final CountDownLatch ready = new CountDownLatch(1);
    private final Rect viewport = new Rect();

    private SurfaceTexture surfaceTexture;
    private Surface inputSurface;
    private Thread renderThread;
    private boolean running = true;
    private boolean released;
    private boolean frameAvailable;
    private boolean viewportDirty = true;
    private boolean cursorVisible;
    private float cursorX = 0.5f;
    private float cursorY = 0.5f;
    private float cursorSize = 24f;
    private boolean cursorDirty = true;
    private long cursorLastActivity;
    private float cursorAlpha;
    private volatile String initError;

    // Video delay state. The render thread keeps a ring of offscreen frames.
    private long videoDelayMs;
    private boolean delayDirty = true;
    private int inputProgram;
    private int inputPositionLocation;
    private int inputTexCoordLocation;
    private int inputTexMatrixLocation;
    private int inputTextureLocation;
    private int blitProgram;
    private int blitPositionLocation;
    private int blitTexCoordLocation;
    private int blitTextureLocation;
    private int captureFbo;
    private int ringWidth;
    private int ringHeight;
    private long lastCaptureAtMs;
    private final ArrayDeque<DelayedFrame> pendingFrames = new ArrayDeque<>();
    private final ArrayDeque<Integer> freeRingTextures = new ArrayDeque<>();
    private DelayedFrame currentFrame;

    private static final class DelayedFrame {
        final int textureId;
        final long capturedAtMs;

        DelayedFrame(int textureId, long capturedAtMs) {
            this.textureId = textureId;
            this.capturedAtMs = capturedAtMs;
        }
    }

    public DisplayCompositor(Surface outputSurface, int outputWidth, int outputHeight,
            int inputWidth, int inputHeight, Rect viewport) {
        this.outputSurface = outputSurface;
        this.outputWidth = Math.max(1, outputWidth);
        this.outputHeight = Math.max(1, outputHeight);
        this.inputWidth = Math.max(1, inputWidth);
        this.inputHeight = Math.max(1, inputHeight);
        setViewport(viewport);
        renderThread = new Thread(this::renderLoop, "DisplayCompositor");
        renderThread.start();
        try {
            if (!ready.await(3, TimeUnit.SECONDS)) {
                initError = "timed out waiting for EGL setup";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            initError = "interrupted waiting for EGL setup";
        }
        if (initError != null || surfaceTexture == null || inputSurface == null) {
            String error = initError != null ? initError : "EGL setup produced no surface";
            release();
            throw new IllegalStateException(error);
        }
    }

    public Surface getInputSurface() {
        return inputSurface;
    }

    /** Updates the buffer size of the virtual display output surface after a resize. */
    public void setInputSize(int width, int height) {
        int safeWidth = Math.max(1, width);
        int safeHeight = Math.max(1, height);
        synchronized (lock) {
            inputWidth = safeWidth;
            inputHeight = safeHeight;
            if (surfaceTexture != null) {
                surfaceTexture.setDefaultBufferSize(safeWidth, safeHeight);
            }
        }
    }

    public void setViewport(Rect rect) {
        Rect copy = new Rect(rect);
        if (!copy.intersect(0, 0, outputWidth, outputHeight)) {
            copy.setEmpty();
        }
        synchronized (lock) {
            viewport.set(copy);
            viewportDirty = true;
            lock.notifyAll();
        }
    }

    /** Sets how long video frames are held before they are drawn. Zero disables the delay. */
    public void setVideoDelayMs(long delayMs) {
        long safe = Math.max(0L, Math.min(VehicleState.MAX_VIDEO_DELAY_MS, delayMs));
        synchronized (lock) {
            if (videoDelayMs == safe) {
                return;
            }
            videoDelayMs = safe;
            delayDirty = true;
            lock.notifyAll();
        }
    }

    /** Sets the pointer size in virtual-display pixels. */
    public void setCursorSize(float sizePx) {
        float safeSize = Math.max(8f, sizePx);
        synchronized (lock) {
            if (cursorSize == safeSize) {
                return;
            }
            cursorSize = safeSize;
            cursorDirty = true;
            lock.notifyAll();
        }
    }

    /** Shows or hides the pointer. Fractions are relative to the virtual display. */
    public void setCursor(boolean visible, float xFraction, float yFraction) {
        float safeX = clamp01(xFraction);
        float safeY = clamp01(yFraction);
        synchronized (lock) {
            boolean changed = cursorVisible != visible
                    || Math.abs(cursorX - safeX) >= 0.0001f
                    || Math.abs(cursorY - safeY) >= 0.0001f;
            boolean faded = cursorAlpha < 1f;
            cursorVisible = visible;
            cursorX = safeX;
            cursorY = safeY;
            if (visible) {
                cursorLastActivity = SystemClock.uptimeMillis();
                cursorAlpha = 1f;
                if (!changed && !faded) {
                    return;
                }
            } else {
                if (!changed) {
                    return;
                }
                cursorAlpha = 0f;
            }
            cursorDirty = true;
            lock.notifyAll();
        }
    }

    @Override
    public void onFrameAvailable(SurfaceTexture surfaceTexture) {
        synchronized (lock) {
            frameAvailable = true;
            lock.notifyAll();
        }
    }

    public void release() {
        synchronized (lock) {
            if (released) {
                return;
            }
            released = true;
            running = false;
            lock.notifyAll();
        }
        if (renderThread != null && renderThread != Thread.currentThread()) {
            try {
                renderThread.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void renderLoop() {
        EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        SurfaceTexture texture = null;
        Surface textureSurface = null;
        int program = 0;
        int textureId = 0;
        CursorRenderer cursorRenderer = null;
        boolean readyCounted = false;
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                throw new IllegalStateException("eglGetDisplay failed");
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw new IllegalStateException("eglInitialize failed");
            }

            int[] configAttribs = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1,
                     numConfigs, 0) || numConfigs[0] <= 0) {
                throw new IllegalStateException("eglChooseConfig failed");
            }
            EGLConfig config = configs[0];

            int[] contextAttribs = {
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE
            };
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT,
                    contextAttribs, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                throw new IllegalStateException("eglCreateContext failed");
            }

            int[] surfaceAttribs = {EGL14.EGL_NONE};
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, outputSurface,
                    surfaceAttribs, 0);
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                throw new IllegalStateException("eglCreateWindowSurface failed");
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw new IllegalStateException("eglMakeCurrent failed");
            }

            int vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
            int fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertexShader);
            GLES20.glAttachShader(program, fragmentShader);
            GLES20.glLinkProgram(program);
            int[] linked = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
            if (linked[0] == 0) {
                throw new IllegalStateException("Program link failed: "
                        + GLES20.glGetProgramInfoLog(program));
            }
            GLES20.glDeleteShader(vertexShader);
            GLES20.glDeleteShader(fragmentShader);

            int positionLocation = GLES20.glGetAttribLocation(program, "aPosition");
            int texCoordLocation = GLES20.glGetAttribLocation(program, "aTexCoord");
            int texMatrixLocation = GLES20.glGetUniformLocation(program, "uTexMatrix");
            int textureLocation = GLES20.glGetUniformLocation(program, "sTexture");
            inputProgram = program;
            inputPositionLocation = positionLocation;
            inputTexCoordLocation = texCoordLocation;
            inputTexMatrixLocation = texMatrixLocation;
            inputTextureLocation = textureLocation;

            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            textureId = textures[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            CursorRenderer cursor = null;
            try {
                cursor = new CursorRenderer();
            } catch (Throwable t) {
                Log.w(TAG, "Cursor overlay unavailable", t);
            }
            cursorRenderer = cursor;

            int textureWidth;
            int textureHeight;
            synchronized (lock) {
                textureWidth = inputWidth;
                textureHeight = inputHeight;
            }
            texture = new SurfaceTexture(textureId);
            texture.setDefaultBufferSize(textureWidth, textureHeight);
            texture.setOnFrameAvailableListener(this, mainHandler);
            textureSurface = new Surface(texture);

            FloatBuffer positions = floatBuffer(new float[] {
                    -1f, -1f,
                    1f, -1f,
                    -1f, 1f,
                    1f, 1f
            });
            FloatBuffer texCoords = floatBuffer(new float[] {
                    0f, 0f,
                    1f, 0f,
                    0f, 1f,
                    1f, 1f
            });

            int blitVertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER_PLAIN);
            int blitFragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_2D);
            blitProgram = GLES20.glCreateProgram();
            GLES20.glAttachShader(blitProgram, blitVertexShader);
            GLES20.glAttachShader(blitProgram, blitFragmentShader);
            GLES20.glLinkProgram(blitProgram);
            int[] blitLinked = new int[1];
            GLES20.glGetProgramiv(blitProgram, GLES20.GL_LINK_STATUS, blitLinked, 0);
            if (blitLinked[0] == 0) {
                throw new IllegalStateException("Blit program link failed: "
                        + GLES20.glGetProgramInfoLog(blitProgram));
            }
            GLES20.glDeleteShader(blitVertexShader);
            GLES20.glDeleteShader(blitFragmentShader);
            blitPositionLocation = GLES20.glGetAttribLocation(blitProgram, "aPosition");
            blitTexCoordLocation = GLES20.glGetAttribLocation(blitProgram, "aTexCoord");
            blitTextureLocation = GLES20.glGetUniformLocation(blitProgram, "sTexture");

            int[] framebuffers = new int[1];
            GLES20.glGenFramebuffers(1, framebuffers, 0);
            captureFbo = framebuffers[0];

            synchronized (lock) {
                surfaceTexture = texture;
                inputSurface = textureSurface;
            }
            ready.countDown();
            readyCounted = true;

            float[] texMatrix = new float[16];
            boolean haveFrame = false;
            long activeDelayMs = 0L;

            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glViewport(0, 0, outputWidth, outputHeight);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            EGL14.eglSwapBuffers(eglDisplay, eglSurface);

            while (true) {
                boolean newFrame;
                boolean redraw;
                Rect drawRect;
                boolean cursorVisibleNow;
                float cursorXNow;
                float cursorYNow;
                float cursorSizeNow;
                float cursorAlphaNow;
                int cursorInputWidth;
                int cursorInputHeight;
                long delayMsNow;
                boolean delayChangedNow;
                synchronized (lock) {
                    while (true) {
                        if (!running) {
                            break;
                        }
                        if (frameAvailable || viewportDirty || cursorDirty || delayDirty) {
                            break;
                        }
                        long now = SystemClock.uptimeMillis();
                        long waitMs = 500L;
                        boolean fadeDue = false;
                        if (cursorVisible) {
                            long idle = now - cursorLastActivity;
                            if (idle < CURSOR_IDLE_DELAY_MS) {
                                waitMs = Math.min(waitMs,
                                        CURSOR_IDLE_DELAY_MS - idle + 1L);
                            } else if (cursorAlpha > 0f) {
                                waitMs = Math.min(waitMs, CURSOR_FRAME_MS);
                                fadeDue = true;
                            }
                        }
                        boolean delayedDue = false;
                        if (activeDelayMs > 0L && !pendingFrames.isEmpty()) {
                            long dueAt = pendingFrames.peekFirst().capturedAtMs
                                    + activeDelayMs;
                            long remaining = dueAt - now;
                            if (remaining <= 0L) {
                                delayedDue = true;
                            } else {
                                waitMs = Math.min(waitMs, remaining);
                            }
                        }
                        lock.wait(waitMs);
                        if (fadeDue || delayedDue) {
                            break;
                        }
                    }
                    if (!running) {
                        break;
                    }
                    long now = SystemClock.uptimeMillis();
                    float alpha = 0f;
                    if (cursorVisible) {
                        long idle = now - cursorLastActivity;
                        if (idle <= CURSOR_IDLE_DELAY_MS) {
                            alpha = 1f;
                        } else {
                            long fading = idle - CURSOR_IDLE_DELAY_MS;
                            alpha = Math.max(0f, 1f - fading / (float) CURSOR_FADE_MS);
                        }
                    }
                    boolean alphaChanged = Math.abs(alpha - cursorAlpha) > 0.001f;
                    cursorAlpha = alpha;
                    cursorAlphaNow = alpha;
                    newFrame = frameAvailable;
                    redraw = newFrame || viewportDirty || cursorDirty || alphaChanged;
                    frameAvailable = false;
                    viewportDirty = false;
                    cursorDirty = false;
                    delayMsNow = videoDelayMs;
                    delayChangedNow = delayDirty;
                    delayDirty = false;
                    drawRect = new Rect(viewport);
                    cursorVisibleNow = cursorVisible;
                    cursorXNow = cursorX;
                    cursorYNow = cursorY;
                    cursorSizeNow = cursorSize;
                    cursorInputWidth = inputWidth;
                    cursorInputHeight = inputHeight;
                }
                if (delayChangedNow || delayMsNow != activeDelayMs) {
                    if (delayMsNow <= 0L) {
                        releaseDelayedFrames();
                        trimFreeRingTextures(0L);
                    }
                    activeDelayMs = delayMsNow;
                    redraw = true;
                }

                if (newFrame) {
                    texture.updateTexImage();
                    texture.getTransformMatrix(texMatrix);
                    haveFrame = true;
                }

                boolean frameChanged = false;
                if (activeDelayMs > 0L && haveFrame) {
                    long now = SystemClock.uptimeMillis();
                    boolean sizeMismatch = ringWidth != cursorInputWidth
                            || ringHeight != cursorInputHeight;
                    boolean ringEmpty = currentFrame == null && pendingFrames.isEmpty();
                    boolean dueCapture = now - lastCaptureAtMs >= CAPTURE_INTERVAL_MS;
                    if (ringEmpty || (newFrame && (dueCapture || sizeMismatch))) {
                        DelayedFrame captured = captureDelayedFrame(textureId, texMatrix,
                                cursorInputWidth, cursorInputHeight, positions, texCoords);
                        if (captured != null) {
                            lastCaptureAtMs = captured.capturedAtMs;
                            if (currentFrame == null && pendingFrames.isEmpty()) {
                                currentFrame = captured;
                                frameChanged = true;
                            } else {
                                pendingFrames.addLast(captured);
                            }
                        }
                    }
                    long nowPresent = SystemClock.uptimeMillis();
                    while (!pendingFrames.isEmpty()
                            && pendingFrames.peekFirst().capturedAtMs + activeDelayMs
                                    <= nowPresent) {
                        DelayedFrame next = pendingFrames.pollFirst();
                        if (currentFrame != null) {
                            recycleRingTexture(currentFrame.textureId);
                        }
                        currentFrame = next;
                        frameChanged = true;
                    }
                    prunePendingFrames((int) activeDelayMs);
                    trimFreeRingTextures(activeDelayMs);
                }

                if (!redraw && !frameChanged) {
                    continue;
                }

                GLES20.glViewport(0, 0, outputWidth, outputHeight);
                GLES20.glClearColor(0f, 0f, 0f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

                if (haveFrame && !drawRect.isEmpty()) {
                    // GL viewport origin is bottom-left; Rect uses top-left coordinates.
                    int vx = drawRect.left;
                    int vy = outputHeight - drawRect.bottom;
                    GLES20.glViewport(vx, vy, drawRect.width(), drawRect.height());
                    if (activeDelayMs > 0L) {
                        if (currentFrame != null) {
                            drawRingFrame(currentFrame.textureId, positions, texCoords);
                        }
                    } else {
                        GLES20.glUseProgram(program);
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                        GLES20.glUniform1i(textureLocation, 0);
                        GLES20.glUniformMatrix4fv(texMatrixLocation, 1, false, texMatrix, 0);

                        positions.position(0);
                        GLES20.glEnableVertexAttribArray(positionLocation);
                        GLES20.glVertexAttribPointer(positionLocation, 2, GLES20.GL_FLOAT,
                                false, 0, positions);
                        texCoords.position(0);
                        GLES20.glEnableVertexAttribArray(texCoordLocation);
                        GLES20.glVertexAttribPointer(texCoordLocation, 2, GLES20.GL_FLOAT,
                                false, 0, texCoords);

                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                        GLES20.glDisableVertexAttribArray(positionLocation);
                        GLES20.glDisableVertexAttribArray(texCoordLocation);
                        GLES20.glUseProgram(0);
                    }
                    if (cursorRenderer != null && cursorVisibleNow && cursorAlphaNow > 0.001f) {
                        // The GL viewport is the display area, so the pointer clips to it.
                        cursorRenderer.draw(drawRect.width(), drawRect.height(),
                                cursorInputWidth, cursorInputHeight,
                                cursorXNow, cursorYNow, cursorSizeNow, cursorAlphaNow);
                    }
                }

                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    Log.w(TAG, "eglSwapBuffers failed: 0x"
                            + Integer.toHexString(EGL14.eglGetError()));
                }
            }
        } catch (Throwable t) {
            initError = String.valueOf(t);
            Log.e(TAG, "Render thread stopped", t);
        } finally {
            if (!readyCounted) {
                ready.countDown();
            }
            synchronized (lock) {
                running = false;
            }
            try {
                if (cursorRenderer != null) {
                    cursorRenderer.release();
                    cursorRenderer = null;
                }
                if (program != 0) {
                    GLES20.glDeleteProgram(program);
                }
                if (blitProgram != 0) {
                    GLES20.glDeleteProgram(blitProgram);
                    blitProgram = 0;
                }
                deleteAllRingTextures();
                if (captureFbo != 0) {
                    GLES20.glDeleteFramebuffers(1, new int[] {captureFbo}, 0);
                    captureFbo = 0;
                }
                if (textureId != 0) {
                    GLES20.glDeleteTextures(1, new int[] {textureId}, 0);
                }
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (eglSurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(eglDisplay, eglSurface);
                    }
                    if (eglContext != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(eglDisplay, eglContext);
                    }
                    EGL14.eglTerminate(eglDisplay);
                }
            } catch (Throwable t) {
                Log.w(TAG, "EGL cleanup failed", t);
            }
            if (texture != null) {
                try {
                    texture.release();
                } catch (Throwable ignored) {
                }
            }
            if (textureSurface != null) {
                try {
                    textureSurface.release();
                } catch (Throwable ignored) {
                }
            }
            synchronized (lock) {
                surfaceTexture = null;
                inputSurface = null;
            }
        }
    }

    private DelayedFrame captureDelayedFrame(int externalTextureId, float[] texMatrix,
            int width, int height, FloatBuffer positions, FloatBuffer texCoords) {
        if (width <= 0 || height <= 0 || captureFbo == 0) {
            return null;
        }
        if (ringWidth != width || ringHeight != height) {
            deleteAllRingTextures();
            ringWidth = width;
            ringHeight = height;
        }
        int texture = acquireRingTexture();
        if (texture == 0) {
            return null;
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, captureFbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
                != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            recycleRingTexture(texture);
            return null;
        }
        GLES20.glViewport(0, 0, width, height);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glUseProgram(inputProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId);
        GLES20.glUniform1i(inputTextureLocation, 0);
        GLES20.glUniformMatrix4fv(inputTexMatrixLocation, 1, false, texMatrix, 0);
        positions.position(0);
        GLES20.glEnableVertexAttribArray(inputPositionLocation);
        GLES20.glVertexAttribPointer(inputPositionLocation, 2, GLES20.GL_FLOAT,
                false, 0, positions);
        texCoords.position(0);
        GLES20.glEnableVertexAttribArray(inputTexCoordLocation);
        GLES20.glVertexAttribPointer(inputTexCoordLocation, 2, GLES20.GL_FLOAT,
                false, 0, texCoords);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(inputPositionLocation);
        GLES20.glDisableVertexAttribArray(inputTexCoordLocation);
        GLES20.glUseProgram(0);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, 0, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        return new DelayedFrame(texture, SystemClock.uptimeMillis());
    }

    private void drawRingFrame(int texture, FloatBuffer positions, FloatBuffer texCoords) {
        GLES20.glUseProgram(blitProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glUniform1i(blitTextureLocation, 0);
        positions.position(0);
        GLES20.glEnableVertexAttribArray(blitPositionLocation);
        GLES20.glVertexAttribPointer(blitPositionLocation, 2, GLES20.GL_FLOAT,
                false, 0, positions);
        texCoords.position(0);
        GLES20.glEnableVertexAttribArray(blitTexCoordLocation);
        GLES20.glVertexAttribPointer(blitTexCoordLocation, 2, GLES20.GL_FLOAT,
                false, 0, texCoords);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(blitPositionLocation);
        GLES20.glDisableVertexAttribArray(blitTexCoordLocation);
        GLES20.glUseProgram(0);
    }

    private int acquireRingTexture() {
        if (!freeRingTextures.isEmpty()) {
            return freeRingTextures.pollFirst();
        }
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        int texture = ids[0];
        if (texture == 0) {
            return 0;
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                ringWidth, ringHeight, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        return texture;
    }

    private void recycleRingTexture(int texture) {
        if (texture != 0) {
            freeRingTextures.addLast(texture);
        }
    }

    private void deleteRingTexture(int texture) {
        if (texture != 0) {
            GLES20.glDeleteTextures(1, new int[] {texture}, 0);
        }
    }

    private void releaseDelayedFrames() {
        while (!pendingFrames.isEmpty()) {
            recycleRingTexture(pendingFrames.pollFirst().textureId);
        }
        if (currentFrame != null) {
            recycleRingTexture(currentFrame.textureId);
            currentFrame = null;
        }
    }

    private void deleteAllRingTextures() {
        releaseDelayedFrames();
        while (!freeRingTextures.isEmpty()) {
            deleteRingTexture(freeRingTextures.pollFirst());
        }
    }

    private void prunePendingFrames(int delayMs) {
        if (delayMs <= 0) {
            return;
        }
        int capacity = (int) ((delayMs + CAPTURE_INTERVAL_MS - 1L) / CAPTURE_INTERVAL_MS) + 4;
        while (pendingFrames.size() > capacity) {
            recycleRingTexture(pendingFrames.pollFirst().textureId);
        }
    }

    private void trimFreeRingTextures(long delayMs) {
        int maxFree = delayMs <= 0L ? 0
                : (int) ((delayMs + CAPTURE_INTERVAL_MS - 1L) / CAPTURE_INTERVAL_MS) + 5;
        while (freeRingTextures.size() > maxFree) {
            deleteRingTexture(freeRingTextures.pollFirst());
        }
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0.5f;
        }
        return Math.max(0f, Math.min(1f, value));
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return shader;
    }

    private static FloatBuffer floatBuffer(float[] values) {
        FloatBuffer buffer = ByteBuffer.allocateDirect(values.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        buffer.put(values);
        buffer.position(0);
        return buffer;
    }
}
