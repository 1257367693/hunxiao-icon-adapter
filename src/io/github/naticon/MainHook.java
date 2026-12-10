package io.github.naticon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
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
    static String dumpPkg = "";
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

    // ---- 批量落盘：攒 FLUSH_DELAY_MS 再写，避免每来一个图标就写 4 个文件 ----
    static final long FLUSH_DELAY_MS = 30_000L;
    /** 一次攒够这么多条就提前写，防止长突发丢太多 */
    static final int FLUSH_MAX_PENDING = 8;
    static Handler flushHandler;
    static boolean flushPending;
    static int pendingCount;
    static long lastFlush;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!SYSTEMUI.equals(lp.packageName)) return;
        readConfig(true);
        restoreStats();
        restoreAppVerdicts();
        initFlusher();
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
            // 统计与「应用适配情况」都依赖同一套判定，这里统一用 IconJudge
            IconJudge.Result st = IconJudge.analyzeDrawable(original,
                    view.getContext().getResources(), fillThreshold);
            boolean byColor = st.colorRatio > IconJudge.COLOR_RATIO;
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
        record(pkg, applied, bad, key);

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
        replacement.clearColorFilter();
        if (debug) verifyApplied(view, pkg);
    }

    static final HashSet<String> verified = new HashSet<>();

    /** 事后校验：系统最终挂在这个 View 上的到底是不是我们给的 Drawable */
    private static void verifyApplied(View view, String pkg) {
        final View v = view;
        try {
            v.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        Drawable d = ((ImageView) v).getDrawable();
                        boolean ours = d instanceof FixedBitmapDrawable;
                        String cls = d == null ? "null" : d.getClass().getName();
                        String key = pkg + "|" + cls;
                        if (verified.add(key)) {
                            XposedBridge.log(TAG + "verify " + (ours ? "ok " : "MISSED ") + pkg
                                    + " drawable=" + cls);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, 300);
        } catch (Throwable ignored) {
        }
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
                bmp = renderBestIcon(ctx, pkg, 96);
                if (bmp == null) {
                    if (debug) XposedBridge.log(TAG + "no usable app icon for " + pkg);
                    return null;
                }
                // 剪影模式只对"背景透明"的线条图标有意义；
                // 满幅彩色图标压成剪影等于整块白色 —— 那正是状态栏白方块的成因，
                // 所以这里判定为"不适合剪影"就保持彩色，绝不画白块。
                if (mode == 2 && glyphLike(bmp)) {
                    bmp = toSilhouette(bmp);
                } else if (mode == 2) {
                    if (debug) XposedBridge.log(TAG + "silhouette skipped (full-bleed) " + pkg);
                }
                if (debug) {
                    XposedBridge.log(TAG + "icon built " + pkg + " " + bmp.getWidth() + "x" + bmp.getHeight()
                            + " alpha(center)=" + (bmp.getPixel(bmp.getWidth() / 2, bmp.getHeight() / 2) >>> 24)
                            + " alpha(2,2)=" + (bmp.getPixel(2, 2) >>> 24));
                }
                appIconCache.put(pkg, bmp);
                maybeDump(pkg, bmp);
            }
            return new FixedBitmapDrawable(bmp);
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "build icon fail " + pkg + ": " + t);
            return null;
        }
    }

    /**
     * 依次尝试多种取图方式，并且**校验画出来的结果**：
     * 空白（全透明）或"整块纯色"（说明只画出了底板/遮罩，图标内容其实丢了）都不接受，
     * 换下一种方式继续试。这样绝不把一个失败的结果画到状态栏上变成新的方块。
     *
     *   1. PackageManager.getApplicationIcon（启动器用的同一份图标）
     *   2. 该包自己的 Resources 解 drawable（绕开会话级缓存与主题差异）
     *   3. 直接读 APK 里的图标文件（最原始）
     */
    private static Bitmap renderBestIcon(Context ctx, String pkg, int size) {
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        android.content.pm.ApplicationInfo ai = null;
        try {
            ai = pm.getApplicationInfo(pkg, 0);
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "getApplicationInfo fail " + pkg + ": " + t);
            return null;
        }

        // 1)
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            Bitmap b = fit(ctx, d, size);
            if (valid(b, size)) return roundCorners(b, size);
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "src1 fail " + pkg + ": " + t);
        }

        // 2)
        if (ai.icon != 0) {
            try {
                android.content.res.Resources r = pm.getResourcesForApplication(ai);
                Drawable d = r.getDrawable(ai.icon, null);
                Bitmap b = fit(ctx, d, size);
                if (valid(b, size)) return roundCorners(b, size);
            } catch (Throwable t) {
                if (debug) XposedBridge.log(TAG + "src2 fail " + pkg + ": " + t);
            }
        }

        // 3)
        try {
            Bitmap raw = decodeIconFromApk(ctx, ai);
            Bitmap b = fit(ctx, new BitmapDrawable(ctx.getResources(), raw), size);
            if (valid(b, size)) return roundCorners(b, size);
        } catch (Throwable t) {
            if (debug) XposedBridge.log(TAG + "src3 fail " + pkg + ": " + t);
        }
        return null;
    }

    /** 结果校验：有内容（中心可见）且不是"整块单一颜色" */
    private static boolean valid(Bitmap b, int size) {
        if (b == null) return false;
        if ((b.getPixel(size / 2, size / 2) >>> 24) <= 40) return false;
        try {
            int[] px = new int[size * size];
            b.getPixels(px, 0, size, 0, 0, size, size);
            int first = 0, same = 0, opaque = 0;
            for (int argb : px) {
                if ((argb >>> 24) <= 40) continue;
                if (opaque == 0) first = argb;
                opaque++;
                if (argb == first) same++;
            }
            if (opaque == 0) return false;
            // 超过 97% 的像素完全同色 → 大概率只剩底板，别用
            return same / (float) opaque <= 0.97f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 等比缩放并居中绘制到正方形画布（不拉伸，留透明边） */
    private static Bitmap fit(Context ctx, Drawable d, int size) {
        if (d == null) return null;
        try {
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(0x00000000);
            Drawable copy = d;
            try {
                if (d.getConstantState() != null) {
                    copy = d.getConstantState().newDrawable(ctx.getResources()).mutate();
                }
            } catch (Throwable ignored) {
            }
            int iw = copy.getIntrinsicWidth();
            int ih = copy.getIntrinsicHeight();
            if (iw > 0 && ih > 0) {
                float k = Math.min(size / (float) iw, size / (float) ih);
                int w = Math.max(1, Math.round(iw * k));
                int h = Math.max(1, Math.round(ih * k));
                int l = (size - w) / 2, t = (size - h) / 2;
                copy.setBounds(l, t, l + w, t + h);
            } else {
                copy.setBounds(0, 0, size, size);
            }
            copy.draw(c);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 最后一招：直接把图标资源当文件流解出位图（自适应图标是 XML 时会失败，属正常） */
    private static Bitmap decodeIconFromApk(Context ctx, android.content.pm.ApplicationInfo ai) {
        try {
            android.content.res.Resources r = ctx.getPackageManager().getResourcesForApplication(ai);
            java.io.InputStream in = r.openRawResource(ai.icon);
            Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
            in.close();
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 是否像"线条/剪影"图标：不透明像素占画布比例较低（背景大片透明） */
    private static boolean glyphLike(Bitmap b) {
        try {
            int w = b.getWidth(), h = b.getHeight();
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            int opaque = 0;
            for (int argb : px) {
                if ((argb >>> 24) > 40) opaque++;
            }
            return opaque / (float) (w * h) < 0.60f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 调试用：把最终使用的位图落盘，便于肉眼确认"到底画了什么" */
    private static void maybeDump(String pkg, Bitmap bmp) {
        String want = dumpPkg;
        if (want == null || want.isEmpty()) return;
        if (!"1".equals(want) && !want.equals(pkg)) return;
        try {
            String safe = pkg.replace('.', '_');
            java.io.File f = new java.io.File(DIR_MEDIA + "/dump_" + safe + ".png");
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            fos.close();
            f.setReadable(true, false);
            XposedBridge.log(TAG + "dump " + f.getAbsolutePath());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "dump fail: " + t);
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
    // 判定算法已抽到 IconJudge（APK 界面与状态栏共用同一份，避免两边结论打架）

    // ------------------------------------------------------------------ 统计

    static final String DIR_MEDIA = "/sdcard/Android/media/io.github.naticon";
    static final String STATS_MEDIA = DIR_MEDIA + "/stats.json";
    static final String STATS_SYS = "/data/system/naticon/stats.json";
    static final String RESET_MEDIA = DIR_MEDIA + "/reset";
    static final String MODE_MEDIA = DIR_MEDIA + "/mode";
    /** 应用级判定结果，给 APP 的「应用适配情况」用 */
    static final String APPS_SYS = "/data/system/naticon/apps.json";
    static final String APPS_MEDIA = DIR_MEDIA + "/apps.json";
    /** pkg -> {1 已适配(keep) / 0 未适配(replace), 时间戳} */
    static final java.util.LinkedHashMap<String, long[]> appVerdicts = new java.util.LinkedHashMap<>();

    static final java.util.ArrayList<Object[]> recentList = new java.util.ArrayList<>();

    /** 同一图标 10 分钟内只统计一次，避免刷新重复计数 */
    private static void record(String pkg, boolean replaced, boolean bad, String key) {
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

        // 记下这个 App 的真实结论：bad（未适配）→ 0，keep → 1
        appVerdicts.put(pkg, new long[]{bad ? 0 : 1, now});
        if (appVerdicts.size() > 300) {
            java.util.Iterator<String> it = appVerdicts.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }

        if (debug) {
            XposedBridge.log(TAG + "record " + pkg + " replaced=" + replaced + " bad=" + bad
                    + " mode=" + mode + " => K" + statKept + " R" + statReplaced + " T" + statTotal);
        }
        scheduleFlush();
    }

    /** 挂上落盘用的 Handler（SystemUI 主线程），必须在 restoreStats 之后调用 */
    static void initFlusher() {
        try {
            flushHandler = new Handler(Looper.getMainLooper());
        } catch (Throwable t) {
            flushHandler = null;
        }
    }

    static final Runnable flushTask = new Runnable() {
        @Override public void run() {
            flushStatsNow();
        }
    };

    /**
     * 前后边沿限流：
     * - 距上次落盘已超过一个窗口 → 立刻写（保证数据尽快可见）
     * - 窗口内再有变化 → 合并成一次，窗口结束时统一写
     * - 累计超过 FLUSH_MAX_PENDING 条 → 提前写
     */
    private static void scheduleFlush() {
        long now = System.currentTimeMillis();
        pendingCount++;

        // 清零请求要立刻生效，不能让用户等一个窗口
        if (new java.io.File(RESET_MEDIA).exists()) {
            flushStatsNow();
            return;
        }

        if (flushPending && pendingCount >= FLUSH_MAX_PENDING) {
            flushStatsNow();
            return;
        }

        long since = now - lastFlush;
        if (!flushPending && since >= FLUSH_DELAY_MS) {
            flushStatsNow();
            return;
        }

        if (flushHandler == null) {
            flushStatsNow();
            return;
        }
        if (!flushPending) {
            flushPending = true;
            long delay = Math.max(1000L, FLUSH_DELAY_MS - since);
            try {
                flushHandler.postDelayed(flushTask, delay);
            } catch (Throwable t) {
                flushPending = false;
                flushStatsNow();
            }
        }
    }

    /** 真正写盘：4 个文件一次写完 */
    static void flushStatsNow() {
        flushPending = false;
        pendingCount = 0;
        lastFlush = System.currentTimeMillis();
        try {
            if (flushHandler != null) flushHandler.removeCallbacks(flushTask);
        } catch (Throwable ignored) {
        }
        if (handleResetRequest()) return;
        String json = buildJson();
        writeFile(STATS_SYS, json);
        writeFile(STATS_MEDIA, json);
        writeApps();
        if (debug) XposedBridge.log(TAG + "flush stats K" + statKept + " R" + statReplaced + " T" + statTotal);
    }

    private static void writeApps() {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ts\":").append(System.currentTimeMillis()).append(",\"apps\":[");
        boolean first = true;
        for (java.util.Map.Entry<String, long[]> e : appVerdicts.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"pkg\":\"").append(e.getKey()).append("\",\"v\":")
              .append(e.getValue()[0]).append(",\"t\":").append(e.getValue()[1]).append('}');
        }
        sb.append("]}");
        String json = sb.toString();
        writeFile(APPS_SYS, json);
        writeFile(APPS_MEDIA, json);
    }

    private static void restoreAppVerdicts() {
        try {
            String s = readFile(APPS_SYS);
            if (s == null || s.isEmpty()) s = readFile(APPS_MEDIA);
            if (s == null || s.isEmpty()) return;
            org.json.JSONObject o = new org.json.JSONObject(s);
            org.json.JSONArray arr = o.optJSONArray("apps");
            if (arr == null) return;
            appVerdicts.clear();
            for (int i = 0; i < arr.length() && i < 300; i++) {
                org.json.JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String pkg = it.optString("pkg", "");
                if (pkg.isEmpty()) continue;
                appVerdicts.put(pkg, new long[]{it.optInt("v", 1), it.optLong("t", 0)});
            }
        } catch (Throwable ignored) {
        }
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
          .append(",\"mode\":").append(mode)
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
        dumpPkg = getProp("persist.naticon.dump", "");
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
