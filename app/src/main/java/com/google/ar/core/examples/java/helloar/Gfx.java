package com.google.ar.core.examples.java.helloar;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import de.javagl.obj.Obj;
import de.javagl.obj.ObjData;
import de.javagl.obj.ObjReader;
import de.javagl.obj.ObjUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** رسم الموديلات والخطوط. كل الدوال تُستدعى من خيط OpenGL. */
final class Gfx {
  /** موديل محمّل على كرت الشاشة مرة وحدة. */
  static final class Model {
    int positions, normals, uvs, indices, count, texture;
    final float[] min = {1e9f, 1e9f, 1e9f};
    final float[] max = {-1e9f, -1e9f, -1e9f};
  }

  private final int program, aP, aN, aT, uMvp, uModel, uTint, uMode;
  private final float[] viewProjection = new float[16];
  private final float[] mvp = new float[16];

  Gfx() {
    program = GLES30.glCreateProgram();
    attach(GLES30.GL_VERTEX_SHADER,
        "uniform mat4 mvp; uniform mat4 model; attribute vec3 p; attribute vec3 n; attribute vec2 t;"
            + "varying vec2 uv; varying float light;"
            + "void main(){ uv = t; vec3 w = normalize((model * vec4(n, 0.0)).xyz);"
            + "light = 0.55 + 0.55 * max(dot(w, normalize(vec3(0.4, 1.0, 0.3))), 0.0);"
            + "gl_Position = mvp * vec4(p, 1.0); }");
    attach(GLES30.GL_FRAGMENT_SHADER,
        "precision mediump float; uniform sampler2D tex; uniform vec4 tint; uniform int mode;"
            + "varying vec2 uv; varying float light;"
            + "void main(){ if (mode == 0) { gl_FragColor = tint; return; }"
            + "vec4 c = texture2D(tex, uv);"
            + "gl_FragColor = vec4(mix(c.rgb * light, tint.rgb, tint.a), 1.0); }");
    GLES30.glLinkProgram(program);
    aP = GLES30.glGetAttribLocation(program, "p");
    aN = GLES30.glGetAttribLocation(program, "n");
    aT = GLES30.glGetAttribLocation(program, "t");
    uMvp = GLES30.glGetUniformLocation(program, "mvp");
    uModel = GLES30.glGetUniformLocation(program, "model");
    uTint = GLES30.glGetUniformLocation(program, "tint");
    uMode = GLES30.glGetUniformLocation(program, "mode");
  }

  private void attach(int type, String source) {
    int shader = GLES30.glCreateShader(type);
    GLES30.glShaderSource(shader, source);
    GLES30.glCompileShader(shader);
    GLES30.glAttachShader(program, shader);
  }

  Model load(AssetManager assets, String name) throws IOException {
    Model m = new Model();
    Obj obj;
    try (InputStream in = assets.open("game/" + name + ".obj")) {
      obj = ObjUtils.convertToRenderable(ObjReader.read(in));
    }
    FloatBuffer positions = ObjData.getVertices(obj);
    FloatBuffer normals = ObjData.getNormals(obj);
    FloatBuffer uvs = ObjData.getTexCoords(obj, 2);
    IntBuffer indices = ObjData.getFaceVertexIndices(obj);
    for (int i = 0; i < positions.limit(); i++) {
      m.min[i % 3] = Math.min(m.min[i % 3], positions.get(i));
      m.max[i % 3] = Math.max(m.max[i % 3], positions.get(i));
    }
    FloatBuffer flipped = ByteBuffer.allocateDirect(uvs.limit() * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    for (int i = 0; i < uvs.limit(); i++) flipped.put(i % 2 == 1 ? 1 - uvs.get(i) : uvs.get(i));
    flipped.position(0);

    int[] ids = new int[4];
    GLES30.glGenBuffers(4, ids, 0);
    m.positions = ids[0];
    m.normals = ids[1];
    m.uvs = ids[2];
    m.indices = ids[3];
    GLES30.glBindVertexArray(0);
    upload(GLES30.GL_ARRAY_BUFFER, m.positions, positions, positions.limit() * 4);
    upload(GLES30.GL_ARRAY_BUFFER, m.normals, normals, normals.limit() * 4);
    upload(GLES30.GL_ARRAY_BUFFER, m.uvs, flipped, flipped.limit() * 4);
    upload(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices, indices, indices.limit() * 4);
    m.count = indices.limit();
    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);

    int[] texture = new int[1];
    GLES30.glGenTextures(1, texture, 0);
    m.texture = texture[0];
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, m.texture);
    try (InputStream in = assets.open("game/" + name + ".png")) {
      Bitmap bitmap = BitmapFactory.decodeStream(in);
      GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0);
      bitmap.recycle();
    }
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
    return m;
  }

  private static void upload(int target, int id, java.nio.Buffer data, int bytes) {
    GLES30.glBindBuffer(target, id);
    GLES30.glBufferData(target, bytes, data, GLES30.GL_STATIC_DRAW);
  }

  void begin(float[] view, float[] projection) {
    Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0);
    GLES30.glBindVertexArray(0);
    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
    GLES30.glUseProgram(program);
    GLES30.glDisable(GLES30.GL_BLEND);
    GLES30.glDisable(GLES30.GL_CULL_FACE);
    GLES30.glEnable(GLES30.GL_DEPTH_TEST);
    GLES30.glDepthMask(true);
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
  }

  /** يرسم موديل بمصفوفة العالم. tint.a يخلط اللون فوق الخامة (وميض الإصابة). */
  void draw(Model m, float[] world, float r, float g, float b, float mix) {
    Matrix.multiplyMM(mvp, 0, viewProjection, 0, world, 0);
    GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
    GLES30.glUniformMatrix4fv(uModel, 1, false, world, 0);
    GLES30.glUniform4f(uTint, r, g, b, mix);
    GLES30.glUniform1i(uMode, 1);
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, m.texture);
    attribute(aP, m.positions, 3);
    attribute(aN, m.normals, 3);
    attribute(aT, m.uvs, 2);
    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices);
    GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0);
    GLES30.glDisableVertexAttribArray(aP);
    GLES30.glDisableVertexAttribArray(aN);
    GLES30.glDisableVertexAttribArray(aT);
    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
  }

  private void attribute(int location, int buffer, int size) {
    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer);
    GLES30.glEnableVertexAttribArray(location);
    GLES30.glVertexAttribPointer(location, size, GLES30.GL_FLOAT, false, 0, 0);
  }

  /** خطوط أو مثلثات بلون ثابت بإحداثيات العالم. */
  void shape(FloatBuffer points, int mode, float r, float g, float b) {
    GLES30.glUniformMatrix4fv(uMvp, 1, false, viewProjection, 0);
    GLES30.glUniform4f(uTint, r, g, b, 1);
    GLES30.glUniform1i(uMode, 0);
    GLES30.glEnableVertexAttribArray(aP);
    GLES30.glVertexAttribPointer(aP, 3, GLES30.GL_FLOAT, false, 0, points);
    GLES30.glDrawArrays(mode, 0, points.limit() / 3);
    GLES30.glDisableVertexAttribArray(aP);
  }

  static FloatBuffer floats(float... values) {
    FloatBuffer out = ByteBuffer.allocateDirect(values.length * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    out.put(values);
    out.position(0);
    return out;
  }
}
