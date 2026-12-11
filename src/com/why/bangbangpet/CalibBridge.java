package com.why.bangbangpet;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 邦邦桌宠 · 校准实时回传桥（v3.34，用户 m00776「直接把桌宠召唤出来，改高度实时反馈」）
 *
 * 为什么要它：校准页自己不再画一个假精灵，改成把「桌面上真实的那几只」召唤到校准态，
 * 用户直接用手拖那几只。但拖动发生在 PetService 的 PetView 里，而显示数字的是
 * CalibrateActivity —— 两个类之间没有引用关系，所以用一层静态回调把「脚底 y」传回来。
 *
 * 同进程、静态回调就够，不用广播（也就不会被省电策略拦掉、也不会有跨进程时延导致数字掉帧）。
 *
 * 用法：
 *   CalibBridge.add(listener);      // CalibrateActivity.onCreate（进入校准后）
 *   CalibBridge.remove(listener);   // CalibrateActivity.onDestroy（必须摘）
 *   CalibBridge.publish(footY);     // PetService 的拖动回调里调用（主线程）
 */
public final class CalibBridge {

    /** 拖动中/松手时的脚底屏幕 y 变了 */
    public interface Listener {
        void onFootY(int footY);
    }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private CalibBridge() {}

    public static void add(Listener l) {
        if (l == null) return;
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void remove(Listener l) {
        if (l == null) return;
        LISTENERS.remove(l);
    }

    /** 主线程调用：任何一只抛异常都不能影响别人 */
    public static void publish(int footY) {
        for (Listener l : LISTENERS) {
            try {
                l.onFootY(footY);
            } catch (Throwable ignored) {
            }
        }
    }
}
