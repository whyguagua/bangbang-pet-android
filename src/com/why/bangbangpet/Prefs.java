package com.why.bangbangpet;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 邦邦桌宠 · 设置存取（全部设置在 App 内完成）
 *
 * 统一走 SharedPreferences，所有键集中在此，
 * 启动服务时显式清除历史遗留键（如旧版地面位置），确保行为全新。
 */
public final class Prefs {

    private static final String NAME = "bangbang_pet_v3";
    private static final String KEY_ENABLED   = "enabled";        // 是否启用某角色
    private static final String KEY_EXPR      = "expr";           // 某角色的表情下标
    // 随机换表情开关。用户 m07669「还是不会换表情」：老 key `random_expr` 默认 **false**，
    // 页面上那个勾一直没被打上，所以从来没换过；换成新 key 默认打开（老值不再干扰）。
    private static final String KEY_RANDOM    = "random_expr2";
    private static final String KEY_GROUND_OFF = "ground_offset"; // 地面微调 px（2026-11-14 用户反馈「没到最底端」新增）
    private static final String KEY_FIRST_LAUNCH = "first_launch_done"; // 首次打开是否已自动启动过
    private static final String KEY_SPEED     = "speed_scale";    // 物理速度倍率（用户 m07021「不同手机速度不同，加个手动调灵敏度」）
    private static final String KEY_IME_LINE  = "ime_line";       // 键盘落位（用户自己校准的脚底线，-1 = 未校准）

    // 旧版本遗留键 —— 启动时逐项清除，杜绝"旧地面"类残留
    private static final String[] LEGACY_KEYS = {
            "floor_pos", "floorY", "ground_pos", "ground_y", "pet_scale"
    };

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 启动时调用：清掉任何旧版遗留配置 */
    public static void wipeLegacy(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String k : LEGACY_KEYS) e.remove(k);
        e.apply();
    }

    public static boolean isEnabled(Context c, int index) {
        return sp(c).getBoolean(KEY_ENABLED + index, true); // 默认全开
    }

    public static void setEnabled(Context c, int index, boolean on) {
        sp(c).edit().putBoolean(KEY_ENABLED + index, on).apply();
    }

    public static int getExpr(Context c, int index) {
        int v = sp(c).getInt(KEY_EXPR + index, -1);
        if (v < 0 || v >= PetData.EXPR_COUNT) v = 9; // 默认表情 = 10号（默认.png）
        return v;
    }

    public static void setExpr(Context c, int index, int expr) {
        sp(c).edit().putInt(KEY_EXPR + index, expr).apply();
    }

    public static boolean isRandomExpr(Context c) {
        return sp(c).getBoolean(KEY_RANDOM, true);   // 默认开：用户 m07669
    }

    public static void setRandomExpr(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_RANDOM, on).apply();
    }

    /**
     * 地面微调（px，正数 = 把地面往下推、精灵更贴屏幕底；负数 = 抬高）。
     * 用途：不同 ROM 的导航栏/手势条高度算法不一致（v3.4 就因为在手势导航机上
     * 退回 48dp 的 navigation_bar_height 资源，精灵悬空约 48dp），给用户一个
     * 一次调准、永久记住的口子。
     */
    public static int getGroundOffset(Context c) {
        return sp(c).getInt(KEY_GROUND_OFF, 0);
    }

    public static void setGroundOffset(Context c, int px) {
        sp(c).edit().putInt(KEY_GROUND_OFF, px).apply();
    }

    /**
     * 物理速度倍率（0.5 ~ 2.0，默认 1.0）。
     * 用途：不同手机帧率/系统节流不同，同样的常数在有的机器上「落地顿一下再弹」、
     * 有的机器上又太快。用户 m07021 要求手动可调。
     */
    public static float getSpeedScale(Context c) {
        float v = sp(c).getFloat(KEY_SPEED, 1f);
        if (v < 0.5f) v = 0.5f;
        if (v > 2f) v = 2f;
        return v;
    }

    public static void setSpeedScale(Context c, float v) {
        if (v < 0.5f) v = 0.5f;
        if (v > 2f) v = 2f;
        sp(c).edit().putFloat(KEY_SPEED, v).apply();
    }

    /**
     * 键盘落位（屏幕 y 坐标，精灵「脚底」站在哪条线上），默认 -1 = 未校准。
     * 用户 m07160：自动读输入法窗口位置不准（键盘收起时会残留矮窗），干脆让用户自己在
     * 「键盘落位校准」页弹出输入法、拖动虚线调到自己想要的位置，存下来后用这条线。
     */
    public static int getImeLine(Context c) {
        return sp(c).getInt(KEY_IME_LINE, -1);
    }

    public static void setImeLine(Context c, int y) {
        sp(c).edit().putInt(KEY_IME_LINE, y).apply();
    }

    /** 首次打开自动启动：只在全新安装后第一次打开时返回 true（之后不再自动启） */    public static boolean consumeFirstLaunch(Context c) {        SharedPreferences s = sp(c);
        if (s.getBoolean(KEY_FIRST_LAUNCH, false)) return false;
        s.edit().putBoolean(KEY_FIRST_LAUNCH, true).apply();
        return true;
    }
}
