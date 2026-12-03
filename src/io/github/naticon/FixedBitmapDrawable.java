package io.github.naticon;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/**
 * 一个"抗着色"的位图 Drawable。
 * 系统会给状态栏图标设置颜色滤镜（把图标染成单色），这里全部忽略，
 * 从而让桌面图标保持原本的彩色。
 */
public class FixedBitmapDrawable extends Drawable {

    private final Bitmap bitmap;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    public FixedBitmapDrawable(Bitmap bmp) {
        this.bitmap = bmp;
    }

    @Override
    public void draw(Canvas canvas) {
        if (bitmap == null || bitmap.isRecycled()) return;
        canvas.drawBitmap(bitmap, null, getBounds(), paint);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    /** 故意忽略：系统的单色化滤镜不生效 */
    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // no-op
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public int getIntrinsicWidth() {
        return bitmap == null ? -1 : bitmap.getWidth();
    }

    @Override
    public int getIntrinsicHeight() {
        return bitmap == null ? -1 : bitmap.getHeight();
    }

    @Override
    public void setTintList(android.content.res.ColorStateList tint) {
        // no-op
    }

    @Override
    public void setTint(int tintColor) {
        // no-op
    }

    @Override
    public void setTintMode(android.graphics.PorterDuff.Mode tintMode) {
        // no-op
    }
}
