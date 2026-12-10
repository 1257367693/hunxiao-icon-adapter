package io.github.naticon;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

/**
 * 图标适配判定引擎 —— APK 界面与 SystemUI hook 共用这一份算法，
 * 保证「APP 里看到的结论」和「状态栏里的真实行为」严格一致。
 *
 * 判定口径（用户视角）：状态栏里能正常显示图案 = 已适配；显示成白色/黑色方块 = 未适配。
 *
 * 做法：把图标拉伸画到 64x64 画布，统计像素特征：
 *   colorRatio = 非灰像素 / 不透明像素，>= 2%  → 彩色图标，系统会染成纯色块或直接显示色块
 *   fillRatio  = 不透明像素 / 包围盒面积，>= 阈值 → 实心块（满幅图标压成方块）
 *   opaque == 0                              → 空图标（什么都没有，也是白块）
 * 命中任意一条 → 未适配，需要替换成桌面图标；否则保持原样。
 */
public final class IconJudge {

    public static final int SIZE = 64;
    public static final float COLOR_RATIO = 0.02f;
    public static final int FILL_DEFAULT = 86;

    private IconJudge() {
    }

    public static final class Result {
        public boolean bad;          // true = 未适配
        public int opaque;
        public float fillRatio;
        public float colorRatio;
        public boolean byColor;
        public boolean byFill;
        public boolean empty;

        public String reason() {
            if (empty) return "空图标";
            StringBuilder sb = new StringBuilder();
            if (byColor) sb.append("彩色");
            if (byFill) {
                if (sb.length() > 0) sb.append('+');
                sb.append("实心块");
            }
            if (sb.length() == 0) return "单色线条";
            return sb.toString();
        }

        public String detail() {
            return reason() + " · 彩色 " + Math.round(colorRatio * 100) + "% · 填充 "
                    + Math.round(fillRatio * 100) + "%";
        }
    }

    /** 把 Drawable 拉伸画满 64x64 再判定（与 hook 完全同一套） */
    public static Result analyzeDrawable(Drawable d, Resources res, int fillThreshold) {
        if (d == null) return empty(fillThreshold);
        try {
            Bitmap bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Drawable copy = d;
            try {
                if (d.getConstantState() != null) {
                    copy = d.getConstantState().newDrawable(res).mutate();
                }
            } catch (Throwable ignored) {
            }
            copy.setBounds(0, 0, SIZE, SIZE);
            copy.draw(c);
            return analyzeBitmap(bmp, fillThreshold);
        } catch (Throwable t) {
            return empty(fillThreshold);
        }
    }

    public static Result analyzeBitmap(Bitmap bmp, int fillThreshold) {
        if (bmp == null) return empty(fillThreshold);
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            return evaluate(px, w, h, fillThreshold);
        } catch (Throwable t) {
            return empty(fillThreshold);
        }
    }

    private static Result empty(int fillThreshold) {
        Result r = new Result();
        r.bad = true;
        r.empty = true;
        r.opaque = 0;
        return r;
    }

    private static Result evaluate(int[] px, int w, int h, int fillThreshold) {
        if (fillThreshold <= 0) fillThreshold = FILL_DEFAULT;
        Result r = new Result();
        int minX = w, minY = h, maxX = -1, maxY = -1, colored = 0, opaque = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = px[y * w + x];
                int a = argb >>> 24;
                if (a <= 40) continue;
                opaque++;
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
                int cr = (argb >> 16) & 0xFF, cg = (argb >> 8) & 0xFF, cb = argb & 0xFF;
                int mx = Math.max(cr, Math.max(cg, cb));
                int mn = Math.min(cr, Math.min(cg, cb));
                if (mx - mn > 18) colored++;
            }
        }
        r.opaque = opaque;
        int bw = Math.max(1, maxX - minX + 1), bh = Math.max(1, maxY - minY + 1);
        r.fillRatio = opaque / (float) (bw * bh);
        r.colorRatio = opaque == 0 ? 0f : colored / (float) opaque;
        r.byColor = r.colorRatio > COLOR_RATIO;
        r.byFill = r.fillRatio * 100 >= fillThreshold;
        r.empty = opaque == 0;
        r.bad = r.byColor || r.byFill || r.empty;
        return r;
    }
}
