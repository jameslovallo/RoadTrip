package dev.freebuff.cardisplay;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Draws an Android-style arrow pointer over the composited virtual display. */
final class CursorRenderer {
    private static final String VERTEX_SHADER =
            "attribute vec2 aPosition;\n"
                    + "attribute vec2 aTexCoord;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_Position = vec4(aPosition, 0.0, 1.0);\n"
                    + "    vTexCoord = aTexCoord;\n"
                    + "}\n";

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n"
                    + "uniform sampler2D sTexture;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_FragColor = texture2D(sTexture, vTexCoord);\n"
                    + "}\n";

    private static final float DESIGN_SIZE = 24f;
    private static final float TIP_X = 1.5f;
    private static final float TIP_Y = 1.5f;
    private static final FloatBuffer TEX_COORDS = floatBuffer(new float[] {
            0f, 0f,
            0f, 1f,
            1f, 0f,
            1f, 1f
    });

    private final int program;
    private final int texture;
    private final int positionLocation;
    private final int texCoordLocation;
    private final int textureLocation;
    private final FloatBuffer positions = floatBuffer(new float[8]);

    CursorRenderer() {
        int vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program = GLES20.glCreateProgram();
        if (program == 0) {
            throw new IllegalStateException("Could not create cursor program");
        }
        GLES20.glAttachShader(program, vertexShader);
        GLES20.glAttachShader(program, fragmentShader);
        GLES20.glLinkProgram(program);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(program);
            GLES20.glDeleteProgram(program);
            throw new IllegalStateException("Cursor program link failed: " + log);
        }
        GLES20.glDeleteShader(vertexShader);
        GLES20.glDeleteShader(fragmentShader);
        positionLocation = GLES20.glGetAttribLocation(program, "aPosition");
        texCoordLocation = GLES20.glGetAttribLocation(program, "aTexCoord");
        textureLocation = GLES20.glGetUniformLocation(program, "sTexture");

        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        texture = textures[0];
        if (texture == 0) {
            GLES20.glDeleteProgram(program);
            throw new IllegalStateException("Could not create cursor texture");
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE);
        Bitmap bitmap = createCursorBitmap();
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
        bitmap.recycle();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
    }

    /**
     * Draws the pointer in the current GL viewport. Fractions are relative to the full
     * virtual display. The caller sets the GL viewport to the display area first.
     */
    void draw(int viewportWidth, int viewportHeight, int inputWidth, int inputHeight,
            float xFraction, float yFraction, float sizePx) {
        if (viewportWidth <= 0 || viewportHeight <= 0 || inputWidth <= 0 || inputHeight <= 0) {
            return;
        }
        float screenWidth = viewportWidth;
        float screenHeight = viewportHeight;
        float sizeX = sizePx * screenWidth / inputWidth;
        float sizeY = sizePx * screenHeight / inputHeight;
        float left = xFraction * screenWidth - sizeX * (TIP_X / DESIGN_SIZE);
        float top = yFraction * screenHeight - sizeY * (TIP_Y / DESIGN_SIZE);
        float right = left + sizeX;
        float bottom = top + sizeY;

        positions.clear();
        positions.put(ndcX(left, screenWidth));
        positions.put(ndcY(top, screenHeight));
        positions.put(ndcX(left, screenWidth));
        positions.put(ndcY(bottom, screenHeight));
        positions.put(ndcX(right, screenWidth));
        positions.put(ndcY(top, screenHeight));
        positions.put(ndcX(right, screenWidth));
        positions.put(ndcY(bottom, screenHeight));
        positions.position(0);

        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glUniform1i(textureLocation, 0);

        positions.position(0);
        GLES20.glEnableVertexAttribArray(positionLocation);
        GLES20.glVertexAttribPointer(positionLocation, 2, GLES20.GL_FLOAT, false, 0,
                positions);
        TEX_COORDS.position(0);
        GLES20.glEnableVertexAttribArray(texCoordLocation);
        GLES20.glVertexAttribPointer(texCoordLocation, 2, GLES20.GL_FLOAT, false, 0,
                TEX_COORDS);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(positionLocation);
        GLES20.glDisableVertexAttribArray(texCoordLocation);
        GLES20.glUseProgram(0);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    void release() {
        if (texture != 0) {
            GLES20.glDeleteTextures(1, new int[] {texture}, 0);
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program);
        }
    }

    private static Bitmap createCursorBitmap() {
        int bitmapSize = 96;
        float scale = bitmapSize / DESIGN_SIZE;
        Bitmap bitmap = Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Path path = new Path();
        path.moveTo(1.5f * scale, 1.5f * scale);
        path.lineTo(1.5f * scale, 20.5f * scale);
        path.lineTo(6.4f * scale, 15.8f * scale);
        path.lineTo(10.2f * scale, 22.5f * scale);
        path.lineTo(13.2f * scale, 21f * scale);
        path.lineTo(9.5f * scale, 14.3f * scale);
        path.lineTo(16f * scale, 14.3f * scale);
        path.close();

        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setColor(Color.argb(90, 0, 0, 0));
        shadow.setStyle(Paint.Style.FILL);
        canvas.save();
        canvas.translate(0.6f * scale, 0.9f * scale);
        canvas.drawPath(path, shadow);
        canvas.restore();

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.WHITE);
        fill.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, fill);

        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setColor(Color.BLACK);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(1.5f * scale);
        outline.setStrokeJoin(Paint.Join.ROUND);
        outline.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawPath(path, outline);
        return bitmap;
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
            throw new IllegalStateException("Cursor shader compile failed: " + log);
        }
        return shader;
    }

    private static float ndcX(float x, float width) {
        return (x / width) * 2f - 1f;
    }

    private static float ndcY(float y, float height) {
        return 1f - (y / height) * 2f;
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
