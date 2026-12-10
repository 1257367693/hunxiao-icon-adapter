package io.github.naticon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.drawable.Icon;

/**
 * 现场复现通道（调试用）：把指定 App 的桌面图标当作通知小图标发一条通知。
 *
 *   adb shell am broadcast -a io.github.naticon.REPRO --es pkg com.tencent.workbuddy.app
 *
 * 用途：某个 App 在状态栏显示成白方块时，用它原样复现，配合
 * persist.naticon.dump 导出的 PNG 一眼看出是"取不到图标"还是"图标被染色"。
 */
public class ReproReceiver extends BroadcastReceiver {

    static final String CH = "naticon_repro";

    @Override
    public void onReceive(Context ctx, Intent it) {
        String pkg = it == null ? null : it.getStringExtra("pkg");
        if (pkg == null || pkg.isEmpty()) {
            pkg = ctx.getPackageName();
        }
        // 只做探针：把该 App 的桌面图标按模块同一套算法画出来落盘，不依赖通知
        if (it != null && "dump".equals(it.getStringExtra("mode"))) {
            probe(ctx, pkg);
            return;
        }
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(CH, "图标复现", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);

            Icon icon;
            ApplicationInfo ai = null;
            try {
                ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            } catch (Throwable ignored) {
            }
            if (ai != null && ai.icon != 0) {
                icon = Icon.createWithResource(pkg, ai.icon);
            } else {
                icon = Icon.createWithResource(ctx, ctx.getApplicationInfo().icon);
            }

            String label = pkg;
            try {
                label = ctx.getPackageManager().getApplicationLabel(
                        ctx.getPackageManager().getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable ignored) {
            }

            Notification n = new Notification.Builder(ctx, CH)
                    .setSmallIcon(icon)
                    .setContentTitle("复现：" + label)
                    .setContentText(pkg + " · 桌面图标作为小图标")
                    .build();
            nm.notify(9100, n);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 探针：用模块完全相同的取图 + 等比缩放流程，把目标 App 的桌面图标画成 96x96 落盘。
     * 落盘图若本身是空白/纯色，说明该 App 的图标取不到或不可绘制。
     */
    private void probe(Context ctx, String pkg) {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.graphics.drawable.Drawable d = null;
            String how = "";
            try {
                d = pm.getApplicationIcon(pkg);
                how = "pm.getApplicationIcon";
            } catch (Throwable t) {
                sb.append("pm fail: ").append(t).append('\n');
            }
            if (d == null) {
                try {
                    android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    d = pm.getResourcesForApplication(ai).getDrawable(ai.icon, null);
                    how = "resources.getDrawable";
                } catch (Throwable t) {
                    sb.append("res fail: ").append(t).append('\n');
                }
            }
            if (d == null) {
                sb.append("NO ICON\n");
            } else {
                int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
                sb.append("how=").append(how).append(" class=").append(d.getClass().getName())
                        .append(" intrinsic=").append(iw).append('x').append(ih).append('\n');

                int size = 96;
                android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(
                        size, size, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(out);
                c.drawColor(0x00000000);
                android.graphics.drawable.Drawable copy = d;
                try {
                    if (d.getConstantState() != null) {
                        copy = d.getConstantState().newDrawable(ctx.getResources()).mutate();
                    }
                } catch (Throwable ignored) {
                }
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

                int center = out.getPixel(size / 2, size / 2);
                sb.append("pixel(center)=#").append(Integer.toHexString(center))
                        .append(" alpha(corner)=").append(out.getPixel(2, 2) >>> 24).append('\n');

                /* 统计是否"彩色"与"实心"，与模块判定口径一致 */
                int[] px = new int[size * size];
                out.getPixels(px, 0, size, 0, 0, size, size);
                int opaque = 0, colored = 0;
                for (int argb : px) {
                    if ((argb >>> 24) <= 40) continue;
                    opaque++;
                    int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                    int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
                    if (mx - mn > 18) colored++;
                }
                sb.append("opaque=").append(opaque)
                        .append(" colorRatio=").append(opaque == 0 ? 0 : colored / (float) opaque)
                        .append('\n');

                java.io.File f = new java.io.File(
                        "/sdcard/Android/media/io.github.naticon/probe_"
                                + pkg.replace('.', '_') + ".png");
                java.io.File dir = f.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
                fos.close();
                f.setReadable(true, false);
                sb.append("saved=").append(f.getAbsolutePath()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("ERR ").append(t).append('\n');
        }
        try {
            java.io.File log = new java.io.File(
                    "/sdcard/Android/media/io.github.naticon/probe.txt");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(log, true);
            fos.write(("=== " + pkg + " ===\n" + sb).getBytes("UTF-8"));
            fos.flush();
            fos.close();
            log.setReadable(true, false);
        } catch (Throwable ignored) {
        }
    }
}
