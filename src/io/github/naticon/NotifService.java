package io.github.naticon;

import android.app.Notification;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.File;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通知监听：直接读「每条通知真正带的小图标」并跑一遍判定。
 *
 * 这是最准的口径 —— 模块在状态栏看到的正是这张图，白块与否在这里就能定论，
 * 不需要等 SystemUI 渲染、也不需要 root。用户授予一次「通知使用权」即可。
 *
 * 结果放在静态表里给 MainActivity 取用；判定口径与 hook 完全一致（同一个 IconJudge）。
 */
public class NotifService extends NotificationListenerService {

    /** pkg -> {1 已适配 / 0 未适配, 时间戳} */
    static final Map<String, long[]> LIVE = new LinkedHashMap<>();
    static final Map<String, String> DETAIL = new LinkedHashMap<>();

    /** 判定结果落盘，进程被杀也不丢（下次打开 APP 仍能看到结论） */
    static final String PROBE_MEDIA = "/sdcard/Android/media/io.github.naticon/probe.json";

    /** App 界面刷新回调（主线程执行） */
    static volatile Runnable onUpdate;

    @Override
    public void onCreate() {
        super.onCreate();
        loadSaved();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        // 服务被回收时把攒着的结论落盘，别丢
        if (savePending || savePendingCount > 0) saveNow();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        scanAll();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn != null) analyze(this, sbn.getPackageName(), sbn.getNotification());
        notifyChanged();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        // 保留历史结论，移除通知不清空
    }

    /** 重新扫描当前所有活跃通知 */
    void scanAll() {
        try {
            StatusBarNotification[] arr = getActiveNotifications();
            if (arr != null) {
                for (StatusBarNotification s : arr) {
                    if (s != null) analyze(this, s.getPackageName(), s.getNotification());
                }
            }
        } catch (Throwable ignored) {
        }
        notifyChanged();
    }

    /** 把上次落盘的结论读回内存 */
    private static void loadSaved() {
        try {
            File f = new File(PROBE_MEDIA);
            if (!f.exists() || !f.canRead()) return;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            fis.close();
            String json = new String(bos.toByteArray(), "UTF-8");
            java.util.Map<String, String> detail = new LinkedHashMap<>();
            java.util.Map<String, long[]> m = AppStatus.parseMeasured(json, detail);
            synchronized (LIVE) {
                LIVE.putAll(m);
                DETAIL.putAll(detail);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- 批量落盘：与 SystemUI 侧同一套前后边沿限流策略 ----
    static final long SAVE_DELAY_MS = 30_000L;
    static final int SAVE_MAX_PENDING = 8;
    static Handler saveHandler;
    static boolean savePending;
    static int savePendingCount;
    static long lastSave;

    static final Runnable saveTask = new Runnable() {
        @Override public void run() {
            saveNow();
        }
    };

    private static void scheduleSave() {
        long now = System.currentTimeMillis();
        savePendingCount++;
        if (saveHandler == null) {
            try {
                saveHandler = new Handler(Looper.getMainLooper());
            } catch (Throwable t) {
                saveHandler = null;
            }
        }
        if (saveHandler == null || savePendingCount >= SAVE_MAX_PENDING) {
            saveNow();
            return;
        }
        long since = now - lastSave;
        if (!savePending && since >= SAVE_DELAY_MS) {
            saveNow();
            return;
        }
        if (!savePending) {
            savePending = true;
            try {
                saveHandler.postDelayed(saveTask, Math.max(1000L, SAVE_DELAY_MS - since));
            } catch (Throwable t) {
                savePending = false;
                saveNow();
            }
        }
    }

    static void saveNow() {
        savePending = false;
        savePendingCount = 0;
        lastSave = System.currentTimeMillis();
        try {
            if (saveHandler != null) saveHandler.removeCallbacks(saveTask);
        } catch (Throwable ignored) {
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ts\":").append(System.currentTimeMillis()).append(",\"apps\":[");
        boolean first = true;
        synchronized (LIVE) {
            for (Map.Entry<String, long[]> e : LIVE.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                String d = DETAIL.get(e.getKey());
                sb.append("{\"pkg\":\"").append(e.getKey()).append("\",\"v\":").append(e.getValue()[0])
                  .append(",\"t\":").append(e.getValue()[1]);
                if (d != null) sb.append(",\"d\":\"").append(d.replace("\"", "")).append('"');
                sb.append('}');
            }
        }
        sb.append("]}");
        try {
            File f = new File(PROBE_MEDIA);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Throwable ignored) {
        }
    }

    static void analyze(Context ctx, String pkg, Notification n) {
        if (ctx == null || pkg == null || n == null) return;
        if (pkg.equals(ctx.getPackageName()) || "android".equals(pkg)) return;
        Icon ic;
        try {
            ic = n.getSmallIcon();
        } catch (Throwable t) {
            return;
        }
        if (ic == null) return;
        Drawable d;
        try {
            d = ic.loadDrawable(ctx);
        } catch (Throwable t) {
            return;
        }
        if (d == null) return;
        IconJudge.Result r = IconJudge.analyzeDrawable(d, ctx.getResources(), IconJudge.FILL_DEFAULT);
        synchronized (LIVE) {
            LIVE.put(pkg, new long[]{r.bad ? 0 : 1, System.currentTimeMillis()});
            DETAIL.put(pkg, "通知实测：" + r.detail());
        }
        scheduleSave();
    }

    private static void notifyChanged() {
        final Runnable r = onUpdate;
        if (r == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
