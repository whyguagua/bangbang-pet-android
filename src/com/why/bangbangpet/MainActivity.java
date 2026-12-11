package com.why.bangbangpet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 邦邦桌宠 · 设置页
 *
 * 布局（v3.7 重新整理，用户 m07021「应用页面优化一下」）：
 *   ① 顶部状态条（运行中 / 未运行）
 *   ② 出场角色：一行一只 = 勾选 + 表情按钮
 *   ③ 手感：物理速度倍率（滑杆，0.5×～2.0×）、随机换表情
 *   ④ 位置：地面微调、键盘跟踪（无障碍）
 *   ⑤ 启动 / 停止
 *
 * v3.30（2026-12-05，用户「优化一下设置界面，更美观一点」）：只改外观——
 *   渐变标题栏 + 状态胶囊、角色行加当前表情缩略图、分段 emoji 标题与说明、
 *   粉色系胶囊按钮替换默认灰按钮、滑杆/勾选框染成主题粉、键盘状态改成带底色的提示块。
 *   功能、存储键、回调与 v3.29 完全一致。
 */
public class MainActivity extends Activity {

    private static final String TAG = "BangBangPet";

    // ===== 配色 =====
    private static final int C_BG = 0xFFFFF5F8;
    private static final int C_TEXT = 0xFF4A3A42;
    private static final int C_SUB = 0xFFA08C96;
    private static final int C_ACCENT = 0xFFEC5C99;
    private static final int C_ACCENT_DARK = 0xFFC2407A;
    private static final int C_ACCENT_SOFT = 0xFFFFE6EF;
    private static final int C_LINE = 0xFFF6DCE6;
    private static final int C_OK = 0xFF2E8B57;
    private static final int C_OK_SOFT = 0xFFE7F6EC;
    private static final int C_BAD = 0xFFD0457A;
    private static final int C_BAD_SOFT = 0xFFFFEAF1;
    /** 角色头像底色：爱音粉 / 素世暖棕 / 祥子浅蓝 */
    private static final int[] CHAR_TINT = {0xFFFFDCE8, 0xFFF6E6D6, 0xFFDDE8F8};

    private final CheckBox[] charChecks = new CheckBox[PetData.CHARACTERS.length];
    private final Button[] exprButtons = new Button[PetData.CHARACTERS.length];
    /** v3.31：改成自绘的 AvatarView，勾选后逐帧播放（原来是静态 ImageView） */
    private final AvatarView[] avatars = new AvatarView[PetData.CHARACTERS.length];
    private final int[] avatarExpr = {-1, -1, -1};
    private CheckBox randomCheck;

    private Button startBtn;
    private TextView statusText;
    private TextView groundText;
    private TextView imeText;
    private TextView speedText;
    private SeekBar speedBar;

    private final SeekBar.OnSeekBarChangeListener seekListener = new SeekBar.OnSeekBarChangeListener() {
        @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
            if (!fromUser) return;
            PetView.setSpeedScale(0.5f + progress * 0.1f);
            updateSpeedText();
        }
        @Override public void onStartTrackingTouch(SeekBar sb) { }
        @Override public void onStopTrackingTouch(SeekBar sb) {
            Prefs.setSpeedScale(MainActivity.this, 0.5f + sb.getProgress() * 0.1f);
            pushRefresh();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs.wipeLegacy(this);
        PetView.setSpeedScale(Prefs.getSpeedScale(this));
        buildUi();

        // 全新安装后第一次打开：自动启动桌宠（用户不用找按钮）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(this)
                && Prefs.consumeFirstLaunch(this)) {
            startService(new Intent(this, PetService.class));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v3.32（用户 m00416）：桌宠那边随机换表情后，让本页跟着刷新
        ExprSync.add(exprListener);
        refreshUi();
        updateGroundText();
        updateImeText();
        syncSpeedBar();
        updateStatus();
        startImeStatusPoll();
    }

    /**
     * 键盘检测状态的定时复核（v3.32，用户 m00416「明明打开了却显示没打开」）。
     *
     * 用户是「跳去系统设置 → 打开开关 → 回来看」这个路径回来的。
     * 系统绑定无障碍服务、回调 onServiceConnected 可能比页面 onResume 更晚，
     * 只读一次就会永远停在「未开启」。这里在页面可见期间每 800ms 重读一次，
     * 一旦真正生效就自己变成「已开启」，用户不用来回切页面。
     */
    private final Runnable imeStatusPoll = new Runnable() {
        @Override public void run() {
            updateImeText();
            if (imeStatusPolling) mainHandler.postDelayed(this, 800);
        }
    };
    private boolean imeStatusPolling = false;
    /** 上一次画到界面上的键盘状态文案；800ms 复核靠它判断「真变了才重绘」 */
    private String imeTextShown = "";
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    private void startImeStatusPoll() {
        if (imeStatusPolling) return;
        imeStatusPolling = true;
        mainHandler.post(imeStatusPoll);
    }

    private void stopImeStatusPoll() {
        imeStatusPolling = false;
        mainHandler.removeCallbacks(imeStatusPoll);
    }

    /** 桌宠换了表情 → 主线程重读 Prefs 刷新本页 */
    private final ExprSync.Listener exprListener = new ExprSync.Listener() {
        @Override public void onExprChanged() {
            if (isFinishing()) return;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                refreshUi();
            });
        }
    };

    /** 从系统设置切回来时，系统也可能刚把无障碍开关合上/打开 */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) updateImeText();
    }

    // =====================================================================
    //  界面（v3.30 美化：渐变标题栏 / 角色缩略图 / 粉色胶囊按钮 / 描边卡片）
    //  只改外观，所有回调与 v3.29 相同
    // =====================================================================
    private void buildUi() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(C_BG);

        // ---------- 顶部渐变标题栏 ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable hg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFF9EC4, 0xFFF06FA6});
        float r = dp(28);
        hg.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        header.setBackground(hg);
        header.setPadding(dp(20), dp(26), dp(20), dp(22));

        TextView title = new TextView(this);
        title.setText("邦邦桌宠");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        title.setLetterSpacing(0.08f);
        header.addView(title);

        TextView sub = new TextView(this);
        sub.setText("双击精灵它会跳起来 · 键盘落位自己校准");   // 用户 m07403：界面内不再显示版本号
        sub.setTextSize(12);
        sub.setTextColor(0xEEFFFFFF);
        header.addView(sub, wrap(0, 4, 0, 14));

        // 状态胶囊（白底，颜色随运行状态）
        statusText = new TextView(this);
        statusText.setTextSize(14);
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(dp(18), dp(7), dp(18), dp(7));
        statusText.setBackground(round(0xF2FFFFFF, dp(20)));
        header.addView(statusText, wrap(0, 0, 0, 0));

        page.addView(header, lp(0, 0, 0, 0));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        page.addView(root, lp(0, 0, 0, 0));

        // ---------- ① 出场角色 ----------
        root.addView(section("🎀", "出场角色", "勾选要上桌面的角色，点右边换表情"), lp(0, 0, 0, 8));
        LinearLayout charCard = card();
        for (int i = 0; i < PetData.CHARACTERS.length; i++) {
            final int ci = i;
            if (i > 0) charCard.addView(divider(), dividerLp());

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));

            // 缩略图：当前表情的雪碧图，圆形底色 = 角色色
            // v3.31：AvatarView 自绘逐帧播放，勾选时动起来，取消勾选停第一帧
            AvatarView av = new AvatarView(this);
            av.setPadding(dp(3), dp(3), dp(3), dp(3));
            GradientDrawable avBg = new GradientDrawable();
            avBg.setShape(GradientDrawable.OVAL);
            avBg.setColor(CHAR_TINT[i % CHAR_TINT.length]);
            av.setBackground(avBg);
            av.setOnClickListener(v -> charChecks[ci].toggle());
            avatars[i] = av;
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(52), dp(52));
            avLp.setMargins(0, 0, dp(10), 0);
            row.addView(av, avLp);

            CheckBox cb = new CheckBox(this);
            cb.setText(PetData.CHARACTERS[i]);
            cb.setTextSize(16);
            cb.setTextColor(C_TEXT);
            tintCheck(cb);
            cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                Prefs.setEnabled(this, ci, isChecked);
                refreshUi();
            });
            charChecks[i] = cb;
            row.addView(cb, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button b = outlineButton(PetData.EXPRESSIONS[Prefs.getExpr(this, ci)] + "  ▾", 13);
            b.setOnClickListener(v -> pickExpr(ci));
            exprButtons[i] = b;
            row.addView(b, new LinearLayout.LayoutParams(dp(100), dp(38)));

            charCard.addView(row, lp(0, 0, 0, 0));
        }
        root.addView(charCard, lp(0, 0, 0, 18));

        // ---------- ② 手感 ----------
        root.addView(section("✨", "手感", "精灵跑跳的快慢"), lp(0, 0, 0, 8));
        LinearLayout feelCard = card();

        LinearLayout speedHead = new LinearLayout(this);
        speedHead.setOrientation(LinearLayout.HORIZONTAL);
        speedHead.setGravity(Gravity.CENTER_VERTICAL);
        speedHead.addView(label("速度"), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        speedText = new TextView(this);
        speedText.setTextSize(13);
        speedText.setTypeface(Typeface.DEFAULT_BOLD);
        speedText.setTextColor(C_ACCENT_DARK);
        speedText.setPadding(dp(10), dp(2), dp(10), dp(2));
        speedText.setBackground(round(C_ACCENT_SOFT, dp(10)));
        speedHead.addView(speedText);
        feelCard.addView(speedHead, lp(0, 2, 0, 2));

        speedBar = new SeekBar(this);
        speedBar.setMax(15);   // 0.5 ~ 2.0，步长 0.1
        ColorStateList accent = ColorStateList.valueOf(C_ACCENT);
        speedBar.setProgressTintList(accent);
        speedBar.setThumbTintList(accent);
        speedBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFF3C6D8));
        feelCard.addView(speedBar, lp(0, 4, 0, 0));

        LinearLayout ticks = new LinearLayout(this);
        ticks.setOrientation(LinearLayout.HORIZONTAL);
        ticks.addView(hint("慢 0.5×", Gravity.START), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ticks.addView(hint("快 2.0×", Gravity.END), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        feelCard.addView(ticks, lp(4, 0, 4, 4));

        speedBar.setOnSeekBarChangeListener(seekListener);

        feelCard.addView(divider(), dividerLp());

        randomCheck = new CheckBox(this);
        randomCheck.setText("随机换表情（每 8 秒）");
        randomCheck.setTextSize(15);
        randomCheck.setTextColor(C_TEXT);
        tintCheck(randomCheck);
        randomCheck.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setRandomExpr(this, isChecked));
        feelCard.addView(randomCheck, lp(0, 2, 0, 0));

        root.addView(feelCard, lp(0, 0, 0, 18));

        // ---------- ③ 位置 ----------
        root.addView(section("📐", "位置", "站在哪条线上"), lp(0, 0, 0, 8));
        LinearLayout posCard = card();

        posCard.addView(label("地面高度"), lp(0, 2, 0, 8));

        LinearLayout groundRow = new LinearLayout(this);
        groundRow.setOrientation(LinearLayout.HORIZONTAL);
        groundRow.setGravity(Gravity.CENTER_VERTICAL);

        Button upBtn = outlineButton("▲ 上移", 14);
        upBtn.setOnClickListener(v -> nudgeGround(-10));
        groundRow.addView(upBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));

        groundText = new TextView(this);
        groundText.setText("0 px");
        groundText.setTextSize(16);
        groundText.setTypeface(Typeface.DEFAULT_BOLD);
        groundText.setTextColor(C_ACCENT_DARK);
        groundText.setGravity(Gravity.CENTER);
        groundRow.addView(groundText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button downBtn = outlineButton("▼ 下移", 14);
        downBtn.setOnClickListener(v -> nudgeGround(+10));
        groundRow.addView(downBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));
        posCard.addView(groundRow, lp(0, 0, 0, 0));

        Button resetGround = textButton("↺ 复位为自动");
        resetGround.setOnClickListener(v -> nudgeGround(-Prefs.getGroundOffset(this)));
        LinearLayout.LayoutParams rgLp = wrap(0, 6, 0, 2);
        rgLp.gravity = Gravity.CENTER_HORIZONTAL;
        posCard.addView(resetGround, rgLp);

        posCard.addView(divider(), dividerLp());

        // 键盘落位（用户 m07160：不再自动猜位置，改成让用户自己校准）
        posCard.addView(label("打字时的落位"), lp(0, 2, 0, 6));

        imeText = new TextView(this);
        imeText.setTextSize(12.5f);
        imeText.setLineSpacing(dp(2), 1f);
        imeText.setPadding(dp(12), dp(9), dp(12), dp(9));
        posCard.addView(imeText, lp(0, 0, 0, 10));

        Button calibBtn = softButton("🎯  召唤桌宠校准落位（直接拖它到键盘上沿）");
        calibBtn.setOnClickListener(v -> startActivity(new Intent(this, CalibrateActivity.class)));
        posCard.addView(calibBtn, lpH(44, 0, 0, 0, 8));

        Button imeBtn = softButton("⌨️  开启键盘检测（无障碍）");
        imeBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(this, "在列表里找到「邦邦桌宠」并打开开关", Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "打不开设置，请手动去 设置→无障碍", Toast.LENGTH_LONG).show();
            }
        });
        posCard.addView(imeBtn, lpH(44, 0, 0, 0, 2));

        root.addView(posCard, lp(0, 0, 0, 22));

        // ---------- ④ 开关 ----------
        startBtn = new Button(this);
        startBtn.setText("启动桌宠");
        startBtn.setTextSize(17);
        startBtn.setAllCaps(false);
        startBtn.setTypeface(Typeface.DEFAULT_BOLD);
        startBtn.setTextColor(Color.WHITE);
        startBtn.setStateListAnimator(null);
        GradientDrawable sg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFF8DB8, 0xFFEC5C99});
        sg.setCornerRadius(dp(26));
        startBtn.setBackground(ripple(sg));
        startBtn.setElevation(dp(3));
        startBtn.setOnClickListener(v -> onStartClicked());
        root.addView(startBtn, lpH(52, 0, 0, 0, 10));

        Button stopBtn = outlineButton("停止桌宠", 15);
        stopBtn.setOnClickListener(v -> {
            stopService(new Intent(this, PetService.class));
            updateStatus();
        });
        root.addView(stopBtn, lpH(46, 0, 0, 0, 4));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);
        sv.addView(page);
        setContentView(sv);

        // 状态栏跟标题栏同色（API 21+）
        try {
            getWindow().setStatusBarColor(0xFFFF9EC4);
        } catch (Throwable ignored) { }
    }

    // =====================================================================
    //  状态同步
    // =====================================================================
    private void refreshUi() {
        for (int i = 0; i < PetData.CHARACTERS.length; i++) {
            final int ci = i;
            charChecks[i].setOnCheckedChangeListener(null);
            charChecks[i].setChecked(Prefs.isEnabled(this, i));
            charChecks[i].setOnCheckedChangeListener((buttonView, isChecked) -> {
                Prefs.setEnabled(this, ci, isChecked);
                refreshUi();
            });
            boolean on = Prefs.isEnabled(this, i);
            exprButtons[i].setText(PetData.EXPRESSIONS[Prefs.getExpr(this, i)] + "  ▾");
            exprButtons[i].setEnabled(on);
            exprButtons[i].setAlpha(on ? 1f : 0.45f);
            updateAvatar(i);
            avatars[i].setAlpha(on ? 1f : 0.35f);
            // v3.31：勾选 → 逐帧动起来；取消勾选 → 停在第一帧
            avatars[i].setAnimating(on);
        }
        randomCheck.setOnCheckedChangeListener(null);
        randomCheck.setChecked(Prefs.isRandomExpr(this));

        randomCheck.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setRandomExpr(this, isChecked));
    }

    private void updateStatus() {
        if (statusText == null) return;
        boolean running = PetService.isRunning();
        statusText.setText(running ? "● 桌宠运行中" : "○ 桌宠未运行");
        statusText.setTextColor(running ? C_OK : C_BAD);
    }

    private void updateSpeedText() {
        if (speedText == null) return;
        speedText.setText(String.format(java.util.Locale.US, "%.1f×", PetView.speedScale()));
    }

    /** 进页面时把滑杆摆到已存的值上（拖拽过程中不要动，否则手指会被拽回） */
    private void syncSpeedBar() {
        if (speedBar == null) return;
        speedBar.setOnSeekBarChangeListener(null);
        speedBar.setProgress(Math.round((Prefs.getSpeedScale(this) - 0.5f) * 10f));
        speedBar.setOnSeekBarChangeListener(seekListener);
        updateSpeedText();
    }

    private void updateGroundText() {
        if (groundText == null) return;
        int v = Prefs.getGroundOffset(this);
        groundText.setText(v > 0 ? ("+" + v + " px") : (v + " px"));
    }

    private void updateImeText() {
        if (imeText == null) return;
        int line = Prefs.getImeLine(this);
        String where = line > 0 ? ("落位 y=" + line + "px（自己校准的）") : "落位：还没校准（用自动测到的键盘上沿）";
        // v3.32（用户 m00416）：判定改成「用户到底开没开」这个系统权威状态，
        // 不再只看无障碍进程此刻有没有绑上，避免误报「未开启」
        final boolean on = ImeWatcher.isEnabled(this);
        final String text = on
                ? ("● 键盘检测已开启 · " + where)
                : ("○ 键盘检测未开启 · " + where + "（不开检测，精灵不会跳到键盘上）");
        // 800ms 复核会反复调用本方法；状态没变就别重设文字和底色，否则每轮都触发布局
        if (text.equals(imeTextShown)) return;
        imeTextShown = text;
        imeText.setText(text);
        imeText.setTextColor(on ? C_OK : C_BAD);
        imeText.setBackground(round(on ? C_OK_SOFT : C_BAD_SOFT, dp(10)));
    }

    private void pickExpr(int charIndex) {
        String[] names = PetData.EXPRESSIONS;
        int current = Prefs.getExpr(this, charIndex);
        new AlertDialog.Builder(this)
                .setTitle(PetData.CHARACTERS[charIndex] + " 的表情")
                .setSingleChoiceItems(names, current, (d, which) -> {
                    Prefs.setExpr(this, charIndex, which);
                    d.dismiss();
                    refreshUi();
                    // v3.32（用户 m00416）：选完立刻让桌上那只也换过来。
                    // 以前只写 Prefs，桌宠那边根本不知道，要等下次重启才生效。
                    pushExpr(charIndex);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 只通知服务「这一只换表情了」，不重建窗口（重建会让精灵位置跳回默认横排） */
    private void pushExpr(int charIndex) {
        if (!PetService.isRunning()) return;
        try {
            Intent i = new Intent(this, PetService.class);
            i.setAction(PetService.ACTION_EXPR);
            i.putExtra(PetService.EXTRA_CHAR, charIndex);
            startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "push expr failed", t);
        }
    }

    private void onStartClicked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("需要悬浮窗权限")
                    .setMessage("请允许「邦邦桌宠」显示在其他应用上层，否则桌宠无法显示。")
                    .setPositiveButton("去开启", (d, w) ->
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        // 用户 m07465：点「启动桌宠」时先自动关掉一次，再重新启动一次
        Intent ri = new Intent(PetService.ACTION_RESTART);
        ri.setClass(this, PetService.class);
        startService(ri);
        Toast.makeText(this, "正在重启桌宠…", Toast.LENGTH_SHORT).show();
        updateStatus();
    }

    // ===== 位置调整 =====
    private void nudgeGround(int delta) {
        int v = Prefs.getGroundOffset(this) + delta;
        if (v < -300) v = -300;
        if (v > 300) v = 300;
        Prefs.setGroundOffset(this, v);
        updateGroundText();
        pushRefresh();
    }

    /** 服务在跑就地重算（速度 / 地面），不用重启 */
    private void pushRefresh() {
        if (!PetService.isRunning()) return;
        try {
            Intent i = new Intent(this, PetService.class);
            i.setAction(PetService.ACTION_REFRESH);
            startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "refresh service failed", t);
        }
    }

    // ===== UI 工具 =====
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    /** 固定高度、撑满宽 */
    private LinearLayout.LayoutParams lpH(int hDp, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp));
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private LinearLayout.LayoutParams wrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private GradientDrawable round(int color, int radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** 分组标题 */
    private View section(String icon, String text, String desc) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.BOTTOM);
        l.setPadding(dp(4), 0, dp(4), 0);
        TextView t = new TextView(this);
        t.setText(icon + " " + text);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(C_ACCENT_DARK);
        l.addView(t);
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(11.5f);
        d.setTextColor(C_SUB);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        d.setPadding(dp(8), 0, 0, dp(1));
        l.addView(d, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return l;
    }

    /** 白底圆角卡片（浅粉描边 + 轻阴影） */
    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = round(Color.WHITE, dp(18));
        g.setStroke(dp(1), C_LINE);
        l.setBackground(g);
        l.setElevation(dp(2));
        l.setPadding(dp(16), dp(12), dp(16), dp(12));
        return l;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(C_LINE);
        return v;
    }

    private LinearLayout.LayoutParams dividerLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2 + 1));
        p.setMargins(0, dp(8), 0, dp(8));
        return p;
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(C_TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView hint(String text, int gravity) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11);
        t.setTextColor(C_SUB);
        t.setGravity(gravity);
        return t;
    }

    private RippleDrawable ripple(GradientDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(0x33EC5C99), content, null);
    }

    private Button baseButton(String text, float sizeSp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(sizeSp);
        b.setStateListAnimator(null);   // 去掉 Material 默认的灰色浮起
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    /** 白底粉描边胶囊 */
    private Button outlineButton(String text, float sizeSp) {
        Button b = baseButton(text, sizeSp);
        b.setTextColor(C_ACCENT_DARK);
        GradientDrawable g = round(Color.WHITE, dp(20));
        g.setStroke(dp(1), 0xFFF3B3CC);
        b.setBackground(ripple(g));
        return b;
    }

    /** 浅粉底胶囊 */
    private Button softButton(String text) {
        Button b = baseButton(text, 13.5f);
        b.setTextColor(C_ACCENT_DARK);
        b.setBackground(ripple(round(C_ACCENT_SOFT, dp(14))));
        return b;
    }

    /** 无底色文字按钮 */
    private Button textButton(String text) {
        Button b = baseButton(text, 13);
        b.setTextColor(C_SUB);
        b.setBackground(ripple(round(Color.TRANSPARENT, dp(14))));
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        return b;
    }

    private void tintCheck(CheckBox cb) {
        cb.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{C_ACCENT, 0xFFD9BFCB}));
    }

    /**
     * 角色缩略图 = 当前表情的雪碧图（整条，供 AvatarView 逐帧播放）
     *
     * v3.31：原来是「只解第一帧的静态图」。现在要能播动画，就必须整条片子都拿到，
     * 所以直接复用 PetView.prepareSheet——它已经把「采样 + 缩放到目标尺寸」做好了，
     * 而且这里只解到 46dp 高，内存比桌宠本体还小。
     *
     * 注意：prepareSheet 会读 assets、做缩放，放主线程会卡，所以丢到后台线程；
     * 回来时用 avatarSeq[ci] 校验「这只角色」的表情有没有又变过，避免旧图盖新图。
     * （v3.31 修：原本用一个全局计数器，refreshUi 依次发起 3 只头像的加载时会互相判过期，
     *   结果首屏只有最后一只显示得出来。必须按角色分开计数。）
     */
    private final int[] avatarSeq = new int[PetData.CHARACTERS.length];

    private void updateAvatar(int i) {
        if (avatars[i] == null) return;
        int expr = Prefs.getExpr(this, i);
        if (avatarExpr[i] == expr) return;
        avatarExpr[i] = expr;

        final int ci = i;
        final int seq = ++avatarSeq[i];
        final String dir = PetData.CHAR_DIRS[i];
        final String file = PetData.EXPR_FILES[expr];
        final int px = dp(46);

        new Thread(() -> {
            PetView.Sheet s = PetView.prepareSheet(MainActivity.this, dir, file, px);
            runOnUiThread(() -> {
                if (seq != avatarSeq[ci]) {       // 期间这只又换了表情，这张丢弃
                    if (s != null && s.bmp != null && !s.bmp.isRecycled()) s.bmp.recycle();
                    return;
                }
                if (s == null) {
                    Log.w(TAG, "avatar load failed: " + dir + "/" + file);
                    return;
                }
                avatars[ci].setSheet(s);
            });
        }, "avatar-" + i).start();
    }

    // =====================================================================
    //  生命周期：离开页面就停帧，回来由 onResume → refreshUi 重新跑起来
    // =====================================================================
    @Override
    protected void onPause() {
        ExprSync.remove(exprListener);
        stopImeStatusPoll();
        for (AvatarView av : avatars) {
            if (av != null) av.setAnimating(false);
        }
        super.onPause();
    }
}
