package com.itsudoko.camapp;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
  TextureView view; SeekBar focus, iso, shutter, ev, zoom, power; TextView status;
  LinearLayout proPanel; View grid; CameraDevice cam; CameraCaptureSession session;
  CameraCharacteristics info; ImageReader reader; Surface surface; Handler handler;
  Size size, preview; int camIndex = 0; boolean pro, manualFocus, afLock, torch, quality = true, timer, busy;
  final List<byte[]> frames = new ArrayList<>(); int expected;
  boolean opening, manualExp, peaking; float tapX = -1, tapY; int lastIso = 400, awb = 1; long lastExp = 20000000L; ImageView peak;
  float lastFocus = -1, ringX = -1, ringY; View ring; Button shutterButton, videoButton;
  boolean recording; MediaRecorder recorder; Surface recSurface; ParcelFileDescriptor file; Uri videoUri; File videoFile;
  final Runnable hideRing = () -> { ringX = -1; ring.invalidate(); };

  int param = -1, deg; boolean merge, bright, sharp; CaptureRequest still; CameraCaptureSession.CaptureCallback stillCallback; boolean videoMode, volZoom, lefty; Uri lastUri; String lastType = "image/*";
  LinearLayout top, modes, shots, kinds, panel, chips, tools; SeekBar wb; Chronometer clock; Button autoButton;
  final int[] WB = {1, 5, 6, 2, 3}; final String[] WBN = {"オート", "晴天", "曇り", "電球", "蛍光灯"}, NAMES = {"ISO", "SS", "EV", "WB", "MF"}, PROC = {"合成", "軽い", "OFF"};
  final Button[] chip = new Button[5]; final List<View> icons = new ArrayList<>(); OrientationEventListener turn;
  final Runnable unlock = () -> { if (pro && manualExp) return; afLock = false; tapX = -1; update(); };

  public void onCreate(Bundle state) {
    super.onCreate(state);
    final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((th, ex) -> {
      getPreferences(0).edit().putString("crash", Build.MODEL + " Android " + Build.VERSION.RELEASE + "\n" + Log.getStackTraceString(ex)).commit();
      old.uncaughtException(th, ex);
    });
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    SharedPreferences pref = getPreferences(0); merge = pref.getBoolean("merge", false); bright = pref.getBoolean("bright", true); sharp = pref.getBoolean("sharp", true); volZoom = pref.getBoolean("vol", false); lefty = pref.getBoolean("left", false);
    HandlerThread t = new HandlerThread("cam"); t.start(); handler = new Handler(t.getLooper());
    LinearLayout root = column(); root.setBackgroundColor(Color.BLACK); top = row(root);
    icon(button(top, "", v -> { torch = !torch; icon((Button)v, torch ? 1 : 0, 30); say(torch ? "ライト ON" : "ライト OFF"); update(); }), 0, 30);
    icon(button(top, "", v -> { timer = !timer; icon((Button)v, timer ? 3 : 2, 30); say(timer ? "タイマー 3秒" : "タイマー OFF"); }), 2, 30);
    icon(button(top, "", v -> processing((Button)v)), procIcon(), 30);
    Button gridButton = button(top, "", v -> grid.setVisibility(grid.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
    icon(gridButton, 7, 30); icon(button(top, "", v -> settings()), 8, 30);
    FrameLayout box = new FrameLayout(this);
    view = new TextureView(this); view.setSurfaceTextureListener(this);
    grid = new View(this) { protected void onDraw(Canvas c) {
      Paint q = new Paint(); q.setColor(0x88ffffff);
      for (int i = 1; i < 3; i++) { c.drawLine(getWidth()*i/3f, 0, getWidth()*i/3f, getHeight(), q); c.drawLine(0, getHeight()*i/3f, getWidth(), getHeight()*i/3f, q); }
    }};
    grid.setVisibility(View.GONE);
    peak = new ImageView(this); peak.setScaleType(ImageView.ScaleType.FIT_XY);
    ring = new View(this) { protected void onDraw(Canvas c) {
      if (ringX < 0) return;
      Paint q = new Paint(Paint.ANTI_ALIAS_FLAG); q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(dp(2)); q.setColor(0xccffffff);
      c.drawCircle(ringX, ringY, dp(28), q);
    }};
    box.addView(view); box.addView(peak); box.addView(grid); box.addView(ring);
    status = new TextView(this); status.setShadowLayer(4, 0, 0, Color.BLACK); box.addView(status, new FrameLayout.LayoutParams(-2, -2));
    clock = new Chronometer(this); clock.setTextColor(Color.RED); clock.setTextSize(22); clock.setVisibility(View.GONE);
    box.addView(clock, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    zoom = new SeekBar(this); zoom.setMax(1000); power = new SeekBar(this); power.setMax(1000); power.setProgress(pref.getInt("power", 500));
    panel = column(); panel.setBackgroundColor(0x99000000); box.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    iso = bar(1000); shutter = bar(1000); ev = bar(1000); ev.setProgress(500); wb = bar(4); focus = bar(1000);
    tools = row(panel);
    autoButton = button(tools, "自動", v -> { setAuto(param); refresh(); update(); });
    button(tools, "拡大", v -> scale(view.getScaleX() > 1 ? 1 : 3));
    button(tools, "ピーキング", v -> { peaking = !peaking; peak.setImageBitmap(null); view.removeCallbacks(peakTask); if (peaking) view.post(peakTask); });
    chips = row(panel);
    for (int i = 0; i < 5; i++) { final int n = i; chip[i] = button(chips, NAMES[i], v -> select(param == n ? -1 : n)); }
    GestureDetector taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
      public boolean onDown(MotionEvent e) { return true; }
      public boolean onSingleTapUp(MotionEvent e) { point(e); view.postDelayed(unlock, 3000); return true; }
      public void onLongPress(MotionEvent e) { point(e); say("AF固定(タップで解除)"); }
    });
    ScaleGestureDetector pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
      public boolean onScale(ScaleGestureDetector d) { addZoom((int)((d.getScaleFactor()-1)*800)); return true; }
    });
    view.setOnTouchListener((v, e) -> { pinch.onTouchEvent(e); if (e.getPointerCount() == 1 && !pinch.isInProgress()) taps.onTouchEvent(e); return true; });
    root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
    modes = row(root);
    button(modes, "● おまかせ", v -> mode(false)); button(modes, "プロ", v -> mode(true));
    shots = row(root);
    Button last = button(shots, "", v -> { if (lastUri != null) try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(lastUri, lastType).addFlags(1)); } catch (ActivityNotFoundException e) { say("表示できるアプリがありません"); } });
    icon(last, 9, 34);
    shutterButton = videoButton = button(shots, "", v -> {
      if (videoMode) { if (recording) stopVideo(true); else startVideo(); return; }
      if (busy) return; busy = true; if (timer) { say("3秒後に撮影"); handler.postDelayed(this::shoot, 3000); } else shoot(); });
    icon(shutterButton, 11, 72); shutterButton.setOnLongClickListener(v -> true);
    icon(button(shots, "", v -> { if (busy || recording) return; camIndex++; afLock = manualFocus = manualExp = false; tapX = -1; select(-1); close(); open(); }), 10, 34);
    kinds = row(root);
    button(kinds, "● 写真", v -> kind(false)); button(kinds, "動画", v -> kind(true));
    for (LinearLayout l : new LinearLayout[]{top, shots}) for (int i = 0; i < l.getChildCount(); i++) icons.add(l.getChildAt(i));
    if (lefty) for (LinearLayout l : new LinearLayout[]{top, shots, chips, tools}) for (int i = l.getChildCount()-2; i >= 0; i--) { View c = l.getChildAt(i); l.removeViewAt(i); l.addView(c); }
    turn = new OrientationEventListener(this) { public void onOrientationChanged(int o) {
      if (o < 0 || recording) return; int d = (o+45)/90*90%360;
      if (d != deg) { deg = d; for (View i : icons) i.setRotation(d == 270 ? 90 : -d); }
    }};
    for (LinearLayout l : new LinearLayout[]{modes, kinds, chips, tools}) for (int i = 0; i < l.getChildCount(); i++) { Button c = (Button)l.getChildAt(i); c.setMinHeight(dp(36)); c.setMinimumHeight(dp(36)); c.setTextSize(14); }
    setContentView(root); mode(false);
    final String crash = pref.getString("crash", null);
    if (crash != null) {
      pref.edit().remove("crash").apply();
      new AlertDialog.Builder(this).setTitle("前回のエラー").setMessage(crash).setNegativeButton("閉じる", null)
        .setPositiveButton("コピー", (x, w) -> ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("crash", crash))).show();
    }
  }
  SeekBar bar(int max) {
    SeekBar b = new SeekBar(this); b.setMax(max); b.setPadding(dp(16), dp(10), dp(16), dp(10)); panel.addView(b);
    b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onStartTrackingTouch(SeekBar x) {
        if (x == iso || x == shutter) { if (!manualExp) { setExposureSliders(); manualExp = true; } holdFocus(); }
      }
      public void onStopTrackingTouch(SeekBar x) {}
      public void onProgressChanged(SeekBar x, int v, boolean user) {
        if (!user) return;
        if (x == focus) manualFocus = true;
        if (x == wb) { awb = WB[v]; say("WB " + WBN[v]); }
        if (x == ev) say(manualExp ? "手動露出中はEVは効きません" : "EV " + (v-500)/5 + "%");
        refresh(); update();
      }
    });
    return b;
  }
  void select(int n) {
    if (n >= 0 && n < 2 && (info == null || !manualSensor())) { say("このカメラは手動ISO/SSに非対応"); n = -1; }
    if (n == 4 && minFocus() <= 0) { say("このカメラは手動フォーカスに非対応"); n = -1; }
    param = n; if (n != 4) { peaking = false; peak.setImageBitmap(null); scale(1); }
    if (n == 3) for (int i = 0; i < 5; i++) if (WB[i] == awb) wb.setProgress(i);
    refresh();
  }
  void setAuto(int n) {
    if (n == 0 || n == 1) manualExp = false;
    if (n == 2) ev.setProgress(500);
    if (n == 3) { awb = 1; wb.setProgress(0); }
    if (n == 4) manualFocus = afLock = false;
  }
  void refresh() {
    SeekBar[] bars = {iso, shutter, ev, wb, focus};
    boolean[] manual = {manualExp, manualExp, ev.getProgress() != 500, awb != 1, manualFocus};
    for (int i = 0; i < 5; i++) {
      bars[i].setVisibility(i == param ? View.VISIBLE : View.GONE);
      android.text.SpannableString text = new android.text.SpannableString(NAMES[i] + (manual[i] ? "●" : ""));
      if (manual[i]) { text.setSpan(new android.text.style.SuperscriptSpan(), NAMES[i].length(), text.length(), 0); text.setSpan(new android.text.style.RelativeSizeSpan(0.6f), NAMES[i].length(), text.length(), 0); }
      chip[i].setText(text); chip[i].setTextColor(i == param ? Color.YELLOW : Color.WHITE);
    }
    tools.setVisibility(param >= 0 ? View.VISIBLE : View.GONE);
    for (int i = 0; i < tools.getChildCount(); i++) { View c = tools.getChildAt(i); if (c != autoButton) c.setVisibility(param == 4 ? View.VISIBLE : View.GONE); }
  }
  void sliders() { refresh(); }
  void mode(boolean on) {
    pro = on; panel.setVisibility(on ? View.VISIBLE : View.GONE);
    if (!on) for (int i = 0; i < 5; i++) setAuto(i);
    mark(modes, on); select(-1); update();
  }
  void kind(boolean video) { if (recording || busy) return; videoMode = video; mark(kinds, video); icon(shutterButton, video ? 12 : 11, 72); }
  void mark(LinearLayout l, boolean second) { for (int i = 0; i < 2; i++) ((Button)l.getChildAt(i)).setTextColor((i == 1) == second ? Color.YELLOW : Color.GRAY); }
  void scale(float z) { for (View x : new View[]{view, peak}) { x.setScaleX(z); x.setScaleY(z); } }
  void addZoom(int d) { zoom.setProgress(zoom.getProgress() + d); update(); }
  void point(MotionEvent e) {
    view.removeCallbacks(unlock); tap(e.getX()/view.getWidth(), e.getY()/view.getHeight());
    ringX = view.getLeft() + view.getWidth()/2f + (e.getX() - view.getWidth()/2f)*view.getScaleX();
    ringY = view.getTop() + view.getHeight()/2f + (e.getY() - view.getHeight()/2f)*view.getScaleY();
    ring.invalidate(); ring.removeCallbacks(hideRing); ring.postDelayed(hideRing, 1500);
  }
  void recUi(boolean on) {
    for (View v : new View[]{top, modes, kinds}) v.setVisibility(on ? View.INVISIBLE : View.VISIBLE);
    panel.setVisibility(!on && pro ? View.VISIBLE : View.GONE); clock.setVisibility(on ? View.VISIBLE : View.GONE);
    if (on) { clock.setBase(SystemClock.elapsedRealtime()); clock.start(); } else clock.stop();
  }
  void settings() {
    SharedPreferences pref = getPreferences(0); LinearLayout l = column();
    TextView t = new TextView(this); t.setText("処理の強さ"); l.addView(t);
    SeekBar b = new SeekBar(this); b.setMax(1000); b.setProgress(power.getProgress()); l.addView(b);
    button(l, "音量ボタン: " + (volZoom ? "ズーム" : "撮影"), v -> { volZoom = !volZoom; ((Button)v).setText("音量ボタン: " + (volZoom ? "ズーム" : "撮影")); pref.edit().putBoolean("vol", volZoom).apply(); });
    button(l, "左右反転: " + (lefty ? "ON" : "OFF"), v -> { pref.edit().putBoolean("left", !lefty).apply(); recreate(); });
    button(l, "縦横の補正(このカメラ): " + stretch() + "%", v -> {
      int[] list = {100, 125, 150, 178, 200}; int k = 0;
      for (int n = 0; n < list.length; n++) if (list[n] == stretch()) k = n;
      pref.edit().putInt("stretch" + camIndex%2, list[(k+1)%list.length]).apply(); ((Button)v).setText("縦横の補正(このカメラ): " + stretch() + "%");
      if (preview != null) layoutPreview(); });
    button(l, "端末診断", v -> diagnose());
    new AlertDialog.Builder(this).setTitle("設定 - CamApp 1.0").setView(l).setPositiveButton("閉じる", null)
      .setOnDismissListener(d -> { power.setProgress(b.getProgress()); pref.edit().putInt("power", b.getProgress()).apply(); }).show();
  }
  void icon(Button b, final int type, int size) {
    final int px = dp(size);
    android.graphics.drawable.Drawable d = new android.graphics.drawable.Drawable() {
      public void draw(Canvas c) {
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG); q.setColor(type == 1 || type == 3 ? Color.YELLOW : Color.WHITE);
        q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(type > 10 ? 1f : 1.8f); q.setStrokeCap(Paint.Cap.ROUND); q.setStrokeJoin(Paint.Join.ROUND);
        c.save(); c.translate(getBounds().left, getBounds().top); c.scale(px/24f, px/24f);
        Path a = new Path();
        if (type < 2) { a.moveTo(13,2); a.lineTo(5,14); a.lineTo(11,14); a.lineTo(10,22); a.lineTo(19,9); a.lineTo(13,9); a.close(); }
        else if (type < 4) { a.addCircle(12,13,8, Path.Direction.CW); a.moveTo(9,2); a.lineTo(15,2); if (type == 2) { a.moveTo(12,9); a.lineTo(12,13); a.lineTo(15,15); } }
        else if (type == 4) { a.addRoundRect(new RectF(3,9,15,21), 2, 2, Path.Direction.CW); a.moveTo(6,6); a.lineTo(18,6); a.lineTo(18,18); a.moveTo(9,3); a.lineTo(21,3); a.lineTo(21,15); }
        else if (type < 7) { a.addRoundRect(new RectF(4,4,20,20), 3, 3, Path.Direction.CW); if (type == 5) { a.moveTo(12,8); a.lineTo(12,16); a.moveTo(8,12); a.lineTo(16,12); } else { a.moveTo(3,21); a.lineTo(21,3); } }
        else if (type == 7) { for (int i = 9; i <= 15; i += 6) { a.moveTo(i,3); a.lineTo(i,21); a.moveTo(3,i); a.lineTo(21,i); } }
        else if (type == 8) { for (int i = 5; i <= 19; i += 7) a.addCircle(12,i,1, Path.Direction.CW); }
        else if (type == 9) { a.addRoundRect(new RectF(3,4,21,20), 3, 3, Path.Direction.CW); a.moveTo(4,18); a.lineTo(9,12); a.lineTo(13,16); a.lineTo(16,13); a.lineTo(20,18); a.addCircle(15,9,1.5f, Path.Direction.CW); }
        else if (type == 10) { RectF r = new RectF(4,4,20,20); a.addArc(r,200,140); a.lineTo(19,4); a.addArc(r,20,140); a.lineTo(5,20); }
        else a.addCircle(12,12,11, Path.Direction.CW);
        if (type == 3) { Paint t = new Paint(Paint.ANTI_ALIAS_FLAG); t.setColor(Color.YELLOW); t.setTextSize(11); t.setTextAlign(Paint.Align.CENTER); c.drawText("3", 12, 17, t); }
        c.drawPath(a, q);
        q.setStyle(Paint.Style.FILL); if (type > 11) q.setColor(0xffff3b30);
        if (type == 11 || type == 12) c.drawCircle(12,12,9,q);
        if (type == 13) c.drawRoundRect(new RectF(8,8,16,16), 1.5f, 1.5f, q);
        c.restore();
      }
      public void setAlpha(int a) {} public void setColorFilter(ColorFilter f) {} public int getOpacity() { return PixelFormat.TRANSLUCENT; }
      public int getIntrinsicWidth() { return px; } public int getIntrinsicHeight() { return px; }
    };
    b.setCompoundDrawablesWithIntrinsicBounds(null, d, null, null);
    b.setPadding(0, dp(8), 0, dp(8));
  }
  int procIcon() { return merge ? 4 : bright || sharp ? 5 : 6; }
  boolean legacy() { return info.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) == CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY; }
  void processing(final Button from) {
    final boolean[] on = {merge, bright, sharp};
    new AlertDialog.Builder(this).setTitle("画像処理(写真)")
      .setMultiChoiceItems(new String[]{"複数枚合成(ノイズ低減・古い機種は不安定)", "暗い部分を明るくする", "輪郭をくっきりさせる"}, on, (x, i, c) -> on[i] = c)
      .setPositiveButton("決定", (x, w) -> {
        merge = on[0]; bright = on[1]; sharp = on[2];
        getPreferences(0).edit().putBoolean("merge", merge).putBoolean("bright", bright).putBoolean("sharp", sharp).apply();
        icon(from, procIcon(), 30); say(merge || bright || sharp ? "画像処理を変更しました" : "画像処理 OFF");
      }).setNegativeButton("キャンセル", null).show();
  }
  int rotation() {
    int o = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
    return (info.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT ? o - deg + 360 : o + deg) % 360;
  }
  LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(1); return l; }
  LinearLayout row(LinearLayout p) { LinearLayout l = new LinearLayout(this); p.addView(l); return l; }
  int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
  Button button(LinearLayout p, String s, View.OnClickListener c) {
    Button b = new Button(this); b.setText(s); b.setTextSize(13); b.setOnClickListener(c);
    b.setAllCaps(false); b.setSingleLine(true); b.setTextColor(Color.WHITE); b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(0, 0, 0, 0); b.setStateListAnimator(null);
    android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable(); mask.setColor(Color.WHITE); mask.setCornerRadius(dp(24));
    b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x55ffffff), null, mask));
    p.addView(b, p.getOrientation() == 0 ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2));
    return b;
  }
  void say(String s) { runOnUiThread(() -> status.setText(s)); }

  protected void onResume() { super.onResume(); turn.enable(); if (view.isAvailable()) open(); }
  protected void onDestroy() { handler.getLooper().quit(); super.onDestroy(); }
  protected void onPause() { turn.disable(); close(); super.onPause(); }
  public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { open(); }
  public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {
    if (preview == null) return;
    s.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
  }
  public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
  public void onSurfaceTextureUpdated(SurfaceTexture s) {}
  public void onRequestPermissionsResult(int c, String[] p, int[] r) { if (checkSelfPermission(android.Manifest.permission.CAMERA) == 0) open(); else say("カメラの許可が必要です"); }

  void open() {
    if (cam != null || opening) return;
    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.CAMERA) != 0) {
      requestPermissions(new String[]{android.Manifest.permission.CAMERA, android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1); return;
    }
    try {
      CameraManager m = (CameraManager)getSystemService(CAMERA_SERVICE);
      String[] ids = m.getCameraIdList(); String id = ids[camIndex % ids.length];
      info = m.getCameraCharacteristics(id);
      StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
      size = pick(map.getOutputSizes(ImageFormat.JPEG), 5100000);
      preview = pick(map.getOutputSizes(SurfaceTexture.class), 1600000);
      if (legacy()) for (Size c : map.getOutputSizes(SurfaceTexture.class)) if (c.getWidth() == 1280 && c.getHeight() == 960) preview = c;
      reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.JPEG, 10);
      reader.setOnImageAvailableListener(r -> {
        try (Image i = r.acquireNextImage()) {
          java.nio.ByteBuffer buf = i.getPlanes()[0].getBuffer(); byte[] d = new byte[buf.remaining()]; buf.get(d); frames.add(d);
        }
        if (legacy() && busy && frames.size() < expected && session != null) try { session.capture(still, stillCallback, handler); }
          catch (Exception e) { expected = frames.size(); }
        finishIfReady();
      }, handler);
      layoutPreview();
      opening = true;
      m.openCamera(id, new CameraDevice.StateCallback() {
        public void onOpened(CameraDevice c) { opening = false; cam = c; view.postDelayed(() -> { sliders(); if (cam == c) start(); }, 200); }
        public void onDisconnected(CameraDevice c) { opening = false; c.close(); cam = null; }
        public void onError(CameraDevice c, int e) { opening = false; busy = false; session = null; c.close(); cam = null; say("カメラエラー " + e); }
      }, handler);
    } catch (Exception e) { opening = false; say("起動失敗: " + e.getMessage()); }
  }
  int stretch() { return getPreferences(0).getInt("stretch" + camIndex%2, 100); }
  void layoutPreview() {
    int bw = ((View)view.getParent()).getWidth(), bh = ((View)view.getParent()).getHeight();
    float ratio = stretch()/100f * preview.getWidth() / preview.getHeight();
    int w = Math.min(bw, (int)(bh/ratio));
    for (View x : new View[]{view, grid, peak}) x.setLayoutParams(new FrameLayout.LayoutParams(w, (int)(w*ratio), Gravity.CENTER));
  }
  float sensorAspect() {
    Rect a = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
    return (float)a.width()/a.height();
  }
  Size pick(Size[] all, int max) {
    Size best = null, small = all[0];
    for (Size s : all) {
      int a = s.getWidth()*s.getHeight();
      if (a < small.getWidth()*small.getHeight()) small = s;
      if (a <= max && Math.abs((float)s.getWidth()/s.getHeight() - sensorAspect()) < 0.03f && (best == null || a > best.getWidth()*best.getHeight())) best = s;
    }
    return best != null ? best : small;
  }
  void start() {
    try {
      SurfaceTexture t = view.getSurfaceTexture(); t.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
      surface = new Surface(t);
      cam.createCaptureSession(Arrays.asList(surface, reader.getSurface()), new CameraCaptureSession.StateCallback() {
        public void onConfigured(CameraCaptureSession s) { session = s; update(); }
        public void onConfigureFailed(CameraCaptureSession s) { session = null; busy = false; say("カメラ設定に失敗(切替ボタンで再試行できます)"); }
      }, handler);
    } catch (Exception e) { say(e.getMessage()); }
  }
  void close() { stopVideo(false); opening = false; if (cam != null) cam.close(); cam = null; session = null; if (reader != null) reader.close(); reader = null; busy = false; }

  float minFocus() { Float f = info == null ? null : info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE); return f == null ? 0 : f; }
  boolean manualSensor() {
    int[] c = info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
    if (c != null) for (int x : c) if (x == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) return true;
    return false;
  }
  CaptureRequest.Builder request(int template, Surface target) throws CameraAccessException {
    CaptureRequest.Builder q = cam.createCaptureRequest(template); q.addTarget(target);
    if (recording) q.addTarget(recSurface);
    if (manualFocus && minFocus() > 0) { q.set(CaptureRequest.CONTROL_AF_MODE, 0); q.set(CaptureRequest.LENS_FOCUS_DISTANCE, minFocus()*focus.getProgress()/1000f); }
    else q.set(CaptureRequest.CONTROL_AF_MODE, afLock ? CaptureRequest.CONTROL_AF_MODE_AUTO : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
    q.set(CaptureRequest.CONTROL_AWB_MODE, pro ? awb : 1);
    if (pro && manualExp && manualSensor()) {
      Range<Integer> i = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
      Range<Long> e = info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
      long max = Math.min(e.getUpper(), 500000000L);
      long ns = (long)(e.getLower() * Math.pow((double)max/e.getLower(), shutter.getProgress()/1000.0));
      q.set(CaptureRequest.CONTROL_AE_MODE, 0);
      q.set(CaptureRequest.SENSOR_SENSITIVITY, i.getLower() + (i.getUpper()-i.getLower())*iso.getProgress()/1000);
      q.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ns);
      say("ISO " + q.get(CaptureRequest.SENSOR_SENSITIVITY) + " / " + String.format(Locale.US, "%.1f", ns/1000000.0) + "ms");
    } else if (pro) {
      Range<Integer> r = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
      q.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, r.getLower() + (r.getUpper()-r.getLower())*ev.getProgress()/1000);
    }
    q.set(CaptureRequest.FLASH_MODE, torch ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
    Rect a = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
    float z = 1 + (info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)-1)*zoom.getProgress()/1000f;
    int w = (int)(a.width()/z), h = (int)(a.height()/z), x = (a.width()-w)/2, y = (a.height()-h)/2;
    if (z > 1.001f) q.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x, y, x+w, y+h));
    if (tapX >= 0) {
      int o = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
      float px = info.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT ? 1-tapX : tapX;
      float sx = o == 270 ? 1-tapY : tapY, sy = o == 270 ? px : 1-px;
      int side = w/10, rx = x + Math.max(0, Math.min(w-side, (int)(sx*w) - side/2)), ry = y + Math.max(0, Math.min(h-side, (int)(sy*h) - side/2));
      MeteringRectangle[] area = { new MeteringRectangle(rx, ry, side, side, 1000) };
      if (info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) > 0) q.set(CaptureRequest.CONTROL_AF_REGIONS, area);
      if (info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) > 0) q.set(CaptureRequest.CONTROL_AE_REGIONS, area);
    }
    return q;
  }
  void update() {
    if (session == null) return;
    try { session.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, surface).build(), new CameraCaptureSession.CaptureCallback() {
      public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult t) {
        Integer i = t.get(CaptureResult.SENSOR_SENSITIVITY); Long e = t.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        if (!manualExp && i != null && e != null) { lastIso = i; lastExp = e; }
        Float f = t.get(CaptureResult.LENS_FOCUS_DISTANCE); if (f != null) lastFocus = f;
      }
    }, handler); }
    catch (Exception e) { say(e.getMessage()); }
  }
  void lockFocus() {
    if (session == null) return;
    afLock = !afLock; manualFocus = false; update();
    if (afLock) try {
      CaptureRequest.Builder q = request(CameraDevice.TEMPLATE_PREVIEW, surface);
      q.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
      session.capture(q.build(), null, handler);
    } catch (Exception e) { say(e.getMessage()); }
    say(afLock ? "AF固定 ON" : "AF固定 OFF");
  }
  void tap(float x, float y) {
    if (session == null || busy) return;
    tapX = x; tapY = y; manualFocus = false; afLock = true; update();
    try {
      CaptureRequest.Builder q = request(CameraDevice.TEMPLATE_PREVIEW, surface);
      q.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL); session.capture(q.build(), null, handler);
      q.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START); session.capture(q.build(), null, handler);
    } catch (Exception e) { say(e.getMessage()); }
    say(manualExp && pro ? "タップ位置にピント(露出は手動のまま)" : "タップ位置にピントと露出を合わせます");
  }
  void setExposureSliders() {
    Range<Integer> i = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
    Range<Long> e = info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
    long max = Math.min(e.getUpper(), 500000000L);
    iso.setProgress((int)(1000L*(lastIso - i.getLower())/Math.max(1, i.getUpper()-i.getLower())));
    shutter.setProgress((int)(1000*Math.log((double)lastExp/e.getLower())/Math.log((double)max/e.getLower())));
  }
  final Runnable peakTask = new Runnable() { public void run() {
    if (!peaking) return;
    Bitmap src = view.getBitmap(360, 480);
    if (src != null) {
      int w = 360, h = 480; int[] a = new int[w*h], out = new int[w*h]; src.getPixels(a, 0, w, 0, 0, w, h); src.recycle();
      for (int i = 0; i < w*(h-1)-1; i++) { int g = a[i]>>8&255; if (Math.abs(g-(a[i+1]>>8&255)) + Math.abs(g-(a[i+w]>>8&255)) > 36) out[i] = 0xffff2020; }
      peak.setImageBitmap(Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888));
    }
    view.postDelayed(this, 250);
  }};
  void holdFocus() {
    if (manualFocus || afLock) return;
    if (minFocus() > 0 && lastFocus >= 0) { manualFocus = true; focus.setProgress((int)(1000*lastFocus/minFocus())); }
    else afLock = true;
  }
  public boolean onKeyDown(int k, KeyEvent e) {
    if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_CAMERA) {
      if (volZoom && k != KeyEvent.KEYCODE_CAMERA) addZoom(k == KeyEvent.KEYCODE_VOLUME_UP ? 50 : -50);
      else if (e.getRepeatCount() == 0) shutterButton.performClick();
      return true;
    }
    if (k == KeyEvent.KEYCODE_FOCUS) { if (e.getRepeatCount() == 0 && !afLock) lockFocus(); return true; }
    return super.onKeyDown(k, e);
  }
  void startVideo() {
    if (session == null || busy) return;
    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
      requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 2); say("マイクを許可してから、もう一度録画を押してください"); return;
    }
    try {
      int id = Integer.parseInt(((CameraManager)getSystemService(CAMERA_SERVICE)).getCameraIdList()[camIndex % ((CameraManager)getSystemService(CAMERA_SERVICE)).getCameraIdList().length]);
      boolean legacy = info.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) == CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY;
      int quality_ = legacy ? (CamcorderProfile.hasProfile(id, CamcorderProfile.QUALITY_480P) ? CamcorderProfile.QUALITY_480P : CamcorderProfile.QUALITY_LOW)
        : CamcorderProfile.hasProfile(id, CamcorderProfile.QUALITY_1080P) ? CamcorderProfile.QUALITY_1080P
        : CamcorderProfile.hasProfile(id, CamcorderProfile.QUALITY_720P) ? CamcorderProfile.QUALITY_720P : CamcorderProfile.QUALITY_HIGH;
      recorder = new MediaRecorder();
      recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER); recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
      recorder.setProfile(CamcorderProfile.get(id, quality_));
      recorder.setOrientationHint(rotation());
      if (legacy) { recorder.setVideoSize(640, 480); recorder.setVideoEncodingBitRate(2500000); }
      String name = "CamApp_" + System.currentTimeMillis() + ".mp4";
      if (Build.VERSION.SDK_INT >= 29) {
        ContentValues v = new ContentValues(); v.put("_display_name", name); v.put("mime_type", "video/mp4"); v.put("relative_path", "Movies/CamApp");
        videoUri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        file = getContentResolver().openFileDescriptor(videoUri, "rw"); recorder.setOutputFile(file.getFileDescriptor());
      } else {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "CamApp"); dir.mkdirs();
        videoFile = new File(dir, name); recorder.setOutputFile(videoFile.getPath());
      }
      recorder.prepare(); recSurface = recorder.getSurface();
      session.stopRepeating(); session = null; busy = true;
      if (legacy) { view.getSurfaceTexture().setDefaultBufferSize(640, 480); surface = new Surface(view.getSurfaceTexture()); }
      cam.createCaptureSession(Arrays.asList(surface, recSurface), new CameraCaptureSession.StateCallback() {
        public void onConfigured(CameraCaptureSession s) { runOnUiThread(() -> {
          try { session = s; recording = true; recorder.start(); update(); icon(videoButton, 13, 72); recUi(true); say("録画中"); }
          catch (Exception e) { say("録画失敗: " + e); stopVideo(true); }
        }); }
        public void onConfigureFailed(CameraCaptureSession s) { say("この端末では録画設定に失敗しました"); runOnUiThread(() -> stopVideo(true)); }
      }, handler);
    } catch (Exception e) { say("録画失敗: " + e); stopVideo(true); }
  }
  void stopVideo(boolean restart) {
    if (recorder == null) return;
    boolean ok = recording; recording = false; busy = false;
    if (session != null) { try { session.stopRepeating(); } catch (Exception e) {} session = null; }
    try { if (ok) recorder.stop(); } catch (RuntimeException e) { ok = false; }
    recorder.release(); recorder = null;
    try { if (file != null) file.close(); } catch (IOException e) { ok = false; }
    if (!ok) { if (videoUri != null) getContentResolver().delete(videoUri, null, null); if (videoFile != null) videoFile.delete(); }
    else if (videoFile != null) MediaScannerConnection.scanFile(this, new String[]{videoFile.getPath()}, null, null);
    if (ok && videoUri != null) { lastUri = videoUri; lastType = "video/*"; }
    file = null; videoUri = null; videoFile = null; icon(videoButton, videoMode ? 12 : 11, 72); recUi(false);
    if (ok) say("動画を保存しました");
    if (restart) { if (legacy()) { close(); view.postDelayed(this::open, 700); } else start(); }
  }
  void shoot() {
    if (session == null) { busy = false; return; }
    try {
      int n = merge && !legacy() ? 8 : 1; frames.clear(); expected = n;
      CaptureRequest.Builder q = request(CameraDevice.TEMPLATE_STILL_CAPTURE, reader.getSurface());
      q.set(CaptureRequest.JPEG_QUALITY, (byte)97);
      if (!merge && !bright && !sharp && stretch() == 100) q.set(CaptureRequest.JPEG_ORIENTATION, rotation());
      say(merge && legacy() ? "この機種は合成に未対応のため1枚で撮影します" : "撮影中… 動かさないでください");
      still = q.build();
      stillCallback = new CameraCaptureSession.CaptureCallback() {
        public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) { expected = legacy() ? frames.size() : expected-1; finishIfReady(); }
      };
      if (legacy()) session.capture(still, stillCallback, handler);
      else session.captureBurst(Collections.nCopies(n, still), stillCallback, handler);
    } catch (Exception e) { busy = false; say(e.getMessage()); }
  }
  void finishIfReady() {
    if (!busy || frames.size() < expected) return;
    if (frames.isEmpty()) { busy = false; say("撮影に失敗しました"); return; }
    List<byte[]> list = new ArrayList<>(frames); frames.clear(); expected = Integer.MAX_VALUE;
    int rotation = rotation(); float k = stretch()/100f; boolean raw = !merge && !bright && !sharp && k == 1, br = bright, sh = sharp;
    float strength = power.getProgress()/1000f;
    say("処理中…");
    new Thread(() -> {
      try {
        if (raw) { save(null, list.get(0)); say("保存しました"); busy = false; return; }
        Bitmap b = Processor.run(list, strength, br, sh);
        Matrix m = new Matrix(); m.postRotate(rotation); if (k != 1) m.postScale(deg % 180 == 0 ? 1 : k, deg % 180 == 0 ? k : 1);
        save(Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true), null);
        say("保存しました");
      } catch (Exception | OutOfMemoryError e) { say("処理失敗: " + e); }
      busy = false;
    }).start();
  }
  void save(Bitmap b, byte[] jpeg) throws IOException {
    String name = "CamApp_" + System.currentTimeMillis() + ".jpg";
    if (Build.VERSION.SDK_INT >= 29) {
      ContentValues v = new ContentValues(); v.put("_display_name", name); v.put("mime_type", "image/jpeg"); v.put("relative_path", "Pictures/CamApp");
      Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
      try (OutputStream o = getContentResolver().openOutputStream(u)) { lastUri = u; lastType = "image/*"; if (jpeg != null) o.write(jpeg); else b.compress(Bitmap.CompressFormat.JPEG, 95, o); }
    } else {
      File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CamApp"); dir.mkdirs();
      File f = new File(dir, name);
      try (OutputStream o = new FileOutputStream(f)) { if (jpeg != null) o.write(jpeg); else b.compress(Bitmap.CompressFormat.JPEG, 95, o); }
      MediaScannerConnection.scanFile(this, new String[]{f.getPath()}, null, (path, u) -> { lastUri = u; lastType = "image/*"; });
    }
  }
  void diagnose() {
    if (info == null) return;
    new AlertDialog.Builder(this).setTitle("端末診断").setMessage(Build.MODEL + " / Android " + Build.VERSION.RELEASE
      + "\nハードウェアレベル: " + info.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) + " (2=LEGACY)"
      + "\n手動露出: " + manualSensor() + "\n手動フォーカス: " + (minFocus() > 0)
      + "\nISO: " + info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
      + "\n露光時間(ns): " + info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
      + "\n撮影サイズ: " + size + "\nプレビュー: " + preview + " / 表示: " + view.getWidth() + "x" + view.getHeight() + "\nセンサー: " + info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)).setPositiveButton("OK", null).show();
  }
}
