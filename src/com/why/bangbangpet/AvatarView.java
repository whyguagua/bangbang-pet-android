package com.why.bangbangpet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

/**
 * 邦邦桌宠 · 设置页角色头像（v3.31，用户：「让被勾选的角色动起来」）
 *
 * 为什么不用 ImageView：
 *   ImageView 只能显示一张静态图；这里要的是「雪碧图逐帧播放」。
 *   复刻 PetView 的做法——整张雪碧图先按目标尺寸预缩放成一条长图，
 *   每帧只改 srcRect 的 left 偏移，不重新解码、不重新缩放。
 *
 * 用法：
 *   AvatarView av = new AvatarView(context);
 *   av.setSheet(PetView.prepareSheet(ctx, dir, file, px));   // 后台线程准备
 *   av.setAnimating(true);                                  // 勾选了才动
 *
 * 说明：
 *   - sheet 由外部持有并负责回收，本类在 setSheet 里回收「自己上一张」。
 *   - 动画只在 setAnimating(true) 且窗口可见时跑；离开页面请 setAnimating(false)。
 *   - 只有 1 帧的图（某些表情只有 7 帧）也能显示，只是不会动。
 */
public class AvatarView extends View {

    private Bitmap sheet;
    private int frameCount = 1;
    private int frameIndex = 0;

    /** true = 正在逐帧播放（勾选状态）；false = 停在第一帧 */
    private boolean animating = false;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect src = new Rect();
    private final Rect dst = new Rect();

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!animating || sheet == null || sheet.isRecycled() || frameCount <= 1) return;
            frameIndex = (frameIndex + 1) % frameCount;
            invalidate();
            postDelayed(this, PetData.FRAME_MS);
        }
    };

    public AvatarView(Context c) {
        super(c);
        paint.setFilterBitmap(true);
    }

    /**
     * 换素材（当前表情）。会回收旧图。
     * @param s PetView.prepareSheet 的返回值；null 表示保持原样
     */
    public void setSheet(PetView.Sheet s) {
        if (s == null || s.bmp == null) return;
        if (sheet != null && !sheet.isRecycled() && sheet != s.bmp) sheet.recycle();
        sheet = s.bmp;
        frameCount = Math.max(1, s.frameCount);
        frameIndex = 0;
        invalidate();
        if (animating) restart();
    }

    /** 勾选 = true → 开始逐帧播放；取消勾选 = false → 停在第一帧 */
    public void setAnimating(boolean on) {
        if (animating == on) return;
        animating = on;
        if (on) {
            restart();
        } else {
            removeCallbacks(tick);
            frameIndex = 0;
            invalidate();
        }
    }

    private void restart() {
        removeCallbacks(tick);
        if (sheet == null || sheet.isRecycled() || frameCount <= 1) return;
        postDelayed(tick, PetData.FRAME_MS);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (sheet == null || sheet.isRecycled()) return;
        int fw = sheet.getWidth() / frameCount;
        if (fw <= 0) return;

        int left = frameIndex * fw;
        src.set(left, 0, left + fw, sheet.getHeight());

        // 在 padding 之内等比居中（帧是正方形，头像框也是正方形，正常情况正好铺满）
        int cl = getPaddingLeft();
        int ct = getPaddingTop();
        int availW = getWidth() - cl - getPaddingRight();
        int availH = getHeight() - ct - getPaddingBottom();
        if (availW <= 0 || availH <= 0) return;

        float scale = Math.min(availW / (float) fw, availH / (float) sheet.getHeight());
        int dw = Math.round(fw * scale);
        int dh = Math.round(sheet.getHeight() * scale);
        int dx = cl + (availW - dw) / 2;
        int dy = ct + (availH - dh) / 2;
        dst.set(dx, dy, dx + dw, dy + dh);

        canvas.drawBitmap(sheet, src, dst, paint);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
