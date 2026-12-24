package com.google.ar.core.examples.java.helloar;

import android.content.pm.ActivityInfo;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.media.SoundPool;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;
import java.io.IOException;
import android.media.AudioManager;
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

  private static final int BOT = 0, DRONE = 1, BOSS = 2;
  private static final int AR = 0, WORLD = 1, GLASSES = 2;
  private static final String[] MODE_NAMES = {"واقع معزز", "عالم افتراضي", "نظارة VR"};

  private static final class Enemy {
    int type;
    float x, y, z; // y = الارتفاع فوق الأرض
    int hp;
    float shotIn = 2.5f;
    float time, flash;
    Anchor cover; // الساتر الذي يتخبى خلفه، أو null
  }

  private static final class Spark {
    final float[] p = new float[3], v = new float[3];
    float life;
  }

  private GLSurfaceView surfaceView;
  private TextView info;
  private Session session;
  private boolean installRequested;
  private DisplayRotationHelper rotationHelper;
  private TapHelper tapHelper;
  private BackgroundRenderer background;
  private PlaneRenderer planes;
  private SoundPool sounds;
  private int sShot, sRepeater, sHit, sDestroy, sAttack, sReload;
  private Vibrator vibrator;
  private Gfx gfx;
  private Gfx.Model drone, bot, blaster, repeater, crate, barrel;
  private Button fireButton, startButton, weaponButton, grenadeButton, modeButton;
  private TextView cross, crossRight;

  private final List<Anchor> covers = new ArrayList<>();
  private final List<Enemy> enemies = new ArrayList<>();
  private final Random random = new Random();
  private volatile boolean startRequested, fireRequested;
  private boolean playing;
  private int hp, score;
  private float spawnIn;
  private long lastTime;
  private String lastHud = "";

  private final List<Spark> sparks = new ArrayList<>();
  private volatile boolean fireHeld, weaponRequested, grenadeRequested;
  private volatile int mode = AR;
  private int activeMode = AR;
  private int wave, toSpawn, best, width, height;
  private int weapon; // 0 مسدس، 1 رشاش
  private final int[] ammo = {12, 30};
  private int grenades;
  private float reloadIn, cooldown, recoil, tracer, hurtTime, waveIn;
  private float originX, originZ;
  private FloatBuffer tracerLine;
  private final float[] eyeView = new float[16];
  private final float[] eyeProjection = new float[16];
  private final float[] cameraMatrix = new float[16];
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

    info = text(root, "", 16, Color.WHITE, Gravity.TOP, -1);
    info.setPadding(24, 80, 24, 0);
    cross = text(root, "+", 36, Color.GREEN, Gravity.CENTER, -2);
    crossRight = text(root, "+", 36, Color.GREEN, Gravity.CENTER, -2);
    crossRight.setVisibility(View.GONE);

    fireButton = addButton(root, "إطلاق", Gravity.BOTTOM | Gravity.RIGHT, 80);
    fireButton.setOnTouchListener((v, e) -> {
      if (e.getAction() == MotionEvent.ACTION_DOWN) {
        fireRequested = true;
        fireHeld = true;
      } else if (e.getAction() == MotionEvent.ACTION_UP
          || e.getAction() == MotionEvent.ACTION_CANCEL) {
        fireHeld = false;
      }
      return true;
    });
    startButton = addButton(root, "ابدأ", Gravity.BOTTOM | Gravity.LEFT, 80);
    startButton.setOnClickListener(v -> startRequested = true);
    weaponButton = addButton(root, "السلاح", Gravity.BOTTOM | Gravity.RIGHT, 320);
    weaponButton.setOnClickListener(v -> weaponRequested = true);
    grenadeButton = addButton(root, "قنبلة", Gravity.BOTTOM | Gravity.LEFT, 320);
    grenadeButton.setOnClickListener(v -> grenadeRequested = true);
    modeButton = addButton(root, MODE_NAMES[AR], Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 80);
    modeButton.setOnClickListener(v -> setMode((mode + 1) % 3));
    setContentView(root);

    rotationHelper = new DisplayRotationHelper(this);
    tapHelper = new TapHelper(this);
    surfaceView.setOnTouchListener(tapHelper);
    new SampleRender(surfaceView, this, getAssets());

    best = getPreferences(MODE_PRIVATE).getInt("best", 0);
    vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
    setVolumeControlStream(AudioManager.STREAM_MUSIC);
    sounds = new SoundPool.Builder().setMaxStreams(8).build();
    sShot = sound("blaster");
    sRepeater = sound("blaster_repeater");
    sHit = sound("enemy_hurt");
    sDestroy = sound("enemy_destroy");
    sAttack = sound("enemy_attack");
    sReload = sound("weapon_change");
  }

  private int sound(String name) {
    try (AssetFileDescriptor file = getAssets().openFd("sounds/" + name + ".ogg")) {
      return sounds.load(file, 1);
    } catch (IOException e) {
      Log.e(TAG, "missing sound " + name, e);
      return 0;
    }
  }

  private void play(int sound) {
    sounds.play(sound, 0.8f, 0.8f, 1, 0, 1);
  }

  private TextView text(FrameLayout root, String value, int size, int color, int gravity, int width) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    view.setShadowLayer(6, 0, 0, Color.BLACK);
    view.setGravity(Gravity.CENTER);
    root.addView(view, new FrameLayout.LayoutParams(width, -2, gravity));
    return view;
  }

  private Button addButton(FrameLayout root, String text, int gravity, int bottom) {
    Button button = new Button(this);
    button.setText(text);
    button.setTextSize(17);
    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(300, 200, gravity);
    params.setMargins(30, 30, 30, bottom);
    root.addView(button, params);
    return button;
  }

  /** بوضع النظارة: الشاشة أفقية ومقسومة لعينين بدون أزرار. زر الرجوع يطلعك. */
  private void setMode(int next) {
    mode = next;
    modeButton.setText(MODE_NAMES[next]);
    boolean glasses = next == GLASSES;
    setRequestedOrientation(glasses
        ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    int visibility = glasses ? View.GONE : View.VISIBLE;
    for (View v : new View[] {fireButton, startButton, weaponButton, grenadeButton, modeButton}) {
      v.setVisibility(visibility);
    }
    fireHeld = false;
    crossRight.setVisibility(glasses ? View.VISIBLE : View.GONE);
    surfaceView.post(() -> {
      quarterShift(cross, glasses ? -surfaceView.getWidth() / 4f : 0);
      quarterShift(crossRight, surfaceView.getWidth() / 4f);
    });
    surfaceView.postDelayed(() -> {
      quarterShift(cross, mode == GLASSES ? -surfaceView.getWidth() / 4f : 0);
      quarterShift(crossRight, surfaceView.getWidth() / 4f);
    }, 700);
  }

  private static void quarterShift(View view, float x) {
    view.setTranslationX(x);
  }

  @Override
  public void onBackPressed() {
    if (mode == GLASSES) {
      setMode(AR);
    } else {
      super.onBackPressed();
    }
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
    sounds.release();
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
    try {
      gfx = new Gfx();
      drone = gfx.load(getAssets(), "drone");
      bot = gfx.load(getAssets(), "bot");
      blaster = gfx.load(getAssets(), "blaster");
      repeater = gfx.load(getAssets(), "repeater");
      crate = gfx.load(getAssets(), "crate");
      barrel = gfx.load(getAssets(), "barrel");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void onSurfaceChanged(SampleRender render, int width, int height) {
    this.width = width;
    this.height = height;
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
    MotionEvent tap = tapHelper.poll();
    Pose pose = camera.getDisplayOrientedPose();

    if (camera.getTrackingState() != TrackingState.TRACKING) {
      if (frame.getTimestamp() != 0) background.drawBackground(render);
      lastTime = 0;
      hud("حرّك الموبايل ببطء...");
      return;
    }
    camera.getProjectionMatrix(projection, 0, 0.05f, 100f);
    camera.getViewMatrix(view, 0);

    int wanted = mode;
    if (wanted != activeMode) {
      activeMode = wanted;
      originX = pose.tx();
      originZ = pose.tz();
    }
    // أمان: إذا ابتعدت عن نقطة البداية بالعالم الافتراضي نرجّع الكاميرا حتى تشوف طريقك
    boolean tooFar = activeMode != AR && Math.hypot(pose.tx() - originX, pose.tz() - originZ) > 1.2;
    boolean virtual = activeMode != AR && !tooFar;

    Plane floor = floor(pose);
    long now = frame.getTimestamp();
    float dt = lastTime == 0 ? 0 : Math.min((now - lastTime) / 1e9f, 0.1f);
    lastTime = now;
    float floorY = floor == null ? pose.ty() - 1.4f : floor.getCenterPose().ty();

    if (tap != null && activeMode == AR) addCover(frame, tap, pose);
    if (tap != null && activeMode == GLASSES) fireRequested = true;
    if (startRequested || (activeMode == GLASSES && !playing && tap != null)) {
      startRequested = false;
      if (floor != null) startGame();
    }
    if (playing) update(dt, pose, floorY);
    updateEffects(dt);

    boolean fire = fireRequested;
    fireRequested = false;
    // بالنظارة: الإطلاق تلقائي لما تنظر على العدو
    if (activeMode == GLASSES && playing && aimed(pose, floorY) != null) fire = true;
    if (playing && (fire || (fireHeld && weapon == 1)) && cooldown <= 0 && reloadIn <= 0) {
      shoot(pose, floorY);
    }
    if (weaponRequested) {
      weaponRequested = false;
      weapon = 1 - weapon;
      reloadIn = 0;
      play(sReload);
    }
    if (grenadeRequested) {
      grenadeRequested = false;
      if (playing && grenades > 0) grenade(pose, floorY);
    }

    if (!virtual) {
      if (frame.getTimestamp() != 0) background.drawBackground(render);
      if (!playing && activeMode == AR) {
        planes.drawPlanes(render, session.getAllTrackables(Plane.class), pose, projection);
      }
    } else {
      GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
      GLES30.glViewport(0, 0, width, height);
      GLES30.glClearColor(0.07f, 0.09f, 0.18f, 1);
      GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
    }
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);

    if (activeMode == GLASSES && virtual) {
      float aspect = width / 2f / height;
      Matrix.perspectiveM(eyeProjection, 0, 80, aspect, 0.05f, 100f);
      GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
      for (int eye = 0; eye < 2; eye++) {
        GLES30.glViewport(eye * width / 2, 0, width / 2, height);
        GLES30.glScissor(eye * width / 2, 0, width / 2, height);
        System.arraycopy(view, 0, eyeView, 0, 16);
        eyeView[12] += eye == 0 ? 0.032f : -0.032f;
        drawScene(eyeView, eyeProjection, pose, floorY, true);
      }
      GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
    } else {
      GLES30.glViewport(0, 0, width, height);
      drawScene(view, projection, pose, floorY, virtual);
    }

    if (tooFar) {
      hud("⚠ ارجع لمكان البداية");
    } else if (playing) {
      hud("❤ " + hp + "   ⭐ " + score + "   موجة " + wave + "\n"
          + (weapon == 0 ? "مسدس " : "رشاش ") + (reloadIn > 0 ? "تعبئة..." : ammo[weapon])
          + "   💣 " + grenades + "\n" + arrows(pose, floorY));
    } else if (floor == null) {
      hud("وجّه الكاميرا على الأرض وحرّك ببطء");
    } else {
      int walls = 0;
      for (Plane p : session.getAllTrackables(Plane.class)) {
        if (p.getType() == Plane.Type.VERTICAL && p.getSubsumedBy() == null
            && p.getTrackingState() == TrackingState.TRACKING) walls++;
      }
      String size = String.format(Locale.US, "%.1f × %.1f", floor.getExtentX(), floor.getExtentZ());
      hud((wave > 0 ? "انتهت اللعبة، نقاطك " + score + " | الأعلى " + best + "\n" : "")
          + "الأرض: " + size + " م | الحيطان: " + walls + " | السواتر: " + covers.size()
          + "\nالمس شي حقيقي لإضافة ساتر، ثم اضغط ابدأ");
    }
  }

  private void startGame() {
    playing = true;
    hp = 100;
    score = 0;
    wave = 0;
    weapon = 0;
    ammo[0] = 12;
    ammo[1] = 30;
    reloadIn = 0;
    enemies.clear();
    toSpawn = 0;
    waveIn = 0;
  }

  private String arrows(Pose camera, float floorY) {
    boolean left = false, right = false;
    for (Enemy e : enemies) {
      float[] local = camera.inverse().transformPoint(new float[] {e.x, floorY + e.y + 0.6f, e.z});
      double angle = Math.atan2(local[0], -local[2]);
      if (angle < -0.5) left = true;
      if (angle > 0.5) right = true;
    }
    return (left ? "◀ عدو   " : "") + (right ? "   عدو ▶" : "");
  }

  private void hud(String text) {
    if (text.equals(lastHud)) return;
    lastHud = text;
    runOnUiThread(() -> info.setText(mode == GLASSES ? text.split("\n")[0] : text));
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
    cooldown -= dt;
    if (reloadIn > 0) {
      reloadIn -= dt;
      if (reloadIn <= 0) ammo[weapon] = weapon == 0 ? 12 : 30;
    }
    if (toSpawn == 0 && enemies.isEmpty()) {
      // استراحة بين الموجات مع استرجاع صحة
      waveIn -= dt;
      if (waveIn <= 0) {
        wave++;
        toSpawn = wave % 5 == 0 ? 1 : 2 + wave * 2;
        grenades = 1 + wave / 3;
        hp = Math.min(100, hp + 25);
        spawnIn = 0.3f;
        waveIn = 3;
      }
    }
    spawnIn -= dt;
    if (toSpawn > 0 && spawnIn <= 0 && enemies.size() < Math.min(2 + wave, 6)) {
      spawn(camera);
      toSpawn--;
      spawnIn = 1.6f;
    }
    for (Enemy e : enemies) {
      e.time += dt;
      e.flash -= dt;
      float tx = camera.tx(), tz = camera.tz(), stop = e.type == BOT ? 1.2f : 1.8f;
      float speed = e.type == BOT ? 0.45f : e.type == DRONE ? 0.8f : 0.3f;
      if (e.cover != null) {
        Pose c = e.cover.getPose();
        float dx = c.tx() - camera.tx(), dz = c.tz() - camera.tz();
        float d = Math.max((float) Math.hypot(dx, dz), 0.01f);
        float side = (float) Math.sin(e.time * 1.3f) * 0.6f;
        tx = c.tx() + dx / d * 0.5f - dz / d * side;
        tz = c.tz() + dz / d * 0.5f + dx / d * side;
        stop = 0.05f;
      }
      float dx = tx - e.x, dz = tz - e.z;
      float d = Math.max((float) Math.hypot(dx, dz), 0.01f);
      if (d > stop) {
        float step = Math.min(speed * dt, d - stop);
        e.x += dx / d * step;
        e.z += dz / d * step;
      }
      if (e.type != BOT) {
        // المسيّرات تطير وتدور حولك
        e.x += -dz / d * 0.35f * dt;
        e.z += dx / d * 0.35f * dt;
        e.y = 1.1f + (float) Math.sin(e.time * 2) * 0.25f;
      }
      e.shotIn -= dt;
      if (e.shotIn <= 0) {
        e.shotIn = (e.type == BOSS ? 1.2f : 2.2f) + random.nextFloat() * 2;
        float[] head = {e.x, floorY + e.y + (e.type == BOT ? 1.0f : 0.2f), e.z};
        float[] dir = {camera.tx() - head[0], camera.ty() - head[1], camera.tz() - head[2]};
        play(sAttack);
        burst(head, 3);
        // إذا كان بينكم ساتر فالطلقة ما توصل
        if (nearestCover(head, dir) > 1) {
          hp -= e.type == BOSS ? 12 : 6;
          hurtTime = 0.25f;
          vibrator.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE));
        }
      }
    }
    if (hp <= 0) {
      hp = 0;
      playing = false;
      enemies.clear();
      if (score > best) {
        best = score;
        getPreferences(MODE_PRIVATE).edit().putInt("best", best).apply();
      }
    }
  }

  private void spawn(Pose camera) {
    Enemy e = new Enemy();
    e.type = wave % 5 == 0 ? BOSS : wave > 1 && random.nextInt(3) == 0 ? DRONE : BOT;
    e.hp = e.type == BOSS ? 15 + wave * 2 : e.type == DRONE ? 1 : 2;
    // أغلب الأعداء يطلعون بالجهة اللي تباوع عليها
    float[] forward = camera.rotateVector(new float[] {0, 0, -1});
    double angle = Math.atan2(forward[0], forward[2]) + (random.nextFloat() - 0.5f) * 3.5f;
    e.x = camera.tx() + (float) Math.sin(angle) * 3f;
    e.z = camera.tz() + (float) Math.cos(angle) * 3f;
    e.y = e.type == BOT ? 0 : 1.1f;
    if (e.type == BOT && !covers.isEmpty() && random.nextBoolean()) {
      e.cover = covers.get(random.nextInt(covers.size()));
    }
    enemies.add(e);
  }

  private static final class Aim {
    Enemy enemy;
    boolean head;
    float distance;
  }

  /** العدو اللي بنص الشاشة، إذا ما كان وراه ساتر. */
  private Aim aimed(Pose camera, float floorY) {
    float[] origin = camera.getTranslation();
    float[] dir = camera.rotateVector(new float[] {0, 0, -1});
    float nearest = nearestCover(origin, dir);
    Aim result = null;
    for (Enemy e : enemies) {
      float[] o = {origin[0] - e.x, origin[1] - floorY - e.y, origin[2] - e.z};
      float t;
      boolean head = false;
      if (e.type == BOT) {
        float body = slab(o, dir, -0.22f, 0f, -0.22f, 0.22f, 0.7f, 0.22f);
        float top = slab(o, dir, -0.24f, 0.7f, -0.24f, 0.24f, 1.25f, 0.24f);
        t = Math.min(body, top);
        head = top < body;
      } else {
        float r = e.type == BOSS ? 0.6f : 0.28f;
        t = slab(o, dir, -r, -r * 0.3f, -r, r, r * 1.5f, r);
      }
      if (t < nearest) {
        nearest = t;
        result = new Aim();
        result.enemy = e;
        result.head = head;
        result.distance = t;
      }
    }
    return result;
  }

  private void shoot(Pose camera, float floorY) {
    if (ammo[weapon] <= 0) {
      reloadIn = 1.2f;
      play(sReload);
      return;
    }
    ammo[weapon]--;
    cooldown = weapon == 0 ? 0.3f : 0.11f;
    recoil = 0.08f;
    tracer = 0.06f;
    play(weapon == 0 ? sShot : sRepeater);
    Aim aim = aimed(camera, floorY);
    float distance = aim == null ? 6 : aim.distance;
    float[] from = camera.transformPoint(new float[] {0.05f, -0.07f, -0.3f});
    float[] to = camera.transformPoint(new float[] {0, 0, -distance});
    tracerLine = Gfx.floats(from[0], from[1], from[2], to[0], to[1], to[2]);
    if (aim != null) {
      burst(to, 5);
      damage(aim.enemy, aim.head ? 2 : 1, aim.head, floorY);
    }
    if (ammo[weapon] == 0) reloadIn = 1.2f;
  }

  private void grenade(Pose camera, float floorY) {
    grenades--;
    float[] origin = camera.getTranslation();
    float[] dir = camera.rotateVector(new float[] {0, 0, -1});
    float t = dir[1] < -0.1f ? Math.min((floorY - origin[1]) / dir[1], 5) : 3;
    float[] center = {origin[0] + dir[0] * t, floorY + 0.4f, origin[2] + dir[2] * t};
    burst(center, 40);
    play(sDestroy);
    vibrator.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE));
    for (Enemy e : new ArrayList<>(enemies)) {
      if (Math.hypot(e.x - center[0], e.z - center[2]) < 1.5) damage(e, 4, false, floorY);
    }
  }

  private void damage(Enemy e, int amount, boolean head, float floorY) {
    e.hp -= amount;
    e.flash = 0.12f;
    if (e.hp > 0) {
      play(sHit);
      return;
    }
    enemies.remove(e);
    score += e.type == BOSS ? 20 : head ? 2 : 1;
    burst(new float[] {e.x, floorY + e.y + 0.5f, e.z}, 20);
    play(sDestroy);
  }

  private void burst(float[] at, int count) {
    for (int i = 0; i < count && sparks.size() < 150; i++) {
      Spark s = new Spark();
      System.arraycopy(at, 0, s.p, 0, 3);
      for (int k = 0; k < 3; k++) s.v[k] = (random.nextFloat() - 0.5f) * 2.5f;
      s.life = 0.3f + random.nextFloat() * 0.3f;
      sparks.add(s);
    }
  }

  private void updateEffects(float dt) {
    recoil = Math.max(0, recoil - dt * 0.5f);
    tracer -= dt;
    hurtTime -= dt;
    for (Iterator<Spark> it = sparks.iterator(); it.hasNext(); ) {
      Spark s = it.next();
      s.life -= dt;
      s.v[1] -= 4 * dt;
      for (int k = 0; k < 3; k++) s.p[k] += s.v[k] * dt;
      if (s.life <= 0) it.remove();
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

  private void drawScene(float[] viewMatrix, float[] projectionMatrix, Pose camera,
      float floorY, boolean virtual) {
    gfx.begin(viewMatrix, projectionMatrix);
    GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT);
    GLES30.glLineWidth(4);
    if (virtual) drawWorld(floorY);

    for (Anchor a : covers) {
      Pose p = a.getPose();
      a.getPose().toMatrix(model, 0);
      if (virtual) {
        fit(crate, COVER[0], COVER[1], COVER[2]);
        gfx.draw(crate, model, 0, 0, 0, 0);
      } else {
        // يكتب بالعمق فقط: يخفي العدو ويبقي الشي الحقيقي ظاهر
        GLES30.glColorMask(false, false, false, false);
        gfx.shape(boxTriangles(p), GLES30.GL_TRIANGLES, 0, 0, 0);
        GLES30.glColorMask(true, true, true, true);
        if (!playing) gfx.shape(boxOutline(p), GLES30.GL_LINE_STRIP, 0f, 0.9f, 1f);
      }
    }

    for (Enemy e : enemies) {
      Gfx.Model m = e.type == BOT ? bot : drone;
      float scale = e.type == BOT ? 1.25f / (m.max[1] - m.min[1])
          : (e.type == BOSS ? 1.2f : 0.5f) / (m.max[0] - m.min[0]);
      float yaw = (float) Math.toDegrees(Math.atan2(camera.tx() - e.x, camera.tz() - e.z));
      Matrix.setIdentityM(model, 0);
      Matrix.translateM(model, 0, e.x, floorY + e.y, e.z);
      Matrix.rotateM(model, 0, yaw, 0, 1, 0);
      Matrix.scaleM(model, 0, scale, scale, scale);
      boolean flash = e.flash > 0;
      gfx.draw(m, model, 1, flash ? 1 : 0.1f, flash ? 1 : 0.1f,
          flash ? 0.75f : e.type == BOSS ? 0.35f : 0);
    }

    for (Spark s : sparks) {
      Matrix.setIdentityM(model, 0);
      Matrix.translateM(model, 0, s.p[0], s.p[1], s.p[2]);
      Matrix.scaleM(model, 0, 0.03f, 0.03f, 0.03f);
      gfx.draw(crate, model, 1, 0.75f, 0.2f, 1);
    }
    if (tracer > 0 && tracerLine != null) gfx.shape(tracerLine, GLES30.GL_LINES, 1f, 0.95f, 0.4f);

    // السلاح بإيدك، يترسم فوق كل شي
    GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT);
    Gfx.Model gun = weapon == 0 ? blaster : repeater;
    camera.toMatrix(cameraMatrix, 0);
    System.arraycopy(cameraMatrix, 0, model, 0, 16);
    Matrix.translateM(model, 0, 0.09f, -0.13f + (reloadIn > 0 ? -0.06f : 0), -0.3f + recoil);
    Matrix.rotateM(model, 0, 180, 0, 1, 0);
    float scale = 0.09f / (gun.max[1] - gun.min[1]);
    Matrix.scaleM(model, 0, scale, scale, scale);
    gfx.draw(gun, model, 1, 0, 0, hurtTime > 0 ? 0.6f : 0);
  }

  /** يمدد الموديل حتى يطابق صندوق بالحجم المطلوب وقاعدته عند الأصل. */
  private void fit(Gfx.Model m, float w, float h, float d) {
    Matrix.scaleM(model, 0, w / (m.max[0] - m.min[0]), h / (m.max[1] - m.min[1]),
        d / (m.max[2] - m.min[2]));
    Matrix.translateM(model, 0, -(m.min[0] + m.max[0]) / 2, -m.min[1], -(m.min[2] + m.max[2]) / 2);
  }

  /** ساحة المعركة الافتراضية: شبكة أرض وحلقة براميل وصناديق. */
  private void drawWorld(float floorY) {
    float[] grid = new float[21 * 2 * 2 * 3];
    int n = 0;
    for (int i = -10; i <= 10; i++) {
      float[] line = {originX + i, floorY, originZ - 10, originX + i, floorY, originZ + 10,
          originX - 10, floorY, originZ + i, originX + 10, floorY, originZ + i};
      System.arraycopy(line, 0, grid, n, line.length);
      n += line.length;
    }
    gfx.shape(Gfx.floats(grid), GLES30.GL_LINES, 0.1f, 0.6f, 0.8f);
    for (int i = 0; i < 14; i++) {
      double angle = i * Math.PI * 2 / 14;
      Matrix.setIdentityM(model, 0);
      Matrix.translateM(model, 0, originX + (float) Math.sin(angle) * 5, floorY,
          originZ + (float) Math.cos(angle) * 5);
      Gfx.Model m = i % 2 == 0 ? barrel : crate;
      fit(m, 0.8f, i % 3 == 0 ? 1.6f : 1f, 0.8f);
      gfx.draw(m, model, 0, 0, 0, 0);
    }
  }

  private static float[] corner(Pose p, float x, float y) {
    return p.transformPoint(new float[] {x * COVER[0] / 2, y * COVER[1], 0});
  }

  private static FloatBuffer join(float[]... points) {
    float[] all = new float[points.length * 3];
    for (int i = 0; i < points.length; i++) System.arraycopy(points[i], 0, all, i * 3, 3);
    return Gfx.floats(all);
  }

  private static FloatBuffer boxTriangles(Pose p) {
    float[] a = corner(p, -1, 0), b = corner(p, 1, 0), c = corner(p, 1, 1), d = corner(p, -1, 1);
    return join(a, b, c, a, c, d);
  }

  private static FloatBuffer boxOutline(Pose p) {
    float[] a = corner(p, -1, 0), b = corner(p, 1, 0), c = corner(p, 1, 1), d = corner(p, -1, 1);
    return join(a, b, c, d, a);
  }
}
