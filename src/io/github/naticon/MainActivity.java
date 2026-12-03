package io.github.naticon;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 昏与晓 · 图标适配 —— 主界面（Material You 动态取色）
 */
public class MainActivity extends Activity {

    private static final String CH = "naticon_selftest";
    private static final String DIR_MEDIA = "/sdcard/Android/media/io.github.naticon";
    private static final String STATS_MEDIA = DIR_MEDIA + "/stats.json";
    private static final String STATS_SYS = "/data/system/naticon/stats.json";
    private static final String RESET_MEDIA = DIR_MEDIA + "/reset";
    private static final String MODE_MEDIA = DIR_MEDIA + "/mode";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statKept, statReplaced, statTotal;
    private TextView modeOff, modeColor, modeMono;
    private LinearLayout recentList;
    private TextView recentEmpty;

    private int mode = 1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statKept = findViewById(R.id.stat_kept);
        statReplaced = findViewById(R.id.stat_replaced);
        statTotal = findViewById(R.id.stat_total);
        modeOff = findViewById(R.id.mode_off);
        modeColor = findViewById(R.id.mode_color);
        modeMono = findViewById(R.id.mode_mono);
        recentList = findViewById(R.id.recent_list);
        recentEmpty = findViewById(R.id.recent_empty);

        setupLogo();
        setupModeButtons();
        setupActions();
        showVersion();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ------------------------------------------------------------------ 外观

    private void setupLogo() {
        ImageView logo = findViewById(R.id.logo);
        logo.setClipToOutline(true);
        logo.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
    }

    private void setupModeButtons() {
        modeOff.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyMode(0); }
        });
        modeColor.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyMode(1); }
        });
        modeMono.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyMode(2); }
        });
    }

    private void renderMode() {
        styleModeButton(modeOff, mode == 0);
        styleModeButton(modeColor, mode == 1);
        styleModeButton(modeMono, mode == 2);
    }

    private void styleModeButton(TextView v, boolean active) {
        v.setBackgroundResource(active ? R.drawable.bg_btn_filled : R.drawable.bg_btn_outline);
        v.setTextColor(getColor(active ? R.color.md_on_primary : R.color.md_on_surface_variant));
    }

    private void showVersion() {
        TextView tv = findViewById(R.id.tv_version);
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            tv.setText("v" + v + " · 模块名：昏与晓-图标适配");
        } catch (Throwable t) {
            tv.setText("v1.1.0");
        }
    }

    // ------------------------------------------------------------------ 交互

    private void setupActions() {
        findViewById(R.id.btn_refresh).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                refresh();
                toast("已刷新");
            }
        });
        findViewById(R.id.btn_reset).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                writeFile(RESET_MEDIA, String.valueOf(System.currentTimeMillis()));
                toast("已请求清零，稍等片刻下拉刷新");
                ui.postDelayed(new Runnable() {
                    @Override public void run() {
                        refresh();
                    }
                }, 1200);
            }
        });

        findViewById(R.id.test_color).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { postTest(1); }
        });
        findViewById(R.id.test_mono).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { postTest(2); }
        });
        findViewById(R.id.test_res).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { postTest(3); }
        });
        findViewById(R.id.test_clear).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                NotificationManager nm = getSystemService(NotificationManager.class);
                for (int id : new int[]{9001, 9002, 9003}) nm.cancel(id);
                toast("已清除测试通知");
            }
        });
    }

    private void applyMode(int m) {
        // 写配置文件：模块侧下一次读取即生效，无需 root
        writeFile(MODE_MEDIA, String.valueOf(m));
        mode = m;
        renderMode();
        if (m == 0) setPropQuiet("persist.naticon.mode", "0");
        else setPropQuiet("persist.naticon.mode", String.valueOf(m));

        // 有 root 就顺手重启系统界面，马上看到效果
        String out = exec("su", "-c", "killall com.android.systemui");
        boolean rooted = out != null && !out.toLowerCase(Locale.ROOT).contains("denied");
        toast(m == 0 ? "已关闭" + (rooted ? "，状态栏已刷新" : "，下一次图标刷新后生效")
                : m == 1 ? "彩色桌面图标" + (rooted ? "，已生效" : "，下一次图标刷新后生效")
                : "单色剪影" + (rooted ? "，已生效" : "，下一次图标刷新后生效"));
    }

    // ------------------------------------------------------------------ 统计

    private void refresh() {
        new Thread(new Runnable() {
            @Override public void run() {
                final Stats st = loadStats();
                int m = st.mode;
                ui.post(new Runnable() {
                    @Override public void run() {
                        statKept.setText(String.valueOf(st.kept));
                        statReplaced.setText(String.valueOf(st.replaced));
                        statTotal.setText(String.valueOf(st.total));
                        mode = m;
                        renderMode();
                        renderRecent(st.recent);
                    }
                });
            }
        }).start();
    }

    private static class Stats {
        int kept, replaced, total, mode = 1;
        List<String[]> recent = new ArrayList<>();
    }

    private Stats loadStats() {
        Stats st = new Stats();
        String content = readFile(STATS_MEDIA);
        if (content == null || content.isEmpty()) {
            content = exec("su", "-c", "cat " + STATS_SYS);
        }
        st.mode = readMode();

        if (content != null && content.trim().startsWith("{")) {
            try {
                JSONObject o = new JSONObject(content);
                st.kept = o.optInt("kept", 0);
                st.replaced = o.optInt("replaced", 0);
                st.total = o.optInt("total", 0);
                JSONArray arr = o.optJSONArray("recent");
                if (arr != null) {
                    for (int i = 0; i < arr.length() && i < 20; i++) {
                        JSONObject it = arr.optJSONObject(i);
                        if (it == null) continue;
                        st.recent.add(new String[]{
                                it.optString("pkg"),
                                it.optInt("r", 0) == 1 ? "R" : "K",
                                String.valueOf(it.optLong("t", 0))
                        });
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return st;
    }

    private int readMode() {
        String s = readFile(MODE_MEDIA);
        if (s != null && !s.trim().isEmpty()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (Throwable ignored) {
            }
        }
        String p = exec("getprop", "persist.naticon.mode");
        try {
            return Integer.parseInt(p.trim());
        } catch (Throwable t) {
            return 1;
        }
    }

    private void renderRecent(List<String[]> recs) {
        recentList.removeAllViews();
        if (recs.isEmpty()) {
            recentEmpty.setVisibility(View.VISIBLE);
            return;
        }
        recentEmpty.setVisibility(View.GONE);
        LayoutInflater inf = LayoutInflater.from(this);
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        PackageManager pm = getPackageManager();

        for (String[] r : recs) {
            View row = inf.inflate(R.layout.item_recent, recentList, false);
            ImageView icon = row.findViewById(R.id.item_icon);
            TextView name = row.findViewById(R.id.item_name);
            TextView time = row.findViewById(R.id.item_time);
            TextView tag = row.findViewById(R.id.item_tag);

            String pkg = r[0];
            boolean replaced = "R".equals(r[1]);
            long ts = 0;
            try {
                ts = Long.parseLong(r[2]);
            } catch (Throwable ignored) {
            }

            try {
                Drawable d = pm.getApplicationIcon(pkg);
                icon.setImageDrawable(d);
            } catch (Throwable t) {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }

            String label = pkg;
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable ignored) {
            }
            name.setText(label);
            time.setText(pkg + " · " + (ts > 0 ? fmt.format(new Date(ts)) : ""));

            tag.setText(replaced ? R.string.tag_replaced : R.string.tag_kept);
            tag.setBackgroundResource(replaced ? R.drawable.bg_chip_replaced : R.drawable.bg_chip_kept);
            tag.setTextColor(getColor(replaced ? R.color.md_on_tertiary_container : R.color.md_on_secondary_container));

            recentList.addView(row);
        }
    }

    // ------------------------------------------------------------- 测试通知

    private void postTest(int which) {
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 100);
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "图标自检", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        Icon icon;
        String title;
        if (which == 1) {
            icon = Icon.createWithBitmap(fullColorBitmap());
            title = "彩色图标测试";
        } else if (which == 2) {
            icon = Icon.createWithBitmap(monoBitmap());
            title = "单色图标测试";
        } else {
            icon = Icon.createWithResource(this, getApplicationInfo().icon);
            title = "资源图标测试";
        }

        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(icon)
                .setContentTitle(title)
                .setContentText("昏与晓 · 图标适配 自检通知")
                .setOngoing(true)
                .build();
        nm.notify(9000 + which, n);
        toast("已发送：" + title + "（看状态栏）");
    }

    private Bitmap fullColorBitmap() {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.parseColor("#E53935"));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawCircle(24, 24, 10, p);
        return b;
    }

    private Bitmap monoBitmap() {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        c.drawCircle(24, 24, 16, p);
        c.drawLine(24, 8, 24, 40, p);
        return b;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == 100 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            toast("已获得通知权限，请再点一次测试按钮");
        }
    }

    // ------------------------------------------------------------------ 工具

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void setPropQuiet(String key, String value) {
        exec("su", "-c", "setprop " + key + " " + value);
    }

    private String exec(String... cmd) {
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.canRead()) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private void writeFile(String path, String content) {
        try {
            File f = new File(path);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable t) {
            toast("写入失败：" + t.getClass().getSimpleName());
        }
    }
}
