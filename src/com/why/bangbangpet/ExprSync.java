package com.why.bangbangpet;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 邦邦桌宠 · 表情变更广播（v3.32，修 用户 m00416「桌宠表情与设置界面显示的表情不同步」）
 *
 * 问题：设置页的表情按钮只在 onResume / 点按后才重读 Prefs；
 * 而桌宠那边每 8 秒随机换一次表情并写回 Prefs，页面完全不知道，于是一直停在旧值。
 *
 * 做法：桌宠换完表情（随机或用户手动指定的）在主线程喊一声，页面随即重读 Prefs 刷新。
 * 因为 PetService 和 MainActivity 同属一个应用、同一个进程，静态回调就够，
 * 不用广播/keyword IPC，也就不会出现广播被省电策略拦掉的问题。
 *
 * 用法：
 *   ExprSync.add(listener);      // Activity onResume
 *   ExprSync.remove(listener);   // Activity onPause（必须摘，否则页面销毁后还留着引用）
 *   ExprSync.notifyChanged();    // 服务换完表情后，在主线程调用
 */
public final class ExprSync {

    /** 表情变了，请重读 Prefs */
    public interface Listener {
        void onExprChanged();
    }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private ExprSync() {}

    public static void add(Listener l) {
        if (l == null) return;
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void remove(Listener l) {
        if (l == null) return;
        LISTENERS.remove(l);
    }

    /** 主线程调用：挨个通知，任何一只抛异常都不能影响别人 */
    public static void notifyChanged() {
        for (Listener l : LISTENERS) {
            try {
                l.onExprChanged();
            } catch (Throwable ignored) {
            }
        }
    }
}
