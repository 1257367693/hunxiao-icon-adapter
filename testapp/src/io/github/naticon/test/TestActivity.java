package io.github.naticon.test;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.os.Bundle;

/**
 * 测试 App：发三条通知，分别覆盖
 *  1) 彩色 BITMAP 小图标（系统会渲染成白方块）→ 期望被替换成桌面图标
 *  2) 白色单色线条 BITMAP 小图标（已适配）→ 期望保持原样
 *  3) RESOURCE 类型的彩色应用图标 → 期望被替换成桌面图标
 */
public class TestActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("naticon_test", "NatIcon 测试",
                NotificationManager.IMPORTANCE_DEFAULT);
        nm.createNotificationChannel(ch);

        int which = getIntent().getIntExtra("which", 1);
        for (int id : new int[]{1001, 1002, 1003}) nm.cancel(id);

        int appIcon = getApplicationInfo().icon;
        if (which == 1) {
            post(nm, 1001, "彩色图标", colorIcon());
        } else if (which == 2) {
            post(nm, 1002, "单色图标", monoIcon());
        } else {
            post(nm, 1003, "资源图标", Icon.createWithResource(getPackageName(), appIcon));
        }
        finish();
    }

    private void post(NotificationManager nm, int id, String title, Icon icon) {
        Notification n = new Notification.Builder(this, "naticon_test")
                .setSmallIcon(icon)
                .setContentTitle(title)
                .setContentText("NatIcon 测试通知")
                .setOngoing(true)
                .build();
        nm.notify(id, n);
    }

    /** 满幅彩色方块：模拟"白方块"来源 */
    private Icon colorIcon() {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.parseColor("#E53935"));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawCircle(24, 24, 10, p);
        return Icon.createWithBitmap(b);
    }

    /** 单色线条：模拟"已适配"的图标 */
    private Icon monoIcon() {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        c.drawCircle(24, 24, 16, p);
        c.drawLine(24, 8, 24, 40, p);
        return Icon.createWithBitmap(b);
    }
}
