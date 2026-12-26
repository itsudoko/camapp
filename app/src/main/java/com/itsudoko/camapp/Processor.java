package com.itsudoko.camapp;
import android.graphics.*;
import java.util.List;

/** 複数枚の位置合わせ合成 → 暗部補正 → 輪郭強調(AI不使用) */
class Processor {
  static Bitmap run(List<byte[]> frames, float strength, boolean bright, boolean sharp) {
    int w = 0, h = 0; int[] ref = null, cur = null; short[] sum = null;
    for (byte[] f : frames) {
      Bitmap b = BitmapFactory.decodeByteArray(f, 0, f.length);
      if (ref == null) { w = b.getWidth(); h = b.getHeight(); ref = new int[w*h]; sum = new short[w*h*3]; }
      int[] px = ref;
      if (f != frames.get(0)) { if (cur == null) cur = new int[w*h]; px = cur; }
      b.getPixels(px, 0, w, 0, 0, w, h); b.recycle();
      int dx = 0, dy = 0;
      if (px != ref) {
        int[] c = search(ref, px, w, h, 0, 0, 48, 8, 32);
        c = search(ref, px, w, h, c[0], c[1], 7, 1, 16);
        dx = c[0]; dy = c[1];
      }
      for (int y = 0, i = 0; y < h; y++) for (int x = 0; x < w; x++, i++) {
        int sx = x + dx, sy = y + dy, r = ref[i], p = r;
        if (sx >= 0 && sy >= 0 && sx < w && sy < h) p = px[sy*w+sx];
        if (Math.abs((p>>8&255) - (r>>8&255)) > 40) p = r; // 動いた部分は基準画像を使い残像を防ぐ
        sum[i*3] += p>>16&255; sum[i*3+1] += p>>8&255; sum[i*3+2] += p&255;
      }
    }
    cur = null;
    int n = frames.size(); long total = 0;
    for (int i = 0; i < w*h; i++) {
      int r = sum[i*3]/n, g = sum[i*3+1]/n, b = sum[i*3+2]/n;
      ref[i] = 0xff000000 | r<<16 | g<<8 | b; total += g;
    }
    sum = null;
    double mean = Math.max(0.02, total / (255.0*w*h));
    double gamma = Math.max(0.45, Math.min(1, Math.log(0.45)/Math.log(mean)));
    gamma = bright ? 1 + (gamma - 1) * strength : 1;
    int[] lut = new int[256];
    for (int i = 0; i < 256; i++) lut[i] = (int)Math.round(255*Math.pow(i/255.0, gamma));
    for (int i = 0; i < ref.length; i++) {
      int p = ref[i];
      ref[i] = 0xff000000 | lut[p>>16&255]<<16 | lut[p>>8&255]<<8 | lut[p&255];
    }
    Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    int[] row = new int[w];
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        int i = y*w+x, p = ref[i];
        if (sharp && x > 0 && y > 0 && x < w-1 && y < h-1) {
          int g = p>>8&255;
          int blur = ((ref[i-1]>>8&255)+(ref[i+1]>>8&255)+(ref[i-w]>>8&255)+(ref[i+w]>>8&255))/4;
          int d = g - blur;
          if (Math.abs(d) > 3) { // 小さな差はノイズとみなして強調しない
            int a = (int)(d * strength * 1.2f);
            p = 0xff000000 | clip((p>>16&255)+a)<<16 | clip(g+a)<<8 | clip((p&255)+a);
          }
        }
        row[x] = p;
      }
      out.setPixels(row, 0, w, 0, y, w, 1);
    }
    return out;
  }
  static int clip(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }
  static int[] search(int[] a, int[] b, int w, int h, int cx, int cy, int range, int step, int grid) {
    long best = Long.MAX_VALUE; int[] res = {cx, cy};
    for (int dy = cy-range; dy <= cy+range; dy += step) for (int dx = cx-range; dx <= cx+range; dx += step) {
      long s = 0;
      for (int y = 64; y < h-64; y += grid) for (int x = 64; x < w-64; x += grid)
        s += Math.abs((a[y*w+x]>>8&255) - (b[(y+dy)*w+x+dx]>>8&255));
      if (s < best) { best = s; res[0] = dx; res[1] = dy; }
    }
    return res;
  }
}
