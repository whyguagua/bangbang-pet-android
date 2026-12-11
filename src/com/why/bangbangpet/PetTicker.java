package com.why.bangbangpet;

import android.view.Choreographer;

/**
 * 全局唯一帧驱动（2026-11-14 重构）
 *
 * 旧版每只宠物各自 postFrameCallback + 各自 invalidate，三只就是三个独立回调；
 * 现在统一成一个 Choreographer 回调，按固定步长把所有宠物推进一帧，再统一提交窗口位置。
 */
final class PetTicker {

    private static boolean running = false;
    private static long lastFrameMs = 0L;

    private PetTicker() {}

    private static final Choreographer.FrameCallback CB = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            long nowMs = frameTimeNanos / 1_000_000L;
            if (lastFrameMs == 0L) lastFrameMs = nowMs;
            long dtMs = nowMs - lastFrameMs;
            lastFrameMs = nowMs;
            if (dtMs < 0) dtMs = 0;
            if (dtMs > 250) dtMs = 250; // 后台/卡顿后不要一次补太多

            try {
                PetView.tickAll(nowMs, dtMs);
            } catch (Throwable t) {
                android.util.Log.e("BangBangPet", "tickAll failed", t);
            }

            if (running) {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    /** 必须在有 Looper 的线程（服务主线程）调用 */
    static void start() {
        if (running) return;
        running = true;
        lastFrameMs = 0L;
        Choreographer.getInstance().postFrameCallback(CB);
    }

    static void stop() {
        if (!running) return;
        running = false;
        Choreographer.getInstance().removeFrameCallback(CB);
    }
}
