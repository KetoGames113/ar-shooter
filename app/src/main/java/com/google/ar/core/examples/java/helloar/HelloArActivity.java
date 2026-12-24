package com.google.ar.core.examples.java.helloar;

import android.graphics.Color;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.ar.core.*;
import com.google.ar.core.examples.java.common.helpers.CameraPermissionHelper;
import com.google.ar.core.examples.java.common.helpers.DisplayRotationHelper;
import com.google.ar.core.examples.java.common.helpers.FullScreenHelper;
import com.google.ar.core.examples.java.common.helpers.TapHelper;
import com.google.ar.core.examples.java.common.samplerender.SampleRender;
import com.google.ar.core.examples.java.common.samplerender.arcore.BackgroundRenderer;
import com.google.ar.core.examples.java.common.samplerender.arcore.PlaneRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** AR shooter: scans the room, lets the player mark real objects as cover, spawns enemies. */
public class HelloArActivity extends AppCompatActivity implements SampleRender.Renderer {
  private static final String TAG = "ArShooter";
  // حجم الساتر: العرض، الارتفاع، العمق (متر)
  private static final float[] COVER = {0.7f, 0.9f, 0.2f};

  private static final class Enemy {
    float x, z;
    int hp = 2;
    float shotIn = 2.5f;
    float time;
    Anchor cover; // الساتر الذي يتخبى خلفه، أو null
  }

  private GLSurfaceView surfaceView;
  private TextView info;
  private Session session;
  private boolean installRequested;
  private DisplayRotationHelper rotationHelper;
  private TapHelper tapHelper;
  private BackgroundRenderer background;
  private PlaneRenderer planes;
  private ToneGenerator tone;

  private final List<Anchor> covers = new ArrayList<>();
  private final List<Enemy> enemies = new ArrayList<>();
  private final Random random = new Random();
  private volatile boolean startRequested, fireRequested;
  private boolean playing;
  private int hp, score;
  private float spawnIn;
  private long lastTime;
  private String lastHud = "";

  private int program, aPosition, uMvp, uColor;
  private FloatBuffer cube, edges;
  private final float[] view = new float[16];
  private final float[] projection = new float[16];
  private final float[] model = new float[16];
  private final float[] mvp = new float[16];
  private final float[] modelView = new float[16];

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    FrameLayout root = new FrameLayout(this);
    surfaceView = new GLSurfaceView(this);
    root.addView(surfaceView);

    info = new TextView(this);
    info.setTextColor(Color.WHITE);
    info.setTextSize(17);
    info.setShadowLayer(6, 0, 0, Color.BLACK);
    info.setGravity(Gravity.CENTER);
    info.setPadding(24, 80, 24, 0);
    root.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

    TextView cross = new TextView(this);
    cross.setText("+");
    cross.setTextSize(36);
    cross.setTextColor(Color.GREEN);
    root.addView(cross, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

    addButton(root, "إطلاق", Gravity.BOTTOM | Gravity.RIGHT, () -> fireRequested = true);
    addButton(root, "ابدأ", Gravity.BOTTOM | Gravity.LEFT, () -> startRequested = true);
    setContentView(root);

    rotationHelper = new DisplayRotationHelper(this);
    tapHelper = new TapHelper(this);
    surfaceView.setOnTouchListener(tapHelper);
    new SampleRender(surfaceView, this, getAssets());
    tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
  }

  private void addButton(FrameLayout root, String text, int gravity, Runnable action) {
    Button button = new Button(this);
    button.setText(text);
    button.setTextSize(20);
    button.setOnClickListener(v -> action.run());
    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(320, 200, gravity);
    params.setMargins(40, 40, 40, 80);
    root.addView(button, params);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (session == null) {
      try {
        if (ArCoreApk.getInstance().requestInstall(this, !installRequested)
            == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
          installRequested = true;
          return;
        }
        if (!CameraPermissionHelper.hasCameraPermission(this)) {
          CameraPermissionHelper.requestCameraPermission(this);
          return;
        }
        session = new Session(this);
        Config config = session.getConfig();
        config.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL);
        config.setFocusMode(Config.FocusMode.AUTO);
        session.configure(config);
      } catch (Exception e) {
        Log.e(TAG, "AR session failed", e);
        Toast.makeText(this, "تعذر تشغيل ARCore", Toast.LENGTH_LONG).show();
        return;
      }
    }
    try {
      session.resume();
    } catch (Exception e) {
      Log.e(TAG, "Camera failed", e);
      session = null;
      return;
    }
    surfaceView.onResume();
    rotationHelper.onResume();
  }

  @Override
  protected void onPause() {
    super.onPause();
    if (session != null) {
      rotationHelper.onPause();
      surfaceView.onPause();
      session.pause();
    }
    lastTime = 0;
  }

  @Override
  protected void onDestroy() {
    if (session != null) session.close();
    tone.release();
    super.onDestroy();
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(code, permissions, results);
    if (!CameraPermissionHelper.hasCameraPermission(this)) finish();
  }

  @Override
  public void onWindowFocusChanged(boolean focus) {
    super.onWindowFocusChanged(focus);
    FullScreenHelper.setFullScreenOnWindowFocusChanged(this, focus);
  }

  @Override
  public void onSurfaceCreated(SampleRender render) {
    try {
      planes = new PlaneRenderer(render);
      background = new BackgroundRenderer(render);
      background.setUseDepthVisualization(render, false);
      background.setUseOcclusion(render, false);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    program = GLES30.glCreateProgram();
    attach(GLES30.GL_VERTEX_SHADER,
        "uniform mat4 m; attribute vec4 p; void main(){ gl_Position = m * p; }");
    attach(GLES30.GL_FRAGMENT_SHADER,
        "precision mediump float; uniform vec4 c; void main(){ gl_FragColor = c; }");
    GLES30.glLinkProgram(program);
    aPosition = GLES30.glGetAttribLocation(program, "p");
    uMvp = GLES30.glGetUniformLocation(program, "m");
    uColor = GLES30.glGetUniformLocation(program, "c");
    buildCube();
  }

  private void attach(int type, String source) {
    int shader = GLES30.glCreateShader(type);
    GLES30.glShaderSource(shader, source);
    GLES30.glCompileShader(shader);
    GLES30.glAttachShader(program, shader);
  }

  private void buildCube() {
    float[][] v = new float[8][];
    for (int i = 0; i < 8; i++) {
      v[i] = new float[] {(i & 1) - 0.5f, ((i >> 1) & 1) - 0.5f, ((i >> 2) & 1) - 0.5f};
    }
    int[] triangles = {0,2,1, 1,2,3, 4,5,6, 5,7,6, 0,1,4, 1,5,4,
                       2,6,3, 3,6,7, 0,4,2, 2,4,6, 1,3,5, 3,7,5};
    int[] lines = {0,1, 2,3, 4,5, 6,7, 0,2, 1,3, 4,6, 5,7, 0,4, 1,5, 2,6, 3,7};
    cube = buffer(v, triangles);
    edges = buffer(v, lines);
  }

  private static FloatBuffer buffer(float[][] v, int[] indices) {
    FloatBuffer out = ByteBuffer.allocateDirect(indices.length * 12)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    for (int i : indices) out.put(v[i]);
    out.position(0);
    return out;
  }

  @Override
  public void onSurfaceChanged(SampleRender render, int width, int height) {
    rotationHelper.onSurfaceChanged(width, height);
  }

  @Override
  public void onDrawFrame(SampleRender render) {
    if (session == null) return;
    session.setCameraTextureNames(new int[] {background.getCameraColorTexture().getTextureId()});
    rotationHelper.updateSessionIfNeeded(session);
    Frame frame;
    try {
      frame = session.update();
    } catch (Exception e) {
      Log.e(TAG, "update failed", e);
      return;
    }
    Camera camera = frame.getCamera();
    background.updateDisplayGeometry(frame);
    if (frame.getTimestamp() != 0) background.drawBackground(render);

    MotionEvent tap = tapHelper.poll();
    if (camera.getTrackingState() != TrackingState.TRACKING) {
      lastTime = 0;
      hud("حرّك الموبايل ببطء...");
      return;
    }
    camera.getProjectionMatrix(projection, 0, 0.1f, 100f);
    camera.getViewMatrix(view, 0);
    planes.drawPlanes(render, session.getAllTrackables(Plane.class),
        camera.getDisplayOrientedPose(), projection);

    if (tap != null) addCover(frame, tap, camera.getPose());

    Plane floor = floor(camera.getPose());
    long now = frame.getTimestamp();
    float dt = lastTime == 0 ? 0 : Math.min((now - lastTime) / 1e9f, 0.1f);
    lastTime = now;

    if (startRequested) {
      startRequested = false;
      if (floor != null) {
        playing = true;
        hp = 100;
        score = 0;
        spawnIn = 0.5f;
        enemies.clear();
      }
    }
    float floorY = floor == null ? 0 : floor.getCenterPose().ty();
    if (playing && floor != null) update(dt, camera.getPose(), floorY);
    if (fireRequested) {
      fireRequested = false;
      if (playing && floor != null) shoot(camera.getPose(), floorY);
    }
    drawScene(floorY);

    if (playing) {
      hud("❤ " + hp + "    ⭐ " + score);
    } else if (floor == null) {
      hud("وجّه الكاميرا على الأرض وحرّك ببطء");
    } else {
      int walls = 0;
      for (Plane p : session.getAllTrackables(Plane.class)) {
        if (p.getType() == Plane.Type.VERTICAL && p.getSubsumedBy() == null
            && p.getTrackingState() == TrackingState.TRACKING) walls++;
      }
      String size = String.format(Locale.US, "%.1f × %.1f", floor.getExtentX(), floor.getExtentZ());
      hud((!enemies.isEmpty() ? "انتهت اللعبة، نقاطك " + score + "\n" : "")
          + "الأرض: " + size + " م | الحيطان: " + walls + " | السواتر: " + covers.size()
          + "\nالمس شي حقيقي لإضافة ساتر، ثم اضغط ابدأ");
    }
  }

  private void hud(String text) {
    if (text.equals(lastHud)) return;
    lastHud = text;
    runOnUiThread(() -> info.setText(text));
  }

  /** أوطأ سطح أفقي تحت الكاميرا، والأكبر مساحة بين المتقاربين. */
  private Plane floor(Pose camera) {
    Plane best = null;
    for (Plane p : session.getAllTrackables(Plane.class)) {
      if (p.getType() != Plane.Type.HORIZONTAL_UPWARD_FACING || p.getSubsumedBy() != null
          || p.getTrackingState() != TrackingState.TRACKING) continue;
      float y = p.getCenterPose().ty();
      if (y > camera.ty() - 0.5f) continue;
      if (best == null || y < best.getCenterPose().ty() - 0.15f
          || (y < best.getCenterPose().ty() + 0.15f
              && p.getExtentX() * p.getExtentZ() > best.getExtentX() * best.getExtentZ())) {
        best = p;
      }
    }
    return best;
  }

  private void addCover(Frame frame, MotionEvent tap, Pose camera) {
    for (HitResult hit : frame.hitTest(tap)) {
      Trackable t = hit.getTrackable();
      if (t instanceof Plane && ((Plane) t).isPoseInPolygon(hit.getHitPose())) {
        Pose p = hit.getHitPose();
        // ندير الساتر حتى يواجه اللاعب
        float yaw = (float) Math.atan2(camera.tx() - p.tx(), camera.tz() - p.tz());
        float[] rotation = {0, (float) Math.sin(yaw / 2), 0, (float) Math.cos(yaw / 2)};
        covers.add(session.createAnchor(new Pose(p.getTranslation(), rotation)));
        if (covers.size() > 8) covers.remove(0).detach();
        return;
      }
    }
  }

  private void update(float dt, Pose camera, float floorY) {
    spawnIn -= dt;
    if (spawnIn <= 0 && enemies.size() < Math.min(2 + score / 5, 5)) {
      Enemy e = new Enemy();
      double angle = random.nextDouble() * Math.PI * 2;
      e.x = camera.tx() + (float) Math.sin(angle) * 3f;
      e.z = camera.tz() + (float) Math.cos(angle) * 3f;
      if (!covers.isEmpty() && random.nextBoolean()) e.cover = covers.get(random.nextInt(covers.size()));
      enemies.add(e);
      spawnIn = 2.5f;
    }
    for (Enemy e : enemies) {
      e.time += dt;
      float tx = camera.tx(), tz = camera.tz(), stop = 1.2f;
      if (e.cover != null) {
        // نقطة خلف الساتر مع الخروج يمين ويسار
        Pose c = e.cover.getPose();
        float dx = c.tx() - camera.tx(), dz = c.tz() - camera.tz();
        float d = Math.max((float) Math.hypot(dx, dz), 0.01f);
        float side = (float) Math.sin(e.time * 1.3f) * 0.6f;
        tx = c.tx() + dx / d * 0.5f - dz / d * side;
        tz = c.tz() + dz / d * 0.5f + dx / d * side;
        stop = 0.05f;
      }
      float dx = tx - e.x, dz = tz - e.z;
      float d = (float) Math.hypot(dx, dz);
      if (d > stop) {
        float step = Math.min(0.5f * dt, d - stop);
        e.x += dx / d * step;
        e.z += dz / d * step;
      }
      e.shotIn -= dt;
      if (e.shotIn <= 0) {
        e.shotIn = 2 + random.nextFloat() * 2;
        float[] head = {e.x, floorY + 1.1f, e.z};
        float[] dir = {camera.tx() - head[0], camera.ty() - head[1], camera.tz() - head[2]};
        // إذا كان بينكم ساتر فالطلقة ما توصل
        if (nearestCover(head, dir) > 1) {
          hp -= 8;
          tone.startTone(ToneGenerator.TONE_PROP_NACK, 150);
        }
      }
    }
    if (hp <= 0) {
      hp = 0;
      playing = false;
    }
  }

  private void shoot(Pose camera, float floorY) {
    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 60);
    float[] origin = camera.getTranslation();
    float[] dir = camera.rotateVector(new float[] {0, 0, -1});
    float best = nearestCover(origin, dir);
    Enemy target = null;
    boolean headShot = false;
    for (Enemy e : enemies) {
      float[] local = {origin[0] - e.x, origin[1] - floorY, origin[2] - e.z};
      float body = slab(local, dir, -0.22f, 0f, -0.22f, 0.22f, 0.95f, 0.22f);
      float head = slab(local, dir, -0.15f, 0.95f, -0.15f, 0.15f, 1.3f, 0.15f);
      float t = Math.min(body, head);
      if (t < best) {
        best = t;
        target = e;
        headShot = head < body;
      }
    }
    if (target != null) {
      target.hp -= headShot ? 2 : 1;
      if (target.hp <= 0) {
        score += headShot ? 2 : 1;
        for (Iterator<Enemy> it = enemies.iterator(); it.hasNext(); ) {
          if (it.next() == target) it.remove();
        }
      }
    }
  }

  /** مسافة أقرب ساتر على الشعاع، بمضاعفات طول الاتجاه. */
  private float nearestCover(float[] origin, float[] dir) {
    float best = Float.MAX_VALUE;
    for (Anchor a : covers) {
      Pose inverse = a.getPose().inverse();
      float[] o = inverse.transformPoint(origin);
      float[] d = inverse.rotateVector(dir);
      best = Math.min(best, slab(o, d, -COVER[0] / 2, 0, -COVER[2] / 2,
          COVER[0] / 2, COVER[1], COVER[2] / 2));
    }
    return best;
  }

  /** تقاطع شعاع مع صندوق، يرجع MAX_VALUE إذا ما أصاب. */
  private static float slab(float[] o, float[] d, float... box) {
    float near = 0, far = Float.MAX_VALUE;
    for (int i = 0; i < 3; i++) {
      float a = (box[i] - o[i]) / d[i];
      float b = (box[i + 3] - o[i]) / d[i];
      near = Math.max(near, Math.min(a, b));
      far = Math.min(far, Math.max(a, b));
    }
    return near <= far ? near : Float.MAX_VALUE;
  }

  private void drawScene(float floorY) {
    GLES30.glBindVertexArray(0);
    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    GLES30.glUseProgram(program);
    GLES30.glDisable(GLES30.GL_BLEND);
    GLES30.glDisable(GLES30.GL_CULL_FACE);
    GLES30.glEnable(GLES30.GL_DEPTH_TEST);
    GLES30.glDepthMask(true);
    GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT);
    GLES30.glEnableVertexAttribArray(aPosition);

    // السواتر تكتب بالعمق فقط: تخفي العدو وتبقي الشي الحقيقي ظاهر
    GLES30.glColorMask(false, false, false, false);
    for (Anchor a : covers) drawCover(a, false);
    GLES30.glColorMask(true, true, true, true);
    GLES30.glLineWidth(4);
    for (Anchor a : covers) drawCover(a, true);

    for (Enemy e : enemies) {
      box(e.x, floorY + 0.25f, e.z, 0.3f, 0.5f, 0.2f, 0.13f, 0.15f, 0.2f);
      box(e.x, floorY + 0.72f, e.z, 0.44f, 0.46f, 0.3f, 0.3f, 0.4f, 0.22f);
      box(e.x, floorY + 1.12f, e.z, 0.28f, 0.3f, 0.28f, 0.85f, 0.64f, 0.48f);
    }
    GLES30.glDisableVertexAttribArray(aPosition);
  }

  private void drawCover(Anchor a, boolean outline) {
    a.getPose().toMatrix(model, 0);
    Matrix.translateM(model, 0, 0, COVER[1] / 2, 0);
    Matrix.scaleM(model, 0, COVER[0], COVER[1], COVER[2]);
    draw(outline ? edges : cube, outline ? GLES30.GL_LINES : GLES30.GL_TRIANGLES,
        outline ? 24 : 36, 0f, 0.9f, 1f);
  }

  private void box(float x, float y, float z, float w, float h, float d,
      float r, float g, float b) {
    Matrix.setIdentityM(model, 0);
    Matrix.translateM(model, 0, x, y, z);
    Matrix.scaleM(model, 0, w, h, d);
    draw(cube, GLES30.GL_TRIANGLES, 36, r, g, b);
    draw(edges, GLES30.GL_LINES, 24, 0f, 0f, 0f);
  }

  private void draw(FloatBuffer vertices, int mode, int count, float r, float g, float b) {
    Matrix.multiplyMM(modelView, 0, view, 0, model, 0);
    Matrix.multiplyMM(mvp, 0, projection, 0, modelView, 0);
    GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
    GLES30.glUniform4f(uColor, r, g, b, 1);
    GLES30.glVertexAttribPointer(aPosition, 3, GLES30.GL_FLOAT, false, 0, vertices);
    GLES30.glDrawArrays(mode, 0, count);
  }
}
