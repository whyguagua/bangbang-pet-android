package com.why.bangbangpet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 邦邦桌宠 · 单只宠物（v3.3 重构：真实地面 + 固定步长 + 预缩放贴图）
 *
 * 与 v3.2 的差别（都是 2026-11-14 这轮改的）：
 *  1. 地面不再用 screenH - petSize，而是 InsetMetrics.groundY - petSize（导航栏上沿）；
 *  2. 物理改成固定步长 1/60 秒的 accumulator，帧率高低手感一致；
 *  3. 动画时钟与物理时钟分开（旧版共用 lastFrameAt，动画几乎不动）；
 *  4. 雪碧图在后台线程解码并预缩放到 petSize，绘制用无滤波 Paint（像素风不糊）；
 *  5. 只在帧序号/朝向变化时 invalidate，不再每帧重绘；
 *  6. 由 PetTicker 统一驱动，不再每只宠物各自 postFrameCallback。
 */
public class PetView extends View {

    private static final String TAG = "BangBangPet";

    private static final List<PetView> ALL_PETS = new ArrayList<>();
    private static final Random RND = new Random();

    /** 固定步长（毫秒）与单帧最多补几步 */
    private static final float TICK_MS = 1000f / 60f;
    private static final int MAX_STEPS = 12;
    /** 单帧最多补到 200ms，超出的部分直接丢（避免卡顿后「瞬移」） */
    private static final float MAX_DT_MS = 200f;
    /** 物理速度倍率（用户在设置页手调，见 Prefs.getSpeedScale） */
    private static volatile float sSpeedScale = 1f;

    // ===== 窗口 =====
    private final WindowManager wm;

    // ===== 尺寸 / 地面（可随旋转变化） =====
    private int petSize;
    private int displayW;
    private int groundY;

    // ===== 键盘（用户 m06885）：打字时地面抬到键盘上沿 =====
    /** 输入法顶边（屏幕坐标）；收起时是 Integer.MAX_VALUE。静态是因为键盘状态对三只宠物共通 */
    private static volatile int sImeTop = Integer.MAX_VALUE;
    /** 用户在校准页里拖出来的落位（屏幕 y）；-1 = 没校准，沿用自动测到的键盘上沿 */
    private static volatile int sImeLine = -1;
    /** 当前是不是横屏（用户 m07556：只要是横屏就不显示） */
    private static volatile boolean sLandscape = false;
    /** 用户 m09038：这块键盘现在属于哪个前台应用。换应用时用它识别「上一个应用残留的键盘窗口」 */
    static String sKbPkg = null;
    /** 这次冒出来的键盘是不是「在另一个应用里」——是的话不抬精灵（那通常是残留窗口） */
    static volatile boolean sImeSameApp = false;
    /** 上一次键盘线变化时记下的位置与时刻：用于识别「刚收起、原样又冒出来」的残报 */
    static volatile int sReleasedTop = 0;
    static volatile long sReleasedAt = 0L;
    /** 本只宠物当前认的键盘顶边 */
    private int imeTop = Integer.MAX_VALUE;

    // ===== 校准模式（v3.34，用户 m00776）=====
    // 「不用单独整个参照，直接把桌宠召唤出来，改高度实时反馈，准线也不需要了」
    // 校准页打开期间进入校准态：桌宠不再乱走、不受「刚弹出来/收起」那些规则干扰，
    // 脚底永远贴着校准线；用户直接按住桌宠上下拖，拖到哪它的脚底就是哪，
    // 松手那一刻的脚底 y 就是落位（由 CalibListener 回给校准页落盘）。
    public interface CalibListener {
        /** 拖动中回显：脚底现在在屏幕 y（只回显，不落盘） */
        void onCalibDrag(int footY);

        /** 松手：这个脚底 y 就是用户要的落位 */
        void onCalibDrop(int footY);
    }

    private static volatile CalibListener sCalibListener = null;
    private static volatile boolean sCalibMode = false;
    /** 校准态下三只共用的脚底（屏幕 y）；-1 表示还没定 */
    private static volatile int sCalibFoot = -1;

    // ===== 贴图 =====
    private Bitmap sheet;   // 已预缩放：宽 = frameCount × petSize，高 = petSize
    private int frameCount = 1;
    private int frameIndex = 0;

    // ===== 时钟 =====
    private long lastTickMs = 0L;
    private float accumMs = 0f;
    private long animMs = 0L;

    // ===== 物理（屏幕坐标 = 窗口坐标） =====
    private float x, y;
    private float vx = 0f, vy = 0f;
    private boolean onFloor = true;
    private boolean touching = false;
    /** 踩在哪只精灵头上（null = 地面）。用户 m07021「精灵能落在其他精灵头上」 */
    private PetView carrier = null;

    // ===== 闲逛 AI =====
    private long nextActionAt = 0L;

    // ===== 手势 =====
    private float lastRawX = 0f, lastRawY = 0f;
    private long lastMoveT = 0L;
    private boolean moved = false;
    private float throwVx = 0f, throwVy = 0f;

    // ===== 绘制 =====
    private final Paint paint = new Paint();
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private boolean lastFlip = false;
    private boolean drawnOnce = false;

    // ===== 素材来源（旋转后按新尺寸重新准备） =====
    private String dir = null, file = null;

    /** 预缩放后的雪碧图（帧宽 = petSize） */
    public static final class Sheet {
        public final Bitmap bmp;
        public final int frameCount;
        Sheet(Bitmap b, int n) { bmp = b; frameCount = Math.max(1, n); }
    }

    public PetView(Context ctx, InsetMetrics m, int petSize, float x, float y, Sheet s) {
        super(ctx);
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        this.petSize = petSize;
        this.displayW = m.displayW;
        this.groundY = m.groundY;
        this.imeTop = sImeTop;   // 起窗口时键盘可能已经开着
        // 起窗口时如果已经是横屏，新窗口要直接是隐藏态（否则 setLandscapeAll 的早退会漏掉它）
        if (sLandscape) setVisibility(View.GONE);
        this.x = x;
        this.y = y;
        if (s != null) {
            this.sheet = s.bmp;
            this.frameCount = s.frameCount;
        }
        paint.setFilterBitmap(false);
        paint.setAntiAlias(false);
        paint.setDither(false);
        setBackgroundColor(Color.TRANSPARENT);
        setFocusable(false);
    }

    // ===== 多宠物登记 =====
    public static void resetPets() { ALL_PETS.clear(); }

    public static void registerPet(PetView v) { ALL_PETS.add(v); }

    /** 设置物理速度倍率（0.5~2.0），立即对三只生效 */
    public static void setSpeedScale(float s) {
        if (s < 0.5f) s = 0.5f;
        if (s > 2f) s = 2f;
        sSpeedScale = s;
    }

    public static float speedScale() { return sSpeedScale; }

    public static void unregisterPet(PetView v) { ALL_PETS.remove(v); }

    // ===== 键盘（用户 m06885）：打字时精灵跳到键盘上沿站着 =====

    /**
     * 输入法顶边变化（由 ImeWatcher 调进来）。
     * @param top 键盘上沿的屏幕 y 坐标；收起时传 Integer.MAX_VALUE
     */
    public static void setImeTopAll(int top) {
        // 用户 m09038：记录「键盘线刚才在哪、什么时候变的」。
        // 键盘收起后再冒出一个几乎同高度的键盘，多半是输入法窗口的残影，
        // 不应该把精灵重新抬上去（QQ 里收起键盘后「瞬移回去再掉一次」就是它）。
        // 记录「刚刚收起时键盘线在哪」：收起那一刻记，下一次再冒出来才能比对位置。
        // （如果记在「弹出时」，等键盘真收起时这份记录就被清掉了，比对永远失效。）
        if (top == Integer.MAX_VALUE && sImeTop != Integer.MAX_VALUE) {
            sReleasedTop = sImeTop;
            sReleasedAt = System.currentTimeMillis();
        }
        sImeTop = top;
        // 用户 m07160：落位以「校准页里拖出来的线」为准；没校准才用自动测到的键盘上沿
        int line = sImeLine;
        final int eff = (top == Integer.MAX_VALUE) ? Integer.MAX_VALUE : (line > 0 ? line : top);
        PetView[] arr = ALL_PETS.toArray(new PetView[0]);
        for (PetView p : arr) {
            try {
                p.onImeChanged(eff);
            } catch (Throwable t) {
                Log.e(TAG, "onImeChanged failed", t);
            }
        }
    }

    /** 设置键盘落位（屏幕 y；-1 = 回到自动）。用户 m07160 的校准页保存时调用 */
    public static void setImeLineAll(int lineY) {
        sImeLine = lineY;
        setImeTopAll(sImeTop);   // 立即按新落位重算（键盘开着就当场移动，走着就当场落下）
    }

    // ===== 校准模式（v3.34，用户 m00776）=====

    public static boolean isCalibMode() { return sCalibMode; }

    /** 校准态下三只共用的脚底 y（屏幕坐标）；-1 = 还没定 */
    public static int calibFoot() { return sCalibFoot; }

    /** 当前生效的键盘落位（屏幕 y）；-1 = 没校准，走自动 */
    public static int imeLineNow() { return sImeLine; }

    /** 当前量到的键盘上沿；收起 = Integer.MAX_VALUE */
    public static int imeTopNow() { return sImeTop; }

    /**
     * 进入/退出校准态。
     * 进入后：三只都不再自己走、不再受重力/键盘抬落规则影响，
     * 脚底统一贴在 sCalibFoot 这条线上，只有用户手指能把它们上下拖。
     */
    public static void setCalibMode(boolean on, CalibListener l) {
        sCalibMode = on;
        sCalibListener = l;
        if (!on) {
            sCalibFoot = -1;
            // 退出校准：按当前落位回到正常状态（键盘开着就站在落位上，没开就回地面）
            for (PetView p : ALL_PETS.toArray(new PetView[0])) {
                try {
                    p.leaveCalib();
                } catch (Throwable t) {
                    Log.w(TAG, "leaveCalib failed", t);
                }
            }
        }
    }

    /** 把三只的脚底统一放到这条屏幕 y 上（落盘前的实时反馈） */
    public static void setCalibFootAll(int footY) {
        if (footY <= 0) return;
        sCalibFoot = footY;
        for (PetView p : ALL_PETS.toArray(new PetView[0])) {
            try {
                p.applyCalibFoot(footY);
            } catch (Throwable t) {
                Log.w(TAG, "applyCalibFoot failed", t);
            }
        }
    }

    /** 进入校准：脚底贴到 footY（屏幕 y），停掉一切自主运动 */
    public void enterCalib(int footY) {
        touching = false;
        moved = false;
        carrier = null;
        vx = 0f;
        vy = 0f;
        throwVx = 0f;
        throwVy = 0f;
        walkLeft = 0f;
        walkVx = 0f;
        onFloor = false;
        applyCalibFoot(footY);
    }

    /** 校准中每帧把脚底钉在校准线上 */
    private void applyCalibFoot(int footY) {
        float f = footY - petSize;
        // 上面能顶到屏幕顶，下面最多到「地面」（再往下就是导航栏，没有意义）
        float max = groundY - petSize;
        if (max < 0f) max = 0f;
        y = clamp(f, 0f, max);
        vy = 0f;
        vx = 0f;
        syncWindow();
    }

    /** 退出校准：回到正常物理状态（键盘开着就站在落位上，否则站回地面） */
    private void leaveCalib() {
        touching = false;
        carrier = null;
        vx = 0f;
        vy = 0f;
        walkLeft = 0f;
        walkVx = 0f;
        onFloor = true;
        y = floorLine() - petSize;
        if (y < 0f) y = 0f;
        nextWalkAt = System.currentTimeMillis() + 700;   // 别一退出就立刻到处走
        syncWindow();
    }

    /** 每只宠物自己的处理：地面抬高就跳一下，落到键盘上沿 */
    private void onImeChanged(int top) {
        int oldTop = imeTop;
        if (oldTop == top) return;
        imeTop = top;
        if (sCalibMode) {
            // 校准态：键盘弹起/收起只更新量到的上沿，绝不挪动精灵
            // （否则用户一边弹键盘一边拖，位置会被系统抢走）
            return;
        }
        int oldLine = Math.min(groundY, oldTop);
        int newLine = Math.min(groundY, imeTop);
        if (newLine < oldLine) {
            // 键盘弹出来了：地面抬升
            // 用户 m09038：如果这块键盘属于「另一个应用」（上一个应用残留的窗口），
            // 站着的那只不接受这次抬升，否则换应用时精灵会莫名其妙瞬移回键盘高度。
            if (onFloor && !sImeSameApp) {
                imeTop = Integer.MAX_VALUE;
                return;
            }
            float f = newLine - petSize;
            if (y > f) y = f;                  // 已经掉到键盘后面了 → 先抬回键盘上面
            if (onFloor) {                     // 站着的话跳一下，看起来是「跳上去」
                onFloor = false;
                vy = -PetData.IME_HOP_VY;
            } else if (y >= f) {
                return;                        // 正在下落且在键盘上方 → 交给重力，落到键盘上自然接住
            } else {
                onFloor = true;                // 已经在键盘线上了 → 直接站住（空中接住）
                vy = 0f;
            }
            syncWindow();
        } else if (newLine > oldLine) {
            // 键盘收起：站立中的那只失去支撑，和拖拽松手一样只受重力（加速度才一致）
            if (onFloor && carrier == null) {
                onFloor = false;
                vy = 0f;
            }
        }
    }

    /** 当前脚下的地面线（屏幕 y 坐标）：键盘在时是键盘上沿，否则是导航栏上沿 */
    private int floorLine() {
        return Math.min(groundY, imeTop);
    }

    /** 由 PetTicker 每帧调用一次 */
    /** 用户 m07556：横屏时整个不显示（竖屏回来立刻恢复，位置不丢） */
    static void setLandscapeAll(boolean land) {
        if (sLandscape == land) return;
        sLandscape = land;
        for (PetView p : ALL_PETS.toArray(new PetView[0])) {
            try {
                p.setVisibility(land ? View.GONE : View.VISIBLE);
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, "landscape=" + land);
    }

    static boolean isLandscape() {
        return sLandscape;
    }

    static void tickAll(long nowMs, long dtMs) {
        if (sLandscape) return;   // 横屏藏着时不空转

        // 复制一份，避免 tick 中增删导致 ConcurrentModificationException
        PetView[] arr = ALL_PETS.toArray(new PetView[0]);
        for (PetView p : arr) {
            try {
                p.tick(nowMs, dtMs);
            } catch (Throwable t) {
                Log.e(TAG, "tick failed", t);
            }
        }
    }

    public boolean isTouching() { return touching; }

    public int getPetSize() { return petSize; }

    // ===== 素材准备（后台线程调用，返回后 post 到主线程 swap） =====
    public static Sheet prepareSheet(Context ctx, String dirName, String fileName, int petSize) {
        Bitmap raw = null;
        try (InputStream is = ctx.getAssets().open("sheets/" + dirName + "/" + fileName)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(is, null, o);
            int fullW = o.outWidth, fullH = o.outHeight;
            if (fullW <= 0 || fullH <= 0) return null;
            int frames = Math.max(1, fullW / PetData.FRAME_W);

            // 采样到「不小于目标宽」的最小尺寸，再由 createScaledBitmap 精确缩放
            int targetW = frames * petSize;
            int sample = 1;
            while (fullW / (sample * 2) >= targetW) sample *= 2;

            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream is2 = ctx.getAssets().open("sheets/" + dirName + "/" + fileName)) {
                raw = BitmapFactory.decodeStream(is2, null, o2);
            }
            if (raw == null) return null;

            Bitmap scaled = Bitmap.createScaledBitmap(raw, targetW, petSize, false);
            if (scaled != raw) raw.recycle();
            return new Sheet(scaled, frames);
        } catch (Throwable t) {
            Log.w(TAG, "prepareSheet failed: " + dirName + "/" + fileName, t);
            if (raw != null && !raw.isRecycled()) raw.recycle();
            return null;
        }
    }

    /** 记录素材来源，供旋转后按新尺寸重建 */
    public void setSource(String dirName, String fileName) {
        this.dir = dirName;
        this.file = fileName;
    }

    /** 热替换贴图（随机换表情） */
    public void swapSheet(Sheet s) {
        if (s == null) return;
        if (sheet != null && !sheet.isRecycled() && sheet != s.bmp) sheet.recycle();
        sheet = s.bmp;
        frameCount = s.frameCount;
        frameIndex = 0;
        invalidate();
    }

    /**
     * 屏幕指标变化（旋转 / 分屏 / 导航模式切换 / 尺寸变化）：
     * 重新设置尺寸与地面，按新尺寸重排窗口
     */
    public void applyMetrics(InsetMetrics m, int newPetSize, Sheet resealed) {
        this.petSize = newPetSize;
        this.displayW = m.displayW;
        this.groundY = m.groundY;
        if (imeTop > groundY) imeTop = Integer.MAX_VALUE;   // 键盘线在地面下面 = 旧数据，丢掉
        if (resealed != null) {
            if (sheet != null && !sheet.isRecycled() && sheet != resealed.bmp) sheet.recycle();
            sheet = resealed.bmp;
            frameCount = resealed.frameCount;
            frameIndex = 0;
        }
        // 站在地面上的（或本来就在地面附近）重新贴回地面
        if (sCalibMode && sCalibFoot > 0) {
            // 校准态里屏幕几何变了（旋转/分屏）：保持在校准脚底上，别把精灵踢回地面
            float f = sCalibFoot - petSize;
            float max = groundY - petSize;
            if (max < 0f) max = 0f;
            y = clamp(f, 0f, max);
        } else {
            y = floorLine() - petSize;
            onFloor = true;
            vy = 0f;
        }
        if (x > displayW - petSize) x = Math.max(0, displayW - petSize);
        if (x < 0) x = 0;

        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) getLayoutParams();
            if (lp != null) {
                lp.width = petSize;
                lp.height = petSize;
                lp.x = Math.round(x);
                lp.y = Math.round(y);
                wm.updateViewLayout(this, lp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyMetrics layout failed", t);
        }
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(petSize, petSize);
    }

    // ===== 手势 =====

    /** 上一次「轻点抬手」的时间，用来识别双击（用户 m07556） */
    private long lastTapUpMs = 0;
    /** 走路的目标速度与「下一次决定走/歇」的时间（用户 m08000） */
    private float walkVx = 0f;
    private long nextWalkAt = 0L;
    /** 这一次还要走多少 px（0 = 没在走）与方向；用户 m08070：改成「触发一次走固定长度」 */
    private float walkLeft = 0f;
    private float walkDir = 1f;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touching = true;
                moved = false;
                carrier = null;
                lastRawX = e.getRawX();
                lastRawY = e.getRawY();
                lastMoveT = System.currentTimeMillis();
                vx = 0;
                vy = 0;
                throwVx = 0;
                throwVy = 0;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - lastRawX;
                float dy = e.getRawY() - lastRawY;
                long t = System.currentTimeMillis();
                long dtms = Math.max(1, t - lastMoveT);
                lastRawX = e.getRawX();
                lastRawY = e.getRawY();
                lastMoveT = t;
                if (Math.abs(dx) > 4f || Math.abs(dy) > 4f) moved = true;
                throwVx = dx / dtms * 1000f;
                throwVy = dy / dtms * 1000f;
                if (sCalibMode) {
                    // 校准态：只上下拖，x 锁死不动；上界放在「地面」而不是 floorLine()，
                    // 否则把线拖到上半屏时，clamp 的上界又跟着线走，会自己把自己顶住拖不动。
                    float maxY = groundY - petSize;
                    if (maxY < 0f) maxY = 0f;
                    y = clamp(y + dy, 0f, maxY);
                    onFloor = false;
                    syncWindow();
                    int foot = Math.round(y + petSize);
                    setCalibFootAll(foot);        // 三只一起走，看到的就是一条整体在动
                    CalibListener l = sCalibListener;
                    if (l != null) {
                        try {
                            l.onCalibDrag(foot);
                        } catch (Throwable err) {
                            Log.w(TAG, "onCalibDrag failed", err);
                        }
                    }
                    return true;
                }
                x = clamp(x + dx, 0, displayW - petSize);
                y = clamp(y + dy, 0, floorLine() - petSize);
                onFloor = (y >= floorLine() - petSize - 0.01f);
                syncWindow();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (touching) {
                    touching = false;
                    if (sCalibMode) {
                        // 校准态松手：不做甩出、不做双击跳，只把脚底位置报回去
                        vx = 0;
                        vy = 0;
                        throwVx = 0;
                        throwVy = 0;
                        onFloor = false;
                        CalibListener l = sCalibListener;
                        if (l != null) {
                            try {
                                l.onCalibDrop(Math.round(y + petSize));
                            } catch (Throwable t) {
                                Log.w(TAG, "onCalibDrop failed", t);
                            }
                        }
                        return true;
                    }
                    if (moved) {
                        vx = clampSpeed(throwVx);      // 甩出
                        vy = clampSpeed(throwVy);
                        onFloor = false;
                    } else {
                        // 轻点：不跳（用户 m06720 反馈「点按后精灵轻微上浮」）；
                        // 双击才跳（用户 m07556：「双击精灵后精灵跳起来」）
                        vx = 0;
                        vy = 0;
                        onFloor = (y >= floorLine() - petSize - 0.01f);
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastTapUpMs <= PetData.DOUBLE_TAP_MS) {
                            // 二连击：跳一下
                            lastTapUpMs = 0;
                            vy = PetData.JUMP_VY_MIN
                                    + RND.nextFloat() * (PetData.JUMP_VY_MAX - PetData.JUMP_VY_MIN);
                            onFloor = false;
                            Log.i(TAG, "double tap -> jump vy=" + Math.round(vy));
                        } else {
                            lastTapUpMs = nowMs;
                        }
                    }
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    // ===== 主循环：固定步长若干步 + 提交窗口位置 + 决定是否重绘 =====
    private void tick(long nowMs, long dtMs) {
        if (lastTickMs == 0L) {
            lastTickMs = nowMs;
            return;
        }
        lastTickMs = nowMs;

        if (touching) {
            accumMs = 0f;
            animMs += dtMs;
        } else if (sCalibMode) {
            // 校准态：不跑物理（不走路、不下落、不互相压），只推进表情帧
            accumMs = 0f;
            animMs += dtMs;
        } else {
            accumMs += Math.min(dtMs, MAX_DT_MS) * sSpeedScale;
            int steps = 0;
            while (accumMs >= TICK_MS && steps < MAX_STEPS) {
                step(TICK_MS / 1000f, nowMs);
                accumMs -= TICK_MS;
                steps++;
            }
            if (steps >= MAX_STEPS) accumMs = 0f;   // 追不上就丢弃，别雪崩
            // 用户 m08000：动画时钟必须用**原始 dt**，倍速只影响 accumMs（物理推进），
            // 否则调快倍速时表情动画、走路动画会跟着变快。
            animMs += dtMs;
        }

        // 动画帧：与物理时钟完全解耦
        int fi = (int) ((animMs / PetData.FRAME_MS) % frameCount);
        if (fi < 0) fi = 0;
        if (fi != frameIndex) {
            frameIndex = fi;
            invalidate();
        }

        syncWindow();

        // 朝向变化要重绘（水平翻转）
        boolean flip = vx > 1f;
        if (flip != lastFlip || !drawnOnce) {
            lastFlip = flip;
            invalidate();
        }
    }

    /** 一个固定步长的物理推进 */
    private void step(float h, long nowMs) {
        // 用户 m08000：「加个在底部自己走路的机制，跟 exe 差不多那种」
        if (PetData.AUTO_WANDER) walk(h, nowMs);

        // 踩在别的精灵头上：跟着对方的头顶走，对方跑掉了就掉下去
        if (carrier != null) {
            if (!horizOverlap(carrier, 6) || ALL_PETS.indexOf(carrier) < 0) {
                carrier = null;
                onFloor = false;
            } else {
                y = carrier.y - petSize;
                vy = 0f;
                vx *= 0.9f;
                onFloor = true;
                x = clamp(x + vx * h, 0, displayW - petSize);
                syncWindow();
                return;
            }
        }

        vy = Math.min(vy + PetData.GRAVITY * h, 4000f);
        vx *= PetData.FRICTION;

        float oldBottom = y + petSize;
        x += vx * h;
        y += vy * h;
        float newBottom = y + petSize;

        // 会被跨过的支撑面：地面线（导航栏/键盘）或别的精灵头顶，取最高的那个
        int groundLine = floorLine();
        float bestLine = Float.MAX_VALUE;
        PetView bestOwner = null;

        if (vy >= 0 && oldBottom <= groundLine + 1f && newBottom >= groundLine) {
            bestLine = groundLine;
        }
        for (PetView o : ALL_PETS) {
            if (o == this) continue;
            if (!horizOverlap(o, 6)) continue;
            if (vy < 0) continue;                       // 上升时从下面穿过去
            if (oldBottom > o.y + 1f) continue;         // 起点就在对方头顶下面
            if (newBottom < o.y) continue;              // 这一帧还没落到他头上
            if (o.y < bestLine) { bestLine = o.y; bestOwner = o; }
        }

        if (bestLine < Float.MAX_VALUE) {
            y = bestLine - petSize;
            onFloor = true;
            if (vy > 0) {
                if (Math.abs(vy) < PetData.MIN_BOUNCE) {
                    vy = 0;
                } else {
                    vy = -vy * 0.4f;
                    onFloor = false;
                }
                vx *= PetData.FLOOR_DAMP;
            }
            carrier = (bestOwner != null && onFloor) ? bestOwner : null;
        } else if (y >= groundLine - petSize) {
            y = groundLine - petSize;
            onFloor = true;
            carrier = null;
            if (vy > 0) vy = Math.abs(vy) < PetData.MIN_BOUNCE ? 0 : -vy * 0.4f;
        }

        // 左右墙
        if (x < 0) { x = 0; vx = Math.abs(vx) * PetData.WALL_DAMP; }
        if (x > displayW - petSize) { x = displayW - petSize; vx = -Math.abs(vx) * PetData.WALL_DAMP; }

        // 顶部
        if (y < 0) { y = 0; vy = Math.abs(vy) * 0.5f; }

        collide();
    }

    /** 闲逛 AI：随机 走动 / 小跳 / 休息（静止时才发起） */
    /**
     * 贴地自己走（用户 m08000：「跟 exe 差不多那种」）
     *  - 只在「站在地面/平台」且没被按住、没踩在别人头上时走；
     *  - 每帧把 vx 拉回目标速度，抵消 step() 里的摩擦，走起来是匀速而不是滑一段；
     *  - 撞到屏幕左右边自动回头；
     *  - 走一阵子随机歇一会儿（歇的时候原地播动画）。
     */
    private void walk(float h, long now) {
        if (sCalibMode) { walkLeft = 0f; walkVx = 0f; vx = 0f; return; }   // 校准态：一步都不许走
        if (touching || carrier != null) { walkLeft = 0f; walkVx = 0f; return; }
        if (!onFloor) {                                 // 空中/被扔掉时不管横向
            walkLeft = 0f;
            walkVx = 0f;
            // 落地后先站一会儿再走，别把甩出去的惯性立刻抹平
            nextWalkAt = Math.max(nextWalkAt, now + 350);
            return;
        }

        // 正在走：走完既定距离就停（用户 m08070：「每次移动固定长度」，不要走特别久）
        if (walkLeft > 0f) {
            if (x <= 0.5f && walkDir < 0f) walkDir = 1f;              // 到边直接回头，把剩下的距离走完
            else if (x >= displayW - petSize - 0.5f && walkDir > 0f) walkDir = -1f;
            float speed = PetData.WALK_MIN + RND.nextFloat() * (PetData.WALK_MAX - PetData.WALK_MIN);
            walkVx = walkDir * speed;
            walkLeft -= speed * h;
            if (walkLeft <= 0f) {
                walkLeft = 0f;
                walkVx = 0f;
                vx = 0f;
                nextWalkAt = now + PetData.REST_MIN_MS
                        + RND.nextInt((int) (PetData.REST_MAX_MS - PetData.REST_MIN_MS));
            }
            vx = walkVx;                                 // 每帧回写，抵消摩擦
            return;
        }

        // 歇着：到点了掷一次骰子，决定走一小段还是继续歇
        if (now >= nextWalkAt) {
            if (RND.nextInt(100) < PetData.WALK_CHANCE) {
                float room = Math.max(displayW - petSize, 1f);
                float want = PetData.WALK_STEP_MIN
                        + RND.nextFloat() * (PetData.WALK_STEP_MAX - PetData.WALK_STEP_MIN);
                walkDir = (RND.nextBoolean() ? 1f : -1f);
                // 那一侧不够就走另一边（两边都不够就按剩下的走）
                if (walkDir < 0f && x < want * 0.6f) walkDir = 1f;
                else if (walkDir > 0f && room - x < want * 0.6f) walkDir = -1f;
                walkLeft = Math.min(want, room);
            } else {
                walkVx = 0f;
                nextWalkAt = now + 1500 + RND.nextInt(3000);   // 歇久一点，走路概率自然就低
            }
        }
    }

    // ===== 碰撞（与旧版一致，尺寸/边界改用实例字段） =====
    private void collide() {
        for (PetView other : ALL_PETS) {
            if (other == this) continue;
            if (other == carrier || other.carrier == this) continue;   // 踩头关系不当作撞车
            if (!overlaps(other)) continue;
            if (touching || other.touching) {
                PetView dragged = touching ? this : other;
                PetView pushed = touching ? other : this;
                pushOut(dragged, pushed);
            } else {
                bounceApart(this, other);
            }
        }
    }

    private void pushOut(PetView dragged, PetView pushed) {
        if (pushed.x > dragged.x) {
            pushed.x = dragged.x + dragged.petSize + 1;
            pushed.vx = Math.abs(pushed.vx) * 0.5f + 80f;
        } else {
            pushed.x = dragged.x - pushed.petSize - 1;
            pushed.vx = -Math.abs(pushed.vx) * 0.5f - 80f;
        }
        pushed.x = clamp(pushed.x, 0, displayW - pushed.petSize);
        if (pushed.y > pushed.floorLine() - pushed.petSize) pushed.y = pushed.floorLine() - pushed.petSize;
    }

    private void bounceApart(PetView a, PetView b) {
        float aCenter = a.x + a.petSize / 2f;
        float bCenter = b.x + b.petSize / 2f;
        boolean aLeft = aCenter < bCenter;
        float overlap = aLeft ? (a.x + a.petSize) - b.x : (b.x + b.petSize) - a.x;
        if (overlap <= 0) return;

        if (aLeft) { a.x -= overlap / 2f; b.x += overlap / 2f; }
        else { b.x -= overlap / 2f; a.x += overlap / 2f; }

        a.vx = aLeft ? -Math.abs(a.vx) * 0.8f : Math.abs(a.vx) * 0.8f;
        b.vx = aLeft ? Math.abs(b.vx) * 0.8f : -Math.abs(b.vx) * 0.8f;
        if (Math.abs(b.vx) < 20f) {
            b.vx = aLeft ? Math.abs(a.vx) * 0.4f : -Math.abs(a.vx) * 0.4f;
        }
        a.x = clamp(a.x, 0, displayW - a.petSize);
        b.x = clamp(b.x, 0, displayW - b.petSize);
    }

    private boolean overlaps(PetView o) {
        return x < o.x + o.petSize && x + petSize > o.x
                && y < o.y + o.petSize && y + petSize > o.y;
    }

    /** 水平方向重叠宽度是否 >= minPx（踩头判定用） */
    private boolean horizOverlap(PetView o, int minPx) {
        float l = Math.max(x, o.x);
        float r = Math.min(x + petSize, o.x + o.petSize);
        return r - l >= minPx;
    }

    // ===== 绘制：预缩放贴图直接贴，无滤波 =====
    @Override
    protected void onDraw(Canvas canvas) {
        drawnOnce = true;
        if (sheet == null || sheet.isRecycled()) return;
        int fw = sheet.getWidth() / frameCount;
        if (fw <= 0) return;
        int left = frameIndex * fw;
        srcRect.set(left, 0, left + fw, sheet.getHeight());
        dstRect.set(0, 0, petSize, petSize);

        if (lastFlip) {
            canvas.save();
            canvas.scale(-1f, 1f, petSize / 2f, 0f);
            canvas.drawBitmap(sheet, srcRect, dstRect, paint);
            canvas.restore();
        } else {
            canvas.drawBitmap(sheet, srcRect, dstRect, paint);
        }
    }

    // ===== 窗口跟随 =====
    private void syncWindow() {
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) getLayoutParams();
            if (lp == null) return;
            int ix = Math.round(x);
            int iy = Math.round(y);
            if (ix == lp.x && iy == lp.y && lp.width == petSize) return;
            lp.x = ix;
            lp.y = iy;
            lp.width = petSize;
            lp.height = petSize;
            wm.updateViewLayout(this, lp);
        } catch (Throwable t) {
            Log.w(TAG, "updateViewLayout failed", t);
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private float clampSpeed(float v) {
        return clamp(v, -PetData.MAX_SPEED, PetData.MAX_SPEED);
    }

    /** 兼容旧调用：直接解码原始雪碧图（不再用于渲染） */
    public static Bitmap loadSheet(Context ctx, String dirName, String fileName) {
        try (InputStream is = ctx.getAssets().open("sheets/" + dirName + "/" + fileName)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            Log.w(TAG, "loadSheet failed: sheets/" + dirName + "/" + fileName, e);
            return null;
        }
    }
}
