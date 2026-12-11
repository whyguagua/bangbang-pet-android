package com.why.bangbangpet;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

/**
 * 真实可见区（2026-11-14 重构，用户要求「地面 = 手机屏幕最下面，有导航栏就在导航栏上面」）
 *
 * 关键点：
 *  - 显示尺寸取「物理屏幕」（getRealMetrics / WindowMetrics bounds），不是
 *    Resources.getDisplayMetrics() —— 后者是「应用可用区」，多数机型已经扣掉导航栏，
 *    旧版拿它当屏高，于是地面落在导航栏上沿，宠物看起来悬空。
 *  - 导航栏高度优先用 WindowInsets 实测；拿不到再退回系统资源 navigation_bar_height。
 *  - groundY = 屏幕底边 − 导航栏高度（导航栏为 0 时就是物理底边）。
 *
 * 兼容性（v3.4）：minSdk 从 31 降到 26。WindowMetrics / WindowInsets.Type 都是 API 30 的，
 * 一律先用 Build.VERSION.SDK_INT 挡住再调用，老机器只走 getRealMetrics + dimen 分支。
 *
 * 单位全部是 px。注意 window 坐标里 y 增大是向下。
 */
public final class InsetMetrics {

    private static final String TAG = "BangBangPet";

    /** WindowMetrics / WindowInsets.Type 可用的最低版本 */
    private static final boolean HAS_WINDOW_METRICS = Build.VERSION.SDK_INT >= 30;

    /** 物理显示宽（px） */
    public final int displayW;
    /** 物理显示高（px） */
    public final int displayH;
    /** 导航栏高度（px），0 表示没有导航栏（沉浸式） */
    public final int navInset;
    /** 宠物脚底所在 y：窗口底边 = groundY */
    public final int groundY;
    /** 导航栏高度的来源，仅用于日志排查 */
    public final String navSource;

    private InsetMetrics(int dw, int dh, int nav, int ground, String src) {
        this.displayW = dw;
        this.displayH = dh;
        this.navInset = nav;
        this.groundY = ground;
        this.navSource = src;
    }

    @Override
    public String toString() {
        return "display=" + displayW + "x" + displayH
                + " nav=" + navInset + "(" + navSource + ")"
                + " ground=" + groundY;
    }

    /** 查询默认显示器（地面 = 物理底边 − 导航栏 + 用户微调） */
    public static InsetMetrics query(Context ctx) {
        return query(ctx, 0);
    }

    public static InsetMetrics query(Context ctx, int groundOffset) {
        int dw = 0, dh = 0;
        int nav = -1;
        String src = "none";

        WindowManager wm = null;
        try {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        } catch (Throwable t) {
            Log.w(TAG, "WindowManager unavailable", t);
        }

        // 1) 物理尺寸：**优先 getRealMetrics**（真·物理屏，含状态栏/导航栏），
        //    WindowMetrics 只做兜底 —— v3.4 先用 WindowMetrics，在部分机型上拿到的
        //    已经是「扣掉系统栏」的可用区，再减一次导航栏就成了双重扣减，精灵悬空一截。
        if (wm != null) {
            try {
                DisplayMetrics dm = new DisplayMetrics();
                //noinspection deprecation
                wm.getDefaultDisplay().getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                    dw = dm.widthPixels;
                    dh = dm.heightPixels;
                    src = "real";
                }
            } catch (Throwable t) {
                Log.w(TAG, "getRealMetrics failed", t);
            }
        }
        if ((dw <= 0 || dh <= 0) && wm != null && HAS_WINDOW_METRICS) {
            try {
                WindowMetrics max = wm.getMaximumWindowMetrics();
                Rect b = max.getBounds();
                if (b.width() > 0 && b.height() > 0) {
                    dw = b.width();
                    dh = b.height();
                    src = "bounds";
                }
            } catch (Throwable t) {
                Log.w(TAG, "getMaximumWindowMetrics failed", t);
            }
        }
        if (dw <= 0 || dh <= 0) {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            dw = dm.widthPixels;
            dh = dm.heightPixels;
            src = "app";
        }

        // 1b) 用户 m01457：横屏换回竖屏、且此时重启桌宠 → 地面跑到屏幕中央。
        //     真因是量到的一组宽高跟「当前方向」对不上（旋转瞬间 / 旧几何残留），
        //     一旦 dw/dh 互换，dh-nav 算出来的地面就落在屏幕中间一带。
        //     这里按旋转换回来，从源头堵住。
        int rot = rotationOf(ctx);
        boolean portraitDevice = (rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180);
        boolean landscapeDevice = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270);
        if (portraitDevice && dw > dh) {
            int t = dw;
            dw = dh;
            dh = t;
            src += "+swapP";
        } else if (landscapeDevice && dh > dw) {
            int t = dw;
            dw = dh;
            dh = t;
            src += "+swapL";
        }

        // 2) 导航栏：insets 实测优先（**测到 0 就是 0**，不再退回资源），
        //    只有 insets 整个查不了才用 navigation_bar_height 资源。
        //    v3.4 的 bug：手势导航机上 insets 返回 0 → 被当成「没测到」→ 退到 48dp 资源 → 悬空 48dp。
        if (wm != null && HAS_WINDOW_METRICS) {
            nav = insetsNav(wm);
            if (nav >= 0) src += "+insets";
        }
        if (nav < 0) {
            nav = dimenNav(ctx);
            if (nav > 0) src += "+dimen";
        }
        if (nav < 0) {
            nav = 0;
            src += "+zero";
        }

        // 防御：导航栏不可能超过屏幕的 1/3
        if (nav > dh / 3) nav = dh / 3;

        // 手势导航：底部那条只是手势提示条，精灵可以一路贴到屏幕最底下
        // （用户 m06720 反馈「没到最底端」就是把 48dp 的手势区也当成导航栏躲开了）
        if (nav > 0 && isGestureNav(ctx)) {
            nav = 0;
            src += "+gesture";
        }

        // 3) 用户微调：正数 = 地面下移（更贴底），负数 = 抬高；结果夹在屏幕内
        //    用户 m01457：原保底是 `if (ground < dh / 2) ground = dh / 2;` —— 一旦
        //    把横屏的旧 dh（≈1080）带进来，ground 会被死夹到「屏幕正中」，正是
        //    用户看到「地面跑到屏幕中央」。保底改成上方 1/3：仍然保证精灵不会跑到
        //    屏幕上沿以外，但绝不会把它钉在正中间。
        int base = dh - nav;
        int ground = base + groundOffset;
        int highest = dh / 3;
        if (ground < highest) ground = highest;
        if (ground > dh) ground = dh;

        InsetMetrics m = new InsetMetrics(dw, dh, nav, ground, src);
        Log.i(TAG, "InsetMetrics " + m + " off=" + groundOffset);
        return m;
    }

    /**
     * 当前设备旋转（0/90/180/270）。查不到返回 -1。
     * 用户 m01457：用来校验「量到的宽高跟当前方向对不对得上」。
     */
    private static int rotationOf(Context ctx) {
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return -1;
            //noinspection deprecation
            return wm.getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            Log.w(TAG, "rotationOf failed", t);
            return -1;
        }
    }

    /**
     * 量导航栏高度。
     * @return >=0 表示量到了（0 就是「没有导航栏」，手势导航机型常见）；-1 表示查询本身失败
     */
    private static int insetsNav(WindowManager wm) {
        try {
            WindowMetrics cur = wm.getCurrentWindowMetrics();
            Insets i = cur.getWindowInsets()
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
            if (i != null && i.bottom >= 0) return i.bottom;
        } catch (Throwable ignored) {
        }
        try {
            WindowMetrics max = wm.getMaximumWindowMetrics();
            Insets i = max.getWindowInsets()
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
            if (i != null && i.bottom >= 0) return i.bottom;
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /**
     * 是否手势导航。系统内部资源 android:integer/config_navBarInteractionMode：
     * 0 = 三键、1 = 两键、2 = 手势。读不到就当作「不是手势」，退回按 insets 处理。
     */
    private static boolean isGestureNav(Context ctx) {
        try {
            Resources r = ctx.getResources();
            int id = r.getIdentifier("config_navBarInteractionMode", "integer", "android");
            if (id != 0) return r.getInteger(id) == 2;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int dimenNav(Context ctx) {
        try {
            Resources r = ctx.getResources();
            int id = r.getIdentifier("navigation_bar_height", "dimen", "android");
            if (id > 0) {
                int h = r.getDimensionPixelSize(id);
                if (h > 0) return h;
            }
        } catch (Throwable t) {
            Log.w(TAG, "dimen nav failed", t);
        }
        return -1;
    }
}
