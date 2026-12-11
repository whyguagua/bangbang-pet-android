package com.why.bangbangpet;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * 键盘（输入法）监听器 —— 用户 m06885
 * 「我想打字时候精灵会在键盘上方，就是手机弹出键盘时，精灵跳上去并在上方落下」
 *
 * 悬浮窗（TYPE_APPLICATION_OVERLAY）本身收不到输入法的高度，系统也不给普通服务这个信息，
 * 唯一稳定的公共途径是「无障碍服务」读窗口列表里的 TYPE_INPUT_METHOD 窗口。
 * 这里只取窗口矩形（顶边），**不读取任何窗口内容/文字**。
 *
 * 拿到 after 把顶边告诉 PetView：
 *  - 键盘弹出 → 地面抬到键盘上沿，站着的精灵跳一下、落在键盘上
 *  - 键盘收起 → 地面回到底边，精灵自己落回屏幕底部
 */
public class ImeWatcher extends AccessibilityService {

    private static final String TAG = "BBPetIme";

    /** 键盘顶边（屏幕坐标，px）；收起 = Integer.MAX_VALUE */
    private static volatile int sImeTop = Integer.MAX_VALUE;
    private static volatile boolean sConnected = false;

    /** 最近一个「窗口状态变化」事件里的前台包名（只读包名，不读内容） */
    private volatile String fgPkg = null;
    /** 用户 m09038：拥有当前这块键盘的应用包名（键盘顶边最后一次被量到时的前台应用） */
    static String sKbPkg = null;
    /** 当前盯着的输入法窗口 id（调试用） */
    private int trackedImeId = -1;
    /** 桌面（launcher）包名缓存：回到桌面时键盘必然已经收起 */
    private java.util.Set<String> homePkgs = null;

    /** 服务进程是否已被系统绑定并跑起来了（决定能不能用无障碍悬浮层） */
    public static boolean isConnected() {
        return sConnected;
    }

    /** 本服务的组件名（系统里存的是「包名/完整类名」这种扁平形式） */
    private static final String SELF_FLAT =
            "com.why.bangbangpet/com.why.bangbangpet.ImeWatcher";

    /**
     * 键盘检测「到底有没有被用户打开」—— 用户 m00416：
     * 「有时我明明打开键盘检测了但还是显示没打开」
     *
     * 原来的 isConnected() 只反映「服务进程此刻有没有绑上」：sConnected 仅在
     * onServiceConnected() 回调里置 true，在 onUnbind/onDestroy 里置 false。
     * 系统在省电回收、开机后延迟绑定、或绑定回调晚于页面 onResume 时，
     * 它会是 false —— 但用户在设置里那个开关其实一直是开着的，页面就误报「未开启」。
     *
     * 这里改成读系统里的权威开关表 Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES，
     * 只回答「用户开没开」这件事，不掺「此刻进程状态」。
     * 用 AccessibilityManager 兜底（个别 ROM 两个来源不同步）。
     */
    public static boolean isEnabled(Context c) {
        if (sConnected) return true;          // 进程都跑起来了，用户必然是开着的
        if (c == null) return false;
        try {
            String flat = new android.content.ComponentName(
                    c.getPackageName(), ImeWatcher.class.getName()).flattenToString();
            String shortFlat = new android.content.ComponentName(
                    c.getPackageName(), ImeWatcher.class.getName()).flattenToShortString();
            String list = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (matchInList(list, flat) || matchInList(list, shortFlat)
                    || matchInList(list, SELF_FLAT)) {
                return true;
            }
            // 兜底：无障碍管理器自己认为已启用的服务里有没有我们
            AccessibilityManager am = (AccessibilityManager)
                    c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                List<AccessibilityServiceInfo> en =
                        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                if (en != null) {
                    for (AccessibilityServiceInfo info : en) {
                        if (info == null || info.getId() == null) continue;
                        String id = info.getId();
                        if (id.equalsIgnoreCase(flat) || id.equalsIgnoreCase(shortFlat)
                                || id.equalsIgnoreCase(SELF_FLAT) || id.endsWith("ImeWatcher")) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "isEnabled failed", t);
            return sConnected;
        }
    }

    /** Settings 里那一串用 ':' 分隔的组件名里有没有指定项 */
    private static boolean matchInList(String list, String target) {
        if (list == null || list.isEmpty() || target == null || target.isEmpty()) return false;
        for (String part : list.split(":")) {
            if (part == null) continue;
            String p = part.trim();
            if (p.equalsIgnoreCase(target)) return true;
            // 少数 ROM 存成「包名/.短类名」，按尾部类名再比一次
            if (p.endsWith("ImeWatcher") && target.endsWith("ImeWatcher")) {
                int a = p.indexOf('/');
                int b = target.indexOf('/');
                if (a > 0 && b > 0 && p.substring(0, a).equalsIgnoreCase(target.substring(0, b))) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int imeTop() {
        return sImeTop;
    }

    // 定时轮询：光靠事件会漏（微信表情面板切回键盘时窗口不重建，精灵会卡在半空）
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshWindows();
            handler.postDelayed(this, 350);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sConnected = true;
        Log.i(TAG, "accessibility connected");
        refreshWindows();
        handler.removeCallbacks(poll);
        handler.postDelayed(poll, 350);
    }

    private java.util.Set<String> homePkgs() {
        if (homePkgs != null) return homePkgs;
        java.util.HashSet<String> set = new java.util.HashSet<>();
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            for (android.content.pm.ResolveInfo ri :
                    getPackageManager().queryIntentActivities(i, 0)) {
                if (ri.activityInfo != null) set.add(ri.activityInfo.packageName);
            }
        } catch (Throwable ignored) {}
        homePkgs = set;
        return set;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 用户 m07701：从带键盘的应用直接回桌面时，输入法窗口还会残留一会儿，
        // 「前台是桌面」这个信号可以立刻判定键盘已收起。
        // 用户 m09038：只认「窗口状态变化」事件里的包名，避免被输入法自己的内容变化事件带偏
        try {
            if (event != null
                    && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                CharSequence p = event.getPackageName();
                if (p != null && !p.toString().equals(getPackageName())) fgPkg = p.toString();
            }
        } catch (Throwable ignored) {}
        // 窗口增删/尺寸变化都可能意味着键盘出现或收起
        refreshWindows();
    }

    @Override
    public void onInterrupt() {
        // 不需要打断处理
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        sConnected = false;
        sImeTop = Integer.MAX_VALUE;
        handler.removeCallbacks(poll);
        PetView.setImeTopAll(Integer.MAX_VALUE);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        sConnected = false;
        sImeTop = Integer.MAX_VALUE;
        handler.removeCallbacks(poll);
        PetView.setImeTopAll(Integer.MAX_VALUE);
        super.onDestroy();
    }

    /** 遍历窗口列表，找输入法窗口 —— 只用来判断「键盘在不在」，落位不依赖它的坐标（用户 m07160）
     *
     *  用户 m09038：QQ 里收起键盘后精灵会「悬一会儿 → 掉 → 又被抬回去再掉一次」，
     *  根因是换应用时无障碍窗口列表里还残留着上一个应用的输入法窗口，被当成「这个应用弹键盘了」。
     *  现在按「这块键盘属于哪个应用」来判定：前台应用不是拥有键盘的那个应用 → 不抬精灵。 */
    private void refreshWindows() {
        int top = Integer.MAX_VALUE;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int minTop = (int) (screenH * 0.35f);   // 键盘不可能占屏幕上 65% 以上
        int minH = Math.max(90, (int) (screenH * 0.15f));   // 残留的候选条/工具栏只有几十像素，挡掉
        int id = -1;

        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                Rect r = new Rect();
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null) continue;
                    if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;

                    // 注意：AccessibilityWindowInfo 没有公开的 isVisible()，只能靠矩形判断
                    int wid = w.getId();
                    w.getBoundsInScreen(r);
                    if (r.width() <= 0 || r.height() < minH) continue;
                    if (r.top < minTop) continue;              // 位置太靠上 → 不是键盘
                    if (r.top >= top) continue;                // 取最上面的那块（top 最小）
                    top = r.top;
                    id = wid;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "refreshWindows failed", t);
            return;
        }

        if (top != Integer.MAX_VALUE) {
            // 这块键盘属于「现在的前台应用」吗？用户 m09038：
            // 换应用时无障碍窗口里常常还留着上一个应用（QQ）的键盘窗口，
            // 站在地上的那只不能因为这种残留窗口被重新抬上去。
            String fg = fgPkg;
            String kb = sKbPkg;
            boolean sameApp = (fg == null || kb == null) || fg.equals(kb);
            // 位置明显不是「刚收起的那块」→ 这是新应用自己弹的键盘，认领它
            if (!sameApp && (PetView.sReleasedAt == 0L
                    || Math.abs(top - PetView.sReleasedTop) > 8)) {
                sameApp = true;
            }
            PetView.sImeSameApp = sameApp;
            // 刚收起、又几乎在同一高度冒出来 → 输入法残影，当作没弹出
            if (PetView.sReleasedAt != 0L) {
                long dt = System.currentTimeMillis() - PetView.sReleasedAt;
                if (dt <= 2000L && Math.abs(top - PetView.sReleasedTop) <= 8) {
                    top = Integer.MAX_VALUE;
                } else {
                    PetView.sReleasedAt = 0L;
                }
            }
        }

        // 回桌面：键盘必然已收起
        String fg2 = fgPkg;
        if (fg2 != null && homePkgs().contains(fg2)) top = Integer.MAX_VALUE;

        if (top != Integer.MAX_VALUE) trackedImeId = id;

        if (Math.abs(top - sImeTop) > 4) {
            Log.i(TAG, top == Integer.MAX_VALUE ? "ime hidden" : ("ime top = " + top));
        }
        if (top != Integer.MAX_VALUE && fgPkg != null) sKbPkg = fgPkg;
        PetView.setImeTopAll(top);   // 注意：sImeTop 归 PetView 管，这里不要提前改，
                                     // 否则「刚刚收起时的键盘线位置」就记不下来了
        sImeTop = top;
    }
}
