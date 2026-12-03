package io.github.naticon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.view.View;
import android.widget.ImageView;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * NatIcon —— 把 App 的桌面图标用作状态栏通知图标。
 *
 * 判定策略（"适配过的不动"）：
 *   1. 把系统原本要显示的 small icon 画成位图，统计其像素特征；
 *   2. 若图标带彩色（>=2% 非灰像素）或呈实心块（不透明像素占包围盒 >= 86%），
 *      说明它被状态栏渲染后必然是"白/黑方块"，此时替换为桌面图标；
 *   3. 若图标本身是干净的单色线条/剪影，保持原样。
 *
 * 配置（persist 属性，可 adb setprop 修改，改完重启 SystemUI 生效）：
 *   persist.naticon.mode     0=关闭 1=彩色桌面图标(默认) 2=单色剪影
 *   persist.naticon.debug    1=输出详细判定日志
 *   persist.naticon.fill     实心块判定阈值百分比，默认 86
 *   persist.naticon.block    不处理的应用包名，逗号分隔
 */
public class MainHook implements IXposedHookLoadPackage {

    static final String TAG = "NatIcon: ";
    static final String SYSTEMUI = "com.android.systemui";

    static int mode = 1;
    static boolean debug = false;
    static int fillThreshold = 86;
    static boolean force = false;
    static String blockList = "";
    static long lastCfgRead = 0;

    /** 图标判定结果缓存：key = pkg/resId/type */
    static final Map<String, Boolean> decisionCache = new HashMap<>();
    /** 桌面图标位图缓存 */
    static final Map<String, Bitmap> appIconCache = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 48;
        }
    };
    /** 已替换过的 View（用于清除系统着色） */
    static final Map<View, Boolean> replacedViews = new java.util.WeakHashMap<>();
    static final HashSet<String> logged = new HashSet<>();

    // ---- 统计 ----
    static final String RECENT_SYS = "/data/system/naticon/recent.txt";
    static final String RECENT_MEDIA = "/sdcard/Android/media/io.github.naticon/recent.txt";
    static final java.util.Map<String, Long> counted = new HashMap<>();
    static int statKept, statReplaced, statTotal;
    static long lastFlush;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!SYSTEMUI.equals(lp.packageName)) return;
        readConfig(true);
        restoreStats();
        if (debug) XposedBridge.log(TAG + "loaded in SystemUI, mode=" + mode + " debug=" + debug);
        try {
            final Class<?> iconView = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.StatusBarIconView", lp.classLoader);

            // 1) 在系统解析 small icon 的地方接管
            XposedBridge.hookAllMethods(iconView, "getIcon", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        handleGetIcon(param);
                    } catch (Throwable t) {
                        if (debug) XposedBridge.log(TAG + "getIcon err: " + t);
                    }
                }
            });

            // 2) 系统给图标上色时（会把手绘图染成单色），把颜色滤镜清掉
            for (String m : new String[]{"updateIconColor", "setStaticDrawableColor"}) {
                try {
                    XposedBridge.hookAllMethods(iconView, m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object self = param.thisObject;
                                if (!replacedViews.containsKey(self)) return;
                                Drawable d = ((ImageView) self).getDrawable();
                                if (d != null) d.clearColorFilter();
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "hook skipped (" + t + ")");
        }
    }

    // ------------------------------------------------------------------ 核心

    private void handleGetIcon(XC_MethodHook.MethodHookParam param) {
        Drawable original = (Drawable) param.getResult();
        if (original == null) return;
        if (param.args == null || param.args.length < 1 || param.args[0] == null) return;

        Object sbi = param.args[0];
        Object iconObj;
        try {
            iconObj = XposedHelpers.getObjectField(sbi, "icon");
        } catch (Throwable t) {
            return;
        }
        if (!(iconObj instanceof Icon)) return;
        Icon icon = (Icon) iconObj;

        readConfig(false);

        View view = (View) param.thisObject;
        int type = icon.getType();
        // URI 类型图标加载会走跨进程读取，避免在 UI 线程上冒险，保持原样
        if (type == Icon.TYPE_URI) return;
        int resId = 0;
        String pkg = null;
        if (type == Icon.TYPE_RESOURCE) {
            try {
                pkg = icon.getResPackage();
                resId = icon.getResId();
            } catch (Throwable ignored) {
            }
        }
        if (pkg == null || pkg.isEmpty()) pkg = packageFromNotification(view);
        if (pkg == null || pkg.isEmpty()) return;
        if ("android".equals(pkg) || SYSTEMUI.equals(pkg)) return;
        if (isBlocked(pkg)) return;

        String slot = "";
        try {
            slot = String.valueOf(XposedHelpers.getObjectField(view, "mSlot"));
        } catch (Throwable ignored) {
        }
        String key = iconKey(pkg, icon, type, resId);
        if (decisionCache.size() > 400) decisionCache.clear();
        Boolean bad = decisionCache.get(key);
        if (bad == null) {
            Stats st = analyze(original, view.getContext());
            boolean byColor = st.colorRatio > 0.02;
            boolean byFill = st.fillRatio * 100 >= fillThreshold;
            boolean empty = st.opaque == 0;
            bad = force || byColor || byFill || empty;
            decisionCache.put(key, bad);
            if (debug || (bad && logged.size() < 80)) {
                String line = TAG + "analyze slot=" + slot + " pkg=" + pkg + " type=" + type
                        + " res=0x" + Integer.toHexString(resId)
                        + " color=" + String.format("%.3f", st.colorRatio)
                        + " fill=" + String.format("%.2f", st.fillRatio)
                        + " opaque=" + st.opaque
                        + (byColor ? " [彩色]" : "") + (byFill ? " [实心块]" : "") + (empty ? " [空]" : "")
                        + " => " + (bad ? "REPLACE" : "keep");
                if (logged.add(key) || debug) XposedBridge.log(line);
            }
        }
        boolean applied = bad && mode != 0;
        record(pkg, applied, key);

        if (!bad) {
            replacedViews.remove(view);
            return;
        }
        if (mode == 0) return;

        Drawable replacement = buildReplacement(view.getContext(), pkg, view);
        if (replacement == null) return;
        param.setResult(replacement);
        replacedViews.put(view, Boolean.TRUE);
        // 立即清掉可能已存在的滤镜
        if (replacement instanceof BitmapDrawable) replacement.clearColorFilter();
    }

    /** 资源图标按 resId 缓存；位图图标按像素指纹缓存（同一包内可能有多个不同位图图标） */
    private static String iconKey(String pkg, Icon icon, int type, int resId) {
        if (type == Icon.TYPE_RESOURCE) return pkg + "/r/" + resId;
        StringBuilder sb = new StringBuilder(pkg).append("/t/").append(type);
        try {
            Object bo = XposedHelpers.callMethod(icon, "getBitmap");
            android.graphics.Bitmap b = (bo instanceof android.graphics.Bitmap) ? (android.graphics.Bitmap) bo : null;
            if (b != null) {
                int w = b.getWidth(), h = b.getHeight();
                sb.append('/').append(w).append('x').append(h).append('/');
                int fp = 17;
                for (int i = 1; i <= 6; i++) {
                    int x = Math.min(w - 1, w * i / 7);
                    int y = Math.min(h - 1, h * i / 7);
                    fp = fp * 31 + b.getPixel(x, y);
                }
                sb.append(fp);
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private String packageFromNotification(View view) {
        try {
            Object n = XposedHelpers.getObjectField(view, "mNotification");
            if (n != null) {
                Object p = XposedHelpers.callMethod(n, "getPackageName");
                return (String) p;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean isBlocked(String pkg) {
        if (blockList.isEmpty()) return false;
        for (String s : blockList.split(",")) {
            if (s.trim().equals(pkg)) return true;
        }
        return false;
    }

    // ------------------------------------------------------- 桌面图标 -> Drawable

    private Drawable buildReplacement(Context ctx, String pkg, View view) {
        try {
            Bitmap bmp = appIconCache.get(pkg);
            if (bmp == null) {
                Drawable appIcon = ctx.getPackageManager().getApplicationIcon(pkg);
                if (appIcon == null) return null;
                int size = 96;
                bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                c.drawColor(0x00000000);
                Drawable d = appIcon.getConstantState() != null
                        ? appIcon.getConstantState().newDrawable(ctx.getResources()).mutate()
                        : appIcon;
                d.setBounds(0, 0, size, size);
                d.draw(c);
                bmp = roundCorners(bmp, size);
                if (mode == 2) bmp = toSilhouette(bmp);
                if (debug) {
                    XposedBridge.log(TAG + "icon built " + pkg + " " + bmp.getWidth() + "x" + bmp.getHeight()
                            + " alpha(center)=" + (bmp.getPixel(bmp.getWidth() / 2, bmp.getHeight() / 2) >>> 24)
                            + " alpha(2,2)=" + (bmp.getPixel(2, 2) >>> 24));
                }
                appIconCache.put(pkg, bmp);
            }
            return new FixedBitmapDrawable(bmp);
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "build icon fail " + pkg + ": " + t);
            return null;
        }
    }

    /** 给非自适应图标补一个圆角遮罩，和系统图标观感统一（直接算像素，不依赖 Canvas 混合模式） */
    private static Bitmap roundCorners(Bitmap src, int size) {
        try {
            int w = src.getWidth(), h = src.getHeight();
            int[] px = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            float r = size * 0.23f;
            for (int y = 0; y < h; y++) {
                float cy = y + 0.5f;
                float dy = 0f;
                if (cy < r) dy = r - cy;
                else if (cy > h - r) dy = cy - (h - r);
                for (int x = 0; x < w; x++) {
                    if (dy == 0f && x + 0.5f > r && x + 0.5f < w - r) continue;
                    float cx = x + 0.5f;
                    float dx = 0f;
                    if (cx < r) dx = r - cx;
                    else if (cx > w - r) dx = cx - (w - r);
                    if (dx == 0f && dy == 0f) continue;
                    float dist = (float) Math.sqrt(dx * dx + dy * dy);
                    float cov = r + 0.5f - dist;
                    if (cov <= 0f) {
                        px[y * w + x] = 0;
                    } else if (cov < 1f) {
                        int a = px[y * w + x] >>> 24;
                        px[y * w + x] = (((int) (a * cov)) << 24) | (px[y * w + x] & 0x00FFFFFF);
                    }
                }
            }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "roundCorners fail: " + t);
            return src;
        }
    }

    /** 模式2：压成黑色剪影（透明度保留） */
    private static Bitmap toSilhouette(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) {
            int a = px[i] >>> 24;
            px[i] = (a << 24) | 0x00FFFFFF;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    // --------------------------------------------------------------- 像素分析
    static class Stats {
        int opaque;
        float fillRatio;
        float colorRatio;
    }

    private static Stats analyze(Drawable d, Context ctx) {
        Stats st = new Stats();
        final int S = 64;
        try {
            Bitmap bmp = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Drawable copy = d;
            try {
                if (d.getConstantState() != null) {
                    copy = d.getConstantState().newDrawable(ctx.getResources()).mutate();
                }
            } catch (Throwable ignored) {
            }
            copy.setBounds(0, 0, S, S);
            copy.draw(c);

            int[] px = new int[S * S];
            bmp.getPixels(px, 0, S, 0, 0, S, S);
            int minX = S, minY = S, maxX = -1, maxY = -1, colored = 0, opaque = 0;
            for (int y = 0; y < S; y++) {
                for (int x = 0; x < S; x++) {
                    int argb = px[y * S + x];
                    int a = argb >>> 24;
                    if (a <= 40) continue;
                    opaque++;
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                    int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                    int mx = Math.max(r, Math.max(g, b));
                    int mn = Math.min(r, Math.min(g, b));
                    if (mx - mn > 18) colored++;
                }
            }
            st.opaque = opaque;
            int bw = Math.max(1, maxX - minX + 1), bh = Math.max(1, maxY - minY + 1);
            st.fillRatio = opaque / (float) (bw * bh);
            st.colorRatio = opaque == 0 ? 0 : colored / (float) opaque;
        } catch (Throwable t) {
            st.opaque = 0;
            st.fillRatio = 0;
            st.colorRatio = 0;
        }
        return st;
    }

    // ------------------------------------------------------------------ 统计

    static final String DIR_MEDIA = "/sdcard/Android/media/io.github.naticon";
    static final String STATS_MEDIA = DIR_MEDIA + "/stats.json";
    static final String STATS_SYS = "/data/system/naticon/stats.json";
    static final String RESET_MEDIA = DIR_MEDIA + "/reset";
    static final String MODE_MEDIA = DIR_MEDIA + "/mode";

    static final java.util.ArrayList<Object[]> recentList = new java.util.ArrayList<>();

    /** 同一图标 10 分钟内只统计一次，避免刷新重复计数 */
    private static void record(String pkg, boolean replaced, String key) {
        long now = System.currentTimeMillis();
        Long last = counted.get(key);
        if (last != null && now - last < 600_000L) return;
        counted.put(key, now);
        if (counted.size() > 300) counted.clear();

        statTotal++;
        if (replaced) statReplaced++;
        else statKept++;

        recentList.add(0, new Object[]{pkg, replaced, now});
        while (recentList.size() > 20) recentList.remove(recentList.size() - 1);

        if (debug) {
            XposedBridge.log(TAG + "record " + pkg + " replaced=" + replaced + " mode=" + mode
                    + " => K" + statKept + " R" + statReplaced + " T" + statTotal);
        }
        flushStats();
    }

    private static void flushStats() {
        if (handleResetRequest()) return;
        String json = buildJson();
        writeFile(STATS_SYS, json);
        writeFile(STATS_MEDIA, json);
    }

    /** APP 点“清零”时只写一个标记文件，模块看到后把计数归零（无需 root） */
    private static boolean handleResetRequest() {
        try {
            java.io.File f = new java.io.File(RESET_MEDIA);
            if (!f.exists()) return false;
            statKept = 0;
            statReplaced = 0;
            statTotal = 0;
            recentList.clear();
            counted.clear();
            f.delete();
            writeFile(STATS_SYS, buildJson());
            writeFile(STATS_MEDIA, buildJson());
            if (debug) XposedBridge.log(TAG + "stats reset");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String buildJson() {
        StringBuilder sb = new StringBuilder(768);
        sb.append("{\"kept\":").append(statKept)
          .append(",\"replaced\":").append(statReplaced)
          .append(",\"total\":").append(statTotal)
          .append(",\"ts\":").append(System.currentTimeMillis())
          .append(",\"recent\":[");
        for (int i = 0; i < recentList.size(); i++) {
            Object[] r = recentList.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"pkg\":\"").append(r[0]).append("\",\"r\":")
              .append(((Boolean) r[1]) ? 1 : 0).append(",\"t\":").append(r[2]).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    /** SystemUI 重启后恢复统计 */
    private static void restoreStats() {
        try {
            String s = readFile(STATS_SYS);
            if (s == null || s.isEmpty()) s = readFile(STATS_MEDIA);
            if (s == null || s.isEmpty()) return;
            org.json.JSONObject o = new org.json.JSONObject(s);
            statKept = o.optInt("kept", 0);
            statReplaced = o.optInt("replaced", 0);
            statTotal = o.optInt("total", 0);
            org.json.JSONArray arr = o.optJSONArray("recent");
            recentList.clear();
            if (arr != null) {
                for (int i = 0; i < arr.length() && i < 20; i++) {
                    org.json.JSONObject it = arr.optJSONObject(i);
                    if (it == null) continue;
                    recentList.add(new Object[]{it.optString("pkg"), it.optInt("r", 0) == 1,
                            it.optLong("t", 0)});
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists() || !f.canRead()) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[2048];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            fis.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeFile(String path, String content) {
        try {
            java.io.File f = new java.io.File(path);
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            try {
                f.setReadable(true, false);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 配置

    private static void readConfig(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastCfgRead < 2000) return;
        lastCfgRead = now;
        mode = getPropInt("persist.naticon.mode", 1);
        String fm = readFile(MODE_MEDIA);
        if (fm != null && !fm.trim().isEmpty()) {
            try {
                mode = Integer.parseInt(fm.trim());
            } catch (Throwable ignored) {
            }
        }
        debug = getPropInt("persist.naticon.debug", 0) == 1;
        fillThreshold = getPropInt("persist.naticon.fill", 86);
        force = getPropInt("persist.naticon.force", 0) == 1;
        blockList = getProp("persist.naticon.block", "");
    }

    private static String getProp(String key, String def) {
        try {
            Method m = Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class, String.class);
            String v = (String) m.invoke(null, key, def);
            return v == null ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    private static int getPropInt(String key, int def) {
        try {
            return Integer.parseInt(getProp(key, String.valueOf(def)).trim());
        } catch (Throwable t) {
            return def;
        }
    }
}
