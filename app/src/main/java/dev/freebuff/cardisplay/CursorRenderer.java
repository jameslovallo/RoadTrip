package dev.freebuff.cardisplay;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import androidx.core.graphics.PathParser;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Draws the AOSP pointer arrow over the composited virtual display. */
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
                    + "uniform float uAlpha;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_FragColor = texture2D(sTexture, vTexCoord) * uAlpha;\n"
                    + "}\n";

    private static final float DESIGN_SIZE = 24f;
    // Hotspot from AOSP pointer_arrow_vector_icon.xml (4.5, 3.5 dp on a 24 dp canvas).
    private static final float TIP_X = 4.5f;
    private static final float TIP_Y = 3.5f;

    // AOSP pointer_arrow_vector: a black arrow with a white outline.
    private static final String FILL_PATH =
            "M16.34 11.18 6.77 4.02a1.78 1.78 0 0 0-1.88-.17c-.63.31-1 .91-1 1.6l.01 "
                    + "11.96c0 .9.6 1.46 1.15 1.67a1.74 1.74 0 0 0 1.98-.45l2.96-3.19c.3-.32.7-.52 "
                    + "1.13-.56l4.33-.47a1.8 1.8 0 0 0 .89-3.23z";
    private static final String OUTLINE_PATH =
            "M16.94 10.38 7.37 3.22a2.77 2.77 0 0 0-2.93-.27 2.75 2.75 0 0 0-1.55 2.51l.01 "
                    + "11.95a2.78 2.78 0 0 0 2.82 2.8c.77 0 1.5-.32 2.03-.9l2.97-3.19a.8.8 0 0 1 "
                    + ".5-.25l4.34-.46a2.76 2.76 0 0 0 2.4-2.05 2.8 2.8 0 0 0-1.02-2.98zM17 13.1a1.77 "
                    + "1.77 0 0 1-1.55 1.31l-4.33.47a1.8 1.8 0 0 0-1.13.56l-2.97 3.2c-.4.42-.86.57-1.3"
                    + ".57-.24 0-.48-.05-.68-.13a1.77 1.77 0 0 1-1.14-1.67V5.46a1.81 1.81 0 0 1 "
                    + "1.8-1.8c.38 0 .75.11 1.07.36l9.57 7.16c.72.54.81 1.35.66 1.92z";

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
    private final int alphaLocation;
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
        alphaLocation = GLES20.glGetUniformLocation(program, "uAlpha");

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
            float xFraction, float yFraction, float sizePx, float alpha) {
        if (viewportWidth <= 0 || viewportHeight <= 0 || inputWidth <= 0 || inputHeight <= 0
                || alpha <= 0f) {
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
        // Cursor bitmap pixels are premultiplied by the Android Canvas.
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glUniform1i(textureLocation, 0);
        GLES20.glUniform1f(alphaLocation, Math.min(1f, alpha));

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

        Path fillPath = PathParser.createPathFromPathData(FILL_PATH);
        Path outlinePath = PathParser.createPathFromPathData(OUTLINE_PATH);
        if (fillPath == null || outlinePath == null) {
            bitmap.recycle();
            throw new IllegalStateException("Could not parse cursor paths");
        }
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        fillPath.transform(matrix);
        outlinePath.transform(matrix);

        // Soft shadow, matching the AOSP cursor theme for Windows and Linux.
        Path silhouette = new Path(outlinePath);
        silhouette.op(fillPath, Path.Op.UNION);
        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setColor(Color.BLACK);
        shadow.setStyle(Paint.Style.FILL);
        shadow.setShadowLayer(1.5f * scale, 0f, scale, Color.argb(102, 0, 0, 0));
        canvas.drawPath(silhouette, shadow);

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.BLACK);
        fill.setStyle(Paint.Style.FILL);
        canvas.drawPath(fillPath, fill);

        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setColor(Color.WHITE);
        outline.setStyle(Paint.Style.FILL);
        canvas.drawPath(outlinePath, outline);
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
