package io.github.naticon;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 扫描手机上已安装的应用，给出「图标适配情况」。
 *
 * 判定来源三种，优先级从高到低：
 *   1. 实测 —— 模块在状态栏真的处理过这个 App，结论写进 apps.json（最可信）
 *   2. 预估 —— 读该 App 里的通知图标资源（ic_notification 之类）现场跑一遍判定
 *   3. 待检测 —— 找不到通知图标资源，等它在状态栏发一次通知就会自动落定
 */
public final class AppStatus {

    public static final int MEASURED = 0;
    public static final int PREDICTED = 1;
    public static final int UNKNOWN = 2;

    public static final String APPS_MEDIA = "/sdcard/Android/media/io.github.naticon/apps.json";
    public static final String APPS_SYS = "/data/system/naticon/apps.json";

    /** 常见通知小图标资源名，按可信度从高到低 */
    private static final String[] NOTIF_NAMES = {
            "ic_notification", "ic_stat_notify", "ic_stat_notification", "ic_notify",
            "notification_icon", "ic_notification_icon", "ic_stat_icon", "ic_stat",
            "stat_notify", "ic_push_notification", "notification_small", "ic_small_icon",
            "ic_small", "ic_status_bar", "ic_statusbar"
    };

    private AppStatus() {
    }

    public interface Progress {
        void onProgress(int done, int total);
    }

    public static final class Item {
        public String pkg;
        public String label;
        public boolean bad;        // true = 未适配（状态栏会出现白块，已被模块替换）
        public int source;
        public long ts;
        public String detail = "";
        public Bitmap icon;
    }

    // ------------------------------------------------------------ 读取实测结果

    /** 解析模块落盘的 apps.json → pkg -> {verdict(1 适配 / 0 未适配), 时间戳} */
    public static Map<String, long[]> parseMeasured(String json) {
        return parseMeasured(json, null);
    }

    public static Map<String, long[]> parseMeasured(String json, Map<String, String> detailOut) {
        Map<String, long[]> out = new LinkedHashMap<>();
        if (json == null) return out;
        String s = json.trim();
        if (!s.startsWith("{")) return out;
        try {
            JSONObject o = new JSONObject(s);
            JSONArray arr = o.optJSONArray("apps");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String pkg = it.optString("pkg", "");
                if (pkg.isEmpty()) continue;
                out.put(pkg, new long[]{it.optInt("v", 1), it.optLong("t", 0)});
                if (detailOut != null) {
                    String d = it.optString("d", "");
                    if (!d.isEmpty()) detailOut.put(pkg, d);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 解析 stats.json 的 recent 数组：只能看到最近 20 条，但能马上补上历史结论 */
    public static Map<String, long[]> parseRecent(String json) {
        Map<String, long[]> out = new LinkedHashMap<>();
        if (json == null) return out;
        String s = json.trim();
        if (!s.startsWith("{")) return out;
        try {
            JSONObject o = new JSONObject(s);
            JSONArray arr = o.optJSONArray("recent");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String pkg = it.optString("pkg", "");
                if (pkg.isEmpty()) continue;
                boolean applied = it.optInt("r", 0) == 1;
                long t = it.optLong("t", 0);
                long[] prev = out.get(pkg);
                if (prev == null || prev[1] <= t) {
                    out.put(pkg, new long[]{applied ? 0 : 1, t});
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    // ------------------------------------------------------------------ 扫描

    public static List<Item> scan(Context ctx, Map<String, long[]> measured,
                                  Map<String, String> detail, Progress p) {
        PackageManager pm = ctx.getPackageManager();
        List<Item> list = new ArrayList<>();

        List<ResolveInfo> ris = null;
        try {
            Intent it = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            ris = pm.queryIntentActivities(it, 0);
        } catch (Throwable ignored) {
        }

        // 包名去重（一个 App 可能有多个桌面入口）
        LinkedHashMap<String, String> apps = new LinkedHashMap<>();
        if (ris != null) {
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.isEmpty()) continue;
                if (pkg.equals(ctx.getPackageName())) continue;
                if (apps.containsKey(pkg)) continue;
                String label = null;
                try {
                    CharSequence cs = ri.loadLabel(pm);
                    if (cs != null) label = cs.toString().trim();
                } catch (Throwable ignored) {
                }
                apps.put(pkg, (label == null || label.isEmpty()) ? pkg : label);
            }
        }

        int total = apps.size(), done = 0;
        for (Map.Entry<String, String> e : apps.entrySet()) {
            String pkg = e.getKey();
            Item it = new Item();
            it.pkg = pkg;
            it.label = e.getValue();

            long[] m = measured.get(pkg);
            if (m != null) {
                it.bad = m[0] == 0;
                it.source = MEASURED;
                it.ts = m[1];
                String d = detail == null ? null : detail.get(pkg);
                it.detail = d != null ? d
                        : (it.bad ? "实测：状态栏会出现白块" : "实测：状态栏显示正常");
            } else {
                IconJudge.Result r = probeNotificationIcon(pm, pkg);
                if (r != null) {
                    it.bad = r.bad;
                    it.source = PREDICTED;
                    it.detail = "预估：" + r.detail();
                } else {
                    it.bad = false;
                    it.source = UNKNOWN;
                    it.detail = "还没有在状态栏出现过通知，暂无法判定";
                }
            }
            it.icon = loadIcon(pm, pkg, it.bad);
            list.add(it);

            done++;
            if (p != null && (done % 8 == 0 || done == total)) p.onProgress(done, total);
        }

        sort(list);
        return list;
    }

    /** 分组：未适配 → 待检测 → 已适配，组内按名称排序 */
    private static void sort(List<Item> list) {
        final Collator col = Collator.getInstance(Locale.CHINA);
        Collections.sort(list, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                int ga = group(a), gb = group(b);
                if (ga != gb) return ga - gb;
                return col.compare(a.label, b.label);
            }
        });
    }

    private static int group(Item it) {
        if (it.source == UNKNOWN) return 1;
        return it.bad ? 0 : 2;
    }

    // ---------------------------------------------------------------- 图标资源

    private static IconJudge.Result probeNotificationIcon(PackageManager pm, String pkg) {
        try {
            Resources r = pm.getResourcesForApplication(pkg);
            for (String name : NOTIF_NAMES) {
                int id;
                try {
                    id = r.getIdentifier(name, "drawable", pkg);
                } catch (Throwable t) {
                    id = 0;
                }
                if (id == 0) continue;
                Drawable d;
                try {
                    d = r.getDrawable(id, null);
                } catch (Throwable t) {
                    continue;
                }
                IconJudge.Result res = IconJudge.analyzeDrawable(d, r, IconJudge.FILL_DEFAULT);
                if (res.opaque == 0) continue;   // 画不出来就换下一个名字
                return res;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bitmap loadIcon(PackageManager pm, String pkg, boolean gray) {
        Drawable d = null;
        try {
            d = pm.getApplicationIcon(pkg);
        } catch (Throwable ignored) {
        }
        if (d == null) return null;
        Bitmap b = drawTo(d, 48);
        if (b == null) return null;
        return gray ? toGray(b) : b;
    }

    private static Bitmap drawTo(Drawable d, int size) {
        try {
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Drawable copy = d;
            try {
                if (d.getConstantState() != null) copy = d.getConstantState().newDrawable().mutate();
            } catch (Throwable ignored) {
            }
            int iw = copy.getIntrinsicWidth(), ih = copy.getIntrinsicHeight();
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

    /** 黑白化：保留透明度，只去色 */
    private static Bitmap toGray(Bitmap src) {
        try {
            int w = src.getWidth(), h = src.getHeight();
            int[] px = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            for (int i = 0; i < px.length; i++) {
                int a = px[i] >>> 24;
                if (a == 0) continue;
                int r = (px[i] >> 16) & 0xFF, g = (px[i] >> 8) & 0xFF, b = px[i] & 0xFF;
                int l = (int) (0.299f * r + 0.587f * g + 0.114f * b);
                px[i] = (a << 24) | (l << 16) | (l << 8) | l;
            }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable t) {
            return src;
        }
    }
}
