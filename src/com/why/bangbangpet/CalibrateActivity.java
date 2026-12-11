package com.why.bangbangpet;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 键盘落位校准页 —— 用户 m00776：
 * 「换个方式，不用单独整个参照，直接把桌宠召唤出来，改高度实时反馈，准线也不需要了」
 *
 * 所以这一版（v3.34）**不再画任何假参照物**：
 *  - 没有虚线、没有滑块、没有假精灵预览、没有虚化按钮；
 *  - 打开本页时，把桌面上「真实的那几只桌宠」切换成校准态（PetService + PetView 支持），
 *    它们站在当前落位上、不走动、不受键盘弹起落下的规则干扰；
 *  - 用户直接用手指上下拖那几只真桌宠，拖到哪，脚底就在哪，顶部的大号数字实时跟着变；
 *  - 松手 / 点「保存落位」写进 Prefs，以后键盘一弹出就站在这条线上；
 *  - 顶部那个输入框仍然用来把你的输入法叫出来 —— 这样你拖的时候能看到真正的键盘上沿。
 *
 * 与服务的通信：发 action 进 PetService（同进程 startService，不会被省电策略拦），
 * 拖动时的数字回传走 CalibBridge 静态回调（同样是同进程，零时延）。
 */
public class CalibrateActivity extends Activity {

    private static final String TAG = "BBPetCalib";
    /** 上下键每次挪多少屏幕像素（用户 m07307：「每次移动几个像素的」） */
    private static final int NUDGE_PX = 2;

    /** 顶部那个输入框：只为把你的输入法弹出来 */
    private EditText input;
    /** 手动输入数值的框（用户 m07403） */
    private EditText numInput;
    /** 大号实时数值：脚底 y = xxxx px */
    private TextView footText;
    /** 小字提示：现在拖的是哪几只 */
    private TextView tipText;

    /** 已保存的落位（屏幕 y），-1 = 自动 */
    private int savedLine = -1;
    /** 当前校准态的脚底 y（屏幕坐标），拖动/微调时更新 */
    private int footY = -1;

    private boolean calibSent = false;

    private final Handler handler = new Handler(Looper.getMainLooper());

    /** 拖动回传：桌宠那边每动一下就喊一声，这里只更新数字 */
    private final CalibBridge.Listener footListener = foot -> {
        if (foot <= 0) return;
        footY = foot;
        if (footText != null) footText.setText("脚底 y = " + foot + " px");
        syncNumInput(false);
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 让页面被键盘顶起来而不是被遮住：这样控件始终在键盘上面，精灵也看得见
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        savedLine = Prefs.getImeLine(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFFFFF6F8);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, dp(10), pad, dp(8));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("键盘落位校准");
        title.setTextSize(17);
        title.setTextColor(0xFF4A3B41);
        root.addView(title, wrap());

        TextView hint = new TextView(this);
        hint.setText("打开本页时，桌面上真正的那几只桌宠会站好等你摆。"
                + "下面对着输入框打字就能弹出你自己的键盘，然后直接用手指把精灵上下拖到想站的高度"
                + "（一般就是键盘最上沿）。拖的时候下面的数字会实时变，想更细可以用 ▲▼、或者直接填数值。"
                + "松手先不动，点「保存落位」才写进去。");
        hint.setTextSize(12);
        hint.setTextColor(0xFF9A8A90);
        root.addView(hint, wrap());

        // ---------- 实时数值（校准页的主角） ----------
        footText = new TextView(this);
        footText.setTextSize(22);
        footText.setGravity(Gravity.CENTER);
        footText.setTextColor(0xFFC2407A);
        footText.setPadding(0, dp(8), 0, dp(8));
        footText.setText("脚底 y = -- px");
        root.addView(footText, wrap());

        tipText = new TextView(this);
        tipText.setTextSize(11);
        tipText.setGravity(Gravity.CENTER);
        tipText.setTextColor(0xFFA08C96);
        tipText.setText("正在等桌面上的精灵站起来…");
        root.addView(tipText, lp(0, 0, 0, 8));

        // ---------- 叫出键盘用的输入框 ----------
        input = new EditText(this);
        input.setHint("点这里弹出你的输入法（随便打点字或直接不打）");
        input.setTextSize(14);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        root.addView(input, lp(0, dp(4), 0, dp(8)));

        // ---------- 按钮行 ----------
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);

        Button save = new Button(this);
        save.setText("保存落位");
        save.setAllCaps(false);
        save.setTextSize(13);
        save.setOnClickListener(v -> onSave());
        btns.addView(save, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button auto = new Button(this);
        auto.setText("恢复自动");
        auto.setAllCaps(false);
        auto.setTextSize(13);
        auto.setOnClickListener(v -> onResetAuto());
        btns.addView(auto, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button close = new Button(this);
        close.setText("关闭");
        close.setAllCaps(false);
        close.setTextSize(13);
        close.setOnClickListener(v -> finish());
        btns.addView(close, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(btns, wrap());

        // 微调（用户 m07307）：上下键每次挪几个像素，比手指拖更准；长按连续挪
        LinearLayout nudgeRow = new LinearLayout(this);
        nudgeRow.setOrientation(LinearLayout.HORIZONTAL);

        Button up = new Button(this);
        up.setText("▲ 上移");
        up.setAllCaps(false);
        up.setTextSize(13);
        bindNudge(up, -NUDGE_PX);
        nudgeRow.addView(up, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button down = new Button(this);
        down.setText("▼ 下移");
        down.setAllCaps(false);
        down.setTextSize(13);
        bindNudge(down, NUDGE_PX);
        nudgeRow.addView(down, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(nudgeRow, wrap());

        // 手动输入数值（用户 m07403）：除了上下键，也可以直接敲一个屏幕 y
        LinearLayout numRow = new LinearLayout(this);
        numRow.setOrientation(LinearLayout.HORIZONTAL);
        numRow.setGravity(Gravity.CENTER_VERTICAL);

        numInput = new EditText(this);
        numInput.setHint("手动输入落位 y（屏幕坐标 px）");
        numInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        numInput.setTextSize(13);
        numInput.setSingleLine(true);
        numRow.addView(numInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button applyNum = new Button(this);
        applyNum.setText("应用数值");
        applyNum.setAllCaps(false);
        applyNum.setTextSize(13);
        applyNum.setOnClickListener(v -> applyNumeric());
        numRow.addView(applyNum, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(numRow, lp(0, dp(4), 0, 0));

        setContentView(scroll);

        // 数值变化要能收到（拖动的是桌面上的真精灵，不是本页的控件）
        CalibBridge.add(footListener);

        // 先把键盘叫出来，再让精灵站起来 —— 这样进入校准态时的落位就是「键盘顶着」的样子
        input.requestFocus();
        input.post(() -> {
            try {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable t) {
                Log.w(TAG, "showSoftInput failed", t);
            }
        });

        // 进校准态：要等服务那边把精灵真的摆好，回填一个初始数字
        sendCalib(true);
        handler.postDelayed(this::syncFromService, 260);
        handler.postDelayed(this::syncFromService, 900);
    }

    /** 从服务当前状态回填数字（服务那边可能刚起来、也可能还没摆好） */
    private void syncFromService() {
        int foot = PetView.calibFoot();
        if (foot <= 0) {
            int line = PetView.imeLineNow();
            foot = line > 0 ? line : savedLine;
        }
        if (foot > 0) {
            footY = foot;
            if (footText != null) footText.setText("脚底 y = " + foot + " px");
            syncNumInput(true);
        }
        if (tipText != null) {
            tipText.setText(PetView.isCalibMode()
                    ? "直接上下拖桌面上的精灵；三只是一起走的"
                    : "桌宠没起来？先回设置页开「悬浮窗」权限再进来");
        }
    }

    private void sendCalib(boolean on) {
        try {
            Intent i = new Intent(PetService.ACTION_CALIB);
            i.setClass(this, PetService.class);
            i.putExtra(PetService.EXTRA_CALIB_ON, on);
            startService(i);
            calibSent = on;
            Log.i(TAG, "calib action sent, on=" + on);
        } catch (Throwable t) {
            Log.w(TAG, "send calib failed", t);
            Toast.makeText(this, "叫不起来桌宠，请检查悬浮窗权限", Toast.LENGTH_LONG).show();
        }
    }

    private void onSave() {
        if (footY <= 0) {
            Toast.makeText(this, "还没拖过，先把精灵拖到想要的高度", Toast.LENGTH_SHORT).show();
            return;
        }
        int y = footY;
        Prefs.setImeLine(this, y);
        savedLine = y;
        PetView.setImeLineAll(y);
        try {
            Intent i = new Intent(PetService.ACTION_REFRESH);
            i.setClass(this, PetService.class);
            startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "refresh failed", t);
        }
        syncNumInput(true);
        Toast.makeText(this, "已保存：键盘弹出时精灵站在 y=" + y + "，可以继续微调", Toast.LENGTH_SHORT).show();
        // 用户 m07403：保存后留在本页继续调，不自动退出
    }

    private void onResetAuto() {
        Prefs.setImeLine(this, -1);
        savedLine = -1;
        PetView.setImeLineAll(-1);
        syncNumInput(true);
        Toast.makeText(this, "已恢复自动（直接用输入法窗口上沿），可以继续调整", Toast.LENGTH_SHORT).show();
    }

    /** 把当前脚底位置同步到输入框（用户 m07403）；正在输入时不打扰 */
    private void syncNumInput(boolean force) {
        if (numInput == null) return;
        if (!force && numInput.hasFocus()) return;
        int y = footY;
        if (y <= 0) return;
        numInput.setText(String.valueOf(y));
        numInput.setSelection(numInput.getText().length());
    }

    /** 手动输入的数值 → 直接搬过去 */
    private void applyNumeric() {
        String s = numInput == null || numInput.getText() == null ? "" : numInput.getText().toString().trim();
        int v;
        try {
            v = Integer.parseInt(s);
        } catch (Throwable e) {
            Toast.makeText(this, "请输入一个数字，例如 1244", Toast.LENGTH_SHORT).show();
            return;
        }
        moveFootTo(v);
        Toast.makeText(this, "已移到 y=" + footY, Toast.LENGTH_SHORT).show();
    }

    /** 把三只一起搬到这条屏幕 y（校准态里服务会同步移动真精灵） */
    private void moveFootTo(int y) {
        if (y <= 0) return;
        footY = y;
        PetView.setCalibFootAll(y);
        if (footText != null) footText.setText("脚底 y = " + y + " px");
        syncNumInput(true);
    }

    // ===== 工具 =====
    /** 上下微调键：点一下挪 NUDGE_PX，按住 0.3s 后每 60ms 连续挪 */
    private void bindNudge(Button b, final int step) {
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable[] rep = new Runnable[1];
        rep[0] = () -> {
            nudge(step);
            h.postDelayed(rep[0], 60);
        };
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    nudge(step);
                    h.postDelayed(rep[0], 320);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(rep[0]);
                    return true;
                default:
                    return false;
            }
        });
    }

    private void nudge(int step) {
        int base = footY;
        if (base <= 0) base = PetView.calibFoot();
        if (base <= 0) base = PetView.imeLineNow();
        if (base <= 0) base = savedLine;
        if (base <= 0) return;
        moveFootTo(base + step);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = wrap();
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    @Override
    protected void onDestroy() {
        CalibBridge.remove(footListener);
        handler.removeCallbacksAndMessages(null);
        if (calibSent) {
            // 退出校准：精灵按当前落位回到正常状态（键盘开着就站在落位上，否则站回地面）
            try {
                Intent i = new Intent(PetService.ACTION_CALIB);
                i.setClass(this, PetService.class);
                i.putExtra(PetService.EXTRA_CALIB_ON, false);
                startService(i);
            } catch (Throwable t) {
                Log.w(TAG, "exit calib failed", t);
            }
        }
        super.onDestroy();
    }
}
