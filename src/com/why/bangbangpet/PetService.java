package com.why.bangbangpet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 邦邦桌宠 · 前台悬浮窗服务（v3.3：真实地面 + 后台解码 + 旋转全量刷新）
 *
 * 与 v3.2 的关键区别：
 *  1. 地面来自 InsetMetrics（导航栏上沿），不再用 DisplayMetrics.heightPixels 硬编码；
 *  2. 贴图在后台线程解码 / 预缩放，主线程只 addView 与 swapSheet；
 *  3. 旋转 / 分屏 / 导航模式切换 → 重算指标 + 按新尺寸重建贴图 → applyMetrics 重新贴地；
 *  4. 由 PetTicker 统一驱动物理，服务不再各自 postFrameCallback。
 */
public class PetService extends Service {

    private static final String TAG = "BangBangPet";
    private static final String CHANNEL_ID = "pet_overlay";
    private static final int NOTIF_ID = 1001;
    /** 设置页改完地面微调后，用这个 action 让服务就地重新贴地 */
    public static final String ACTION_REFRESH = "com.why.bangbangpet.REFRESH";
    /** 用户 m07465：点「启动桌宠」时先关掉现有的再起一次 */
    public static final String ACTION_RESTART = "com.why.bangbangpet.RESTART";
    /**
     * 设置页点了某只角色换表情（v3.32，用户 m00416）：只换这一只，不重建全部窗口。
     * 附带 extra {@link #EXTRA_CHAR} = 角色下标。
     */
    public static final String ACTION_EXPR = "com.why.bangbangpet.EXPR";
    public static final String EXTRA_CHAR = "char";
    /**
     * 校准态开关（v3.34，用户 m00776）：校准页打开时让真实桌宠进入「站着让你拖」的状态，
     * 关掉时退出校准、按当前落位回到正常。
     * 附带 extra {@link #EXTRA_CALIB_ON} = true / false。
     */
    public static final String ACTION_CALIB = "com.why.bangbangpet.CALIB";
    public static final String EXTRA_CALIB_ON = "calib_on";


    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    private WindowManager wm;
    private final List<PetView> pets = new ArrayList<>();
    private final List<Integer> petCharIdx = new ArrayList<>();
    private final List<String[]> petSources = new ArrayList<>();   // {dir, file}

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private ExecutorService io;
    private DisplayManager displayManager;
    private InsetMetrics metrics;

    /** 刷新代次：避免旋转连发时旧任务覆盖新结果 */
    private int generation = 0;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            handler.post(() -> {
                // 用户 m09038 采纳的版本不再无条件清键盘线：显示几何变了以后由下一次轮询重新量，
                // 过早清空会让精灵在旋转瞬间先掉一次再被抬回来。
                PetService.this.applyOrientation();
                PetService.this.refreshMetrics(false);
            });
        }
    };

    /** 挂上 8 秒换表情的定时器（重复调用安全：先摘再挂） */
    private void ensureRandomTask() {
        handler.removeCallbacks(randomExprTask);
        handler.postDelayed(randomExprTask, PetData.RANDOM_EXPR_INTERVAL_MS);
        Log.i(TAG, "random expression task armed, on=" + Prefs.isRandomExpr(this));
    }

    private final Runnable randomExprTask = new Runnable() {
        @Override
        public void run() {
            if (Prefs.isRandomExpr(PetService.this)) {
                randomizeExprs();
            }
            handler.postDelayed(this, PetData.RANDOM_EXPR_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        Prefs.wipeLegacy(this);
        PetView.setSpeedScale(Prefs.getSpeedScale(this));   // 用户手调的速度倍率
        PetView.setImeLineAll(Prefs.getImeLine(this));      // 用户校准的键盘落位（m07160）
        ensureRandomTask();                                 // 服务一建起来就挂上，不依赖哪个入口
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        io = Executors.newSingleThreadExecutor();
        applyOrientation();   // 用户 m07556：横屏就不显示，竖屏恢复

        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, handler);
        }
        // 无障碍开关变了就换窗口层级（用户 m07338：横屏看视频/打游戏时桌宠被盖住）
        handler.postDelayed(typeWatch, 1500);
        Log.i(TAG, "PetService created");
    }

    private final Runnable typeWatch = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                syncWindowType();
            } catch (Throwable t) {
                Log.w(TAG, "syncWindowType failed", t);
            }
            handler.postDelayed(this, 1500);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIF_ID, buildNotification());
        // 用户 m07465：设置页点「启动桌宠」= 先关掉现有桌宠，再重新创建一次
        if (intent != null && ACTION_RESTART.equals(intent.getAction())) {
            restartPets();
            ensureRandomTask();   // 用户 m07669：以前这里早退，定时器根本没挂上
            return START_STICKY;
        }
        // 设置页改完「地面微调」发 ACTION_REFRESH：就地重新贴地，不用重启服务
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            PetView.setSpeedScale(Prefs.getSpeedScale(this));
            PetView.setImeLineAll(Prefs.getImeLine(this));
            refreshMetrics(true);
            ensureRandomTask();
            return START_STICKY;
        }
        // 设置页手动改了某只角色的表情：只热替换那一只的贴图（用户 m00416）
        if (intent != null && ACTION_EXPR.equals(intent.getAction())) {
            applyExprTo(intent.getIntExtra(EXTRA_CHAR, -1));
            ensureRandomTask();
            return START_STICKY;
        }
        // 校准页打开/关闭：让真实桌宠进入或退出「站着让你拖」状态（v3.34，用户 m00776）
        if (intent != null && ACTION_CALIB.equals(intent.getAction())) {
            boolean on = intent.getBooleanExtra(EXTRA_CALIB_ON, false);
            applyCalibMode(on);
            ensureRandomTask();
            return START_STICKY;
        }
        if (pets.isEmpty() && !spawnPending) {
            spawnPets();
        }
        ensureRandomTask();
        return START_STICKY;
    }

    private boolean spawnPending = false;
    /** 当前浮动窗口层级：普通应用悬浮层，或（无障碍开启时）无障碍悬浮层（能压在全屏视频/游戏上面） */
    private int windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    /** 无障碍悬浮层能不能用：第一次 addView 失败就永远回退到普通悬浮层（有的 ROM 不给这个层级） */
    private boolean accessibilityOverlayOk = true;

    /** 宠物尺寸按「屏幕短边」算：横屏时不会突然变得巨大 */
    private int petSizeFor(int displayWidth, int displayHeight) {
        int shortSide = Math.min(displayWidth, displayHeight);
        return Math.max(PetData.MIN_PET_SIZE,
                (int) (shortSide / PetData.SIZE_BASE * PetData.SIZE_RATIO));
    }

    /** 生成宠物：选中角色 1~3 只，横排居中，脚底贴真实地面（导航栏上沿） */
    private void spawnPets() {
        spawnPending = true;
        windowType = desiredType();   // 无障碍开着就用无障碍层，能盖住全屏应用（用户 m07338 横屏看视频被盖）
        final InsetMetrics m = InsetMetrics.query(this, Prefs.getGroundOffset(this));
        metrics = m;
        final int size = petSizeFor(m.displayW, m.displayH);

        List<Integer> chosen = new ArrayList<>();
        for (int i = 0; i < PetData.CHARACTERS.length; i++) {
            if (Prefs.isEnabled(this, i)) chosen.add(i);
        }
        if (chosen.isEmpty()) chosen.add(0);

        final List<Integer> chosenF = chosen;
        io.execute(() -> {
            List<PetView.Sheet> sheets = new ArrayList<>();
            List<String> files = new ArrayList<>();
            for (int idx : chosenF) {
                String file = PetData.EXPR_FILES[Prefs.getExpr(this, idx)];
                files.add(file);
                sheets.add(PetView.prepareSheet(this, PetData.CHAR_DIRS[idx], file, size));
            }
            handler.post(() -> addViews(m, size, chosenF, files, sheets));
        });
    }

    private void addViews(InsetMetrics m, int size, List<Integer> chosen,
                          List<String> files, List<PetView.Sheet> sheets) {
        spawnPending = false;
        int n = chosen.size();
        int totalW = n * size + Math.max(0, n - 1) * PetData.GAP_BETWEEN_PETS;
        int startX = Math.max(0, (m.displayW - totalW) / 2);

        PetView.resetPets();
        pets.clear();
        petCharIdx.clear();
        petSources.clear();

        int x = startX;
        int spawned = 0;
        String lastErr = null;
        for (int k = 0; k < n; k++) {
            int idx = chosen.get(k);
            PetView.Sheet sheet = sheets.get(k);
            if (sheet == null) {
                lastErr = "表情贴图加载失败";
                Log.e(TAG, "sheet null: " + PetData.CHAR_DIRS[idx] + "/" + files.get(k));
                continue;
            }
            int y = m.groundY - size;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    size, size,
                    windowType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = x;
            lp.y = y;

            PetView pet = new PetView(this, m, size, x, y, sheet);
            pet.setSource(PetData.CHAR_DIRS[idx], files.get(k));
            PetView.registerPet(pet);
            try {
                wm.addView(pet, lp);
                pets.add(pet);
                petCharIdx.add(idx);
                petSources.add(new String[]{PetData.CHAR_DIRS[idx], files.get(k)});
                spawned++;
            } catch (Exception e) {
                lastErr = e.getMessage();
                Log.e(TAG, "addView failed", e);
            }
            x += size + PetData.GAP_BETWEEN_PETS;
        }

        if (spawned == 0 && windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            // 这台机器不给无障碍悬浮层：永久回退，重来一次
            Log.w(TAG, "无障碍悬浮层 addView 全失败，回退普通悬浮层");
            accessibilityOverlayOk = false;
            removeAllPets();
            handler.post(this::spawnPets);
            return;
        }
        if (spawned > 0) {
            PetTicker.start();
        }
        // 校准页正在打开时（用户先点校准页、桌宠才起来的情况）：
        // 新生成的这几只要立刻进入校准态，否则它们会站在地面上自己走，用户拖不到「落位」上
        if (PetView.isCalibMode()) {
            int foot = PetView.calibFoot();
            if (foot <= 0) foot = PetView.imeLineNow();
            if (foot <= 0) foot = m.groundY;
            if (foot > m.groundY) foot = m.groundY;
            PetView.setCalibFootAll(foot);
            for (PetView p : pets) {
                try {
                    p.enterCalib(foot);
                } catch (Throwable t) {
                    Log.w(TAG, "enterCalib on spawn failed", t);
                }
            }
        }
        final int cnt = spawned;
        final String err = lastErr;
        handler.post(() -> {
            if (cnt > 0) {
                Toast.makeText(this, "桌宠已启动（" + cnt + " 只）", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "启动失败：请检查「悬浮窗」权限"
                        + (err != null ? "（" + err + "）" : ""), Toast.LENGTH_LONG).show();
            }
        });
        Log.i(TAG, "spawnPets done: " + cnt + "/" + n
                + " display=" + m.displayW + "x" + m.displayH
                + " groundY=" + m.groundY + " navInset=" + m.navInset
                + " petSize=" + size);
    }

    /**
     * 真实可用区变了（旋转 / 分屏 / 导航模式切换 / 折叠态变化）：
     * 重算指标 → 后台按新尺寸重建所有贴图 → applyMetrics 重新贴地
     */
    /**
     * 真实可用区变了（旋转 / 分屏 / 导航模式切换 / 折叠态变化 / 用户改地面微调）：
     * 重算指标 → 后台按新尺寸重建所有贴图 → applyMetrics 重新贴地
     * @param force true = 即使指标没变也重新贴地（地面微调动过）
     */
    private void refreshMetrics(boolean force) {
        if (pets.isEmpty()) return;
        final int gen = ++generation;
        final InsetMetrics m = InsetMetrics.query(this, Prefs.getGroundOffset(this));
        if (!force
                && metrics != null
                && m.displayW == metrics.displayW
                && m.displayH == metrics.displayH
                && m.groundY == metrics.groundY) {
            return;   // 没变化
        }
        metrics = m;
        final int size = petSizeFor(m.displayW, m.displayH);
        final List<String[]> srcs = new ArrayList<>(petSources);

        io.execute(() -> {
            List<PetView.Sheet> sheets = new ArrayList<>();
            for (String[] s : srcs) {
                sheets.add(PetView.prepareSheet(this, s[0], s[1], size));
            }
            handler.post(() -> {
                if (gen != generation) return;   // 有更新的刷新，丢弃
                for (int i = 0; i < pets.size(); i++) {
                    PetView.Sheet s = i < sheets.size() ? sheets.get(i) : null;
                    pets.get(i).applyMetrics(m, size, s);
                }
                Log.i(TAG, "refreshMetrics applied: display=" + m.displayW + "x" + m.displayH
                        + " groundY=" + m.groundY + " nav=" + m.navInset + " size=" + size);
            });
        });
    }

    /** 无障碍服务连通时用无障碍悬浮层（能压在全屏视频/游戏上），否则用普通应用悬浮层 */
    private int desiredType() {
        if (ImeWatcher.isConnected() && accessibilityOverlayOk) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    /** 用户开关无障碍后层级要跟着变：重建窗口（位置会回到默认横排） */
    private void syncWindowType() {
        if (pets.isEmpty() || spawnPending) return;
        if (desiredType() == windowType) return;
        Log.i(TAG, "windowType " + windowType + " -> " + desiredType() + "，重建窗口");
        removeAllPets();
        spawnPets();
    }

    /** 用户 m07556：「只要是横屏就不显示」——横屏时把三只藏起来，转回竖屏立刻恢复 */
    private void applyOrientation() {
        boolean land = false;
        try {
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                int r = d.getRotation();
                land = (r == Surface.ROTATION_90 || r == Surface.ROTATION_270);
            } else {
                land = getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyOrientation failed", t);
            land = getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        }
        PetView.setLandscapeAll(land);
    }

    /** 用户 m07465：先关掉现有的桌宠窗口，再按当前设置重新创建一次 */
    private void restartPets() {
        Log.i(TAG, "restartPets：先关闭再启动");
        removeAllPets();
        spawnPending = false;
        // 用户 m01457：横屏换回竖屏后立刻重启 → 地面落到屏幕中央。
        // 真因是 refreshMetrics 里「几何没变化就跳过」是拿 metrics 做比较的，
        // 横屏时存下的旧几何（竖屏下的 2244x1080）会让它一直判定「没变化」而不重算。
        // 重启是个重置点，这里把它清掉，逼下一次查询真正重新量。
        metrics = null;
        PetView.setSpeedScale(Prefs.getSpeedScale(this));
        PetView.setImeLineAll(Prefs.getImeLine(this));
        windowType = desiredType();
        applyOrientation();
        spawnPets();
        // 旋转刚结束时，系统给到的尺寸/导航栏可能还有几帧是旧方向的，
        // 稍后再强制量一次，把地面拉回正确位置（用户 m01457）。
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshMetrics(true);
            }
        }, 700L);
    }

    private void removeAllPets() {
        PetTicker.stop();
        for (PetView p : pets) {
            try { wm.removeView(p); } catch (Exception ignored) {}
        }
        pets.clear();
        petCharIdx.clear();
        petSources.clear();
        PetView.resetPets();
    }

    /**
     * 手动换表情（v3.32，用户 m00416）：设置页点了哪只就只热替换哪只。
     *
     * 只换「已经在桌面上的那一只」，不重建窗口 —— 重建会让精灵位置跳回默认横排。
     * 解码放后台线程，回主线程再 swapSheet（跟随机换表情同样的理由：不能主线程读几 MB 位图）。
     */
    private void applyExprTo(final int ci) {
        if (ci < 0 || ci >= PetData.CHARACTERS.length) return;
        int slot = petCharIdx.indexOf(ci);
        if (slot < 0 || slot >= pets.size()) {
            Log.i(TAG, "applyExprTo：角色 " + ci + " 当前不在桌上，跳过");
            return;
        }
        final PetView pet = pets.get(slot);
        final String dir = PetData.CHAR_DIRS[ci];
        final String file = PetData.EXPR_FILES[Prefs.getExpr(this, ci)];
        Log.i(TAG, "applyExprTo char=" + ci + " -> " + file);
        io.execute(() -> {
            PetView.Sheet s;
            try {
                s = PetView.prepareSheet(this, dir, file, pet.getPetSize());
            } catch (Throwable t) {
                Log.w(TAG, "applyExprTo prepareSheet failed " + file, t);
                return;
            }
            if (s == null) return;
            handler.post(() -> {
                if (!pets.contains(pet)) return;      // 期间被重启掉了
                pet.swapSheet(s);
                pet.setSource(dir, file);
                int nowSlot = pets.indexOf(pet);
                if (nowSlot >= 0 && nowSlot < petSources.size()) {
                    petSources.set(nowSlot, new String[]{dir, file});
                }
            });
        });
    }

    /**
     * 进入/退出校准态（v3.34，用户 m00776：别用假参照物，直接把真桌宠召唤出来拖）。
     *
     * 进入时：三只脚底统一落在「当前生效的落位」上（没校准过就落在地面线），
     * 之后只有用户手指能把它们上下拖；不走路、不下落、不互相压。
     */
    private void applyCalibMode(boolean on) {
        if (pets.isEmpty() && on) {
            // 桌宠还没起来就先起来，否则校准页看不到任何东西
            spawnPets();
        }
        if (!on) {
            PetView.setCalibMode(false, null);
            Log.i(TAG, "calib mode off");
            return;
        }
        int foot = PetView.imeLineNow();
        if (foot <= 0) {
            int top = PetView.imeTopNow();
            foot = (top == Integer.MAX_VALUE) ? metricsGroundLine() : top;
        }
        if (metrics != null && foot > metrics.groundY) foot = metrics.groundY;
        PetView.setCalibMode(true, calibListener);
        PetView.setCalibFootAll(foot);
        for (PetView p : pets) {
            try {
                p.enterCalib(foot);
            } catch (Throwable t) {
                Log.w(TAG, "enterCalib failed", t);
            }
        }
        Log.i(TAG, "calib mode on, foot=" + foot);
    }

    private int metricsGroundLine() {
        InsetMetrics m = metrics;
        if (m != null) return m.groundY;
        InsetMetrics q = InsetMetrics.query(this, Prefs.getGroundOffset(this));
        metrics = q;
        return q.groundY;
    }

    /** 校准页拖动桌宠时的回调：只回传脚底 y，不落盘（落盘由用户点保存才做） */
    private final PetView.CalibListener calibListener = new PetView.CalibListener() {
        @Override
        public void onCalibDrag(int footY) {
            CalibBridge.publish(footY);
        }

        @Override
        public void onCalibDrop(int footY) {
            CalibBridge.publish(footY);
        }
    };

    /** 随机换表情：后台解码，主线程 swapSheet（不再在主线程读 4.9MB 位图） */
    private void randomizeExprs() {
        final List<PetView> snapshot = new ArrayList<>(pets);
        if (snapshot.isEmpty()) return;
        final List<Integer> idxs = new ArrayList<>(petCharIdx);

        Log.i(TAG, "randomize expressions x" + snapshot.size());
        io.execute(() -> {
          try {
            for (int i = 0; i < snapshot.size(); i++) {
                int ci = idxs.get(i);
                int cur = Prefs.getExpr(this, ci);
                int next;
                do {
                    next = rnd.nextInt(PetData.EXPR_COUNT);
                } while (next == cur && PetData.EXPR_COUNT > 1);

                PetView pet = snapshot.get(i);
                String dir = PetData.CHAR_DIRS[ci];
                String file = PetData.EXPR_FILES[next];
                PetView.Sheet s;
                try {
                    s = PetView.prepareSheet(this, dir, file, pet.getPetSize());
                } catch (Throwable t) {
                    Log.w(TAG, "randomize prepareSheet failed " + file, t);
                    continue;
                }
                if (s == null) continue;
                final int fi = i;
                final int nExpr = next;
                handler.post(() -> {
                    if (fi < pets.size()) {
                        pet.swapSheet(s);
                        pet.setSource(dir, file);
                        petSources.set(fi, new String[]{dir, file});
                        Prefs.setExpr(PetService.this, ci, nExpr);   // 记住这次换的，下次不会又挑回同一个
                        // v3.32（用户 m00416）：告诉设置页「表情变了」，让页面上的缩略图和名字跟着换，
                        // 不要再出现「桌面已经换了、页面上还是旧的那张」
                        ExprSync.notifyChanged();
                    }
                });
            }
          } catch (Throwable t) {
              Log.w(TAG, "randomize failed", t);
          }
        });
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // DisplayListener 通常也会触发；这里兜底（有的 ROM 旋转不发 displayChanged）
        handler.post(() -> {
            // 同上：配置变化不再无条件清键盘线
            applyOrientation();
            refreshMetrics(false);
        });
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "邦邦桌宠悬浮窗",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_menu_myplaces)
                .setContentTitle("邦邦桌宠")
                .setContentText("桌宠正在桌面上闲逛")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(randomExprTask);
        handler.removeCallbacks(typeWatch);
        PetTicker.stop();
        if (displayManager != null) {
            try { displayManager.unregisterDisplayListener(displayListener); } catch (Exception ignored) {}
        }
        if (wm != null) {
            for (PetView p : pets) {
                try { wm.removeView(p); } catch (Exception ignored) {}
            }
        }
        pets.clear();
        petCharIdx.clear();
        petSources.clear();
        PetView.resetPets();
        if (io != null) io.shutdownNow();
        Log.i(TAG, "PetService destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
