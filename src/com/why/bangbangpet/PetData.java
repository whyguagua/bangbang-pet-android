package com.why.bangbangpet;

/**
 * 邦邦桌宠 · 角色与表情配置（全局唯一数据源）
 */
public final class PetData {

    private PetData() {}

    /** 角色显示名（App 内设置页展示） */
    public static final String[] CHARACTERS = {"千早爱音", "长崎素世", "丰川祥子"};

    /** 角色在 assets/sheets 下的目录名（必须纯 ASCII，aapt 会把中文资源名写坏） */
    public static final String[] CHAR_DIRS = {"c1", "c2", "c3"};

    /** 表情中文名（顺序即编号顺序） */
    public static final String[] EXPRESSIONS = {
            "思考", "哒咩", "睡觉", "wink", "写字", "疑惑",
            "按按钮", "张望", "开心", "默认", "爱心", "沮丧", "尴尬"
    };

    /** 每个表情对应的雪碧图文件名（01~13.png） */
    public static final String[] EXPR_FILES = {
            "01.png", "02.png", "03.png", "04.png", "05.png", "06.png",
            "07.png", "08.png", "09.png", "10.png", "11.png", "12.png", "13.png"
    };

    public static final int EXPR_COUNT = EXPRESSIONS.length;

    /** 帧动画每帧间隔（毫秒） */
    public static final int FRAME_MS = 80;

    /** 雪碧图每帧宽度（像素），文件按此切帧 */
    public static final int FRAME_W = 320;

    /** 随机换表情间隔（毫秒） */
    public static final long RANDOM_EXPR_INTERVAL_MS = 8000L;

    /** 宠物尺寸 = 屏幕宽度 / 4 × 0.7（70%） */
    public static final float SIZE_RATIO = 0.7f;
    public static final float SIZE_BASE = 4f;

    // ===== 物理参数 =====
    public static final float GRAVITY = 2200f;      // 重力加速度 px/s²
    public static final float FRICTION = 0.995f;    // 空气摩擦（每帧），滑动更丝滑
    public static final float FLOOR_DAMP = 0.7f;    // 落地水平衰减
    public static final float WALL_DAMP = 0.7f;     // 撞屏幕边缘衰减
    public static final float MIN_BOUNCE = 60f;     // 低于此速度不反弹
    public static final float MAX_SPEED = 2500f;    // 甩出速度上限
    public static final float TAP_JUMP_VY = -360f;  // 点按小跳

    // ===== 键盘（用户 m06885）=====
    /** 键盘弹出时精灵往键盘上跳的初速（向上为负）。比拖动甩出温和，看得出是「跳上去」 */
    /** 键盘状态多久没被确认就当「键盘已经收起」——用户 m07701：「从键盘弹起的应用直接回到桌面，
     *  精灵悬空的时间有点长」。无障碍服务一旦不再报键盘（关掉应用、回桌面、服务被系统回收），
     *  静态的 sImeTop 会一直停在旧值，精灵就永远悬在半空。 */
    /** 键盘状态轮询间隔（ImeWatcher 内部 350ms，这里只做说明） */
    /** 「键盘看不见」要连续这么多轮（每轮 350ms）才算真的收起——挡掉切中英文时的窗口重建抖动 */




    public static final float IME_HOP_VY = 620f;

    // ===== 闲逛 AI =====
    /**
     * 自主走动 / 自说自话地小跳、大跳 —— **关掉**。
     * 2026-11-14 用户 m06720：「精灵小（大）跳，走路机制删去」：桌宠应该老实站在地上，
     * 只有被拖动/甩出才动。想恢复随机走动把这里改回 true 即可。
     */
    /** 贴地自己走路（用户 m08000：「加个在底部自己走路的机制，跟 exe 差不多那种」） */
    public static final boolean AUTO_WANDER = true;
    /** 点按是否小跳 —— 关掉：用户反馈「点按时精灵轻微上浮」，那是点按触发的 TAP_JUMP_VY */
    public static final boolean TAP_JUMP = false;

    /** 双击判定间隔（用户 m07556：双击精灵让它跳起来） */
    public static final long DOUBLE_TAP_MS = 340L;
    public static final float WALK_SPEED_MIN = 90f;
    public static final float WALK_SPEED_MAX = 150f;
    /** 闲逛速度（px/s）：约 0.25~0.45 个身位每秒，看起来是慢慢晃而不是滑 */
    /** 走一次距离（px，用户 m08070「每次移动固定长度」）：约 0.5~0.8 个身位 */
    public static final float WALK_STEP_MIN = 140f;
    public static final float WALK_STEP_MAX = 280f;
    /** 每次「决定要不要走」时走路的概率（%，用户 m08070「走路概率低一点」） */
    public static final int WALK_CHANCE = 30;

    public static final float WALK_MIN = 45f;
    public static final float WALK_MAX = 88f;
    // 用户 m07669：「跳跃不够明显，要跳的高点」——原来是 -450~-570（举高约 74px，
    // 而精灵本身约 190px 高，看着几乎不动）。按 GRAVITY=2200 反算：-950 → 约 205px，
    // -1100 → 约 275px，约等于 1.1~1.5 个身位。
    public static final float JUMP_VY_MIN = -1340f;
    public static final float JUMP_VY_MAX = -1560f;
    public static final long REST_MIN_MS = 1500L;
    public static final long REST_MAX_MS = 4000L;

    // ===== 布局 =====
    public static final int GAP_BETWEEN_PETS = 10; // 多角色水平间距
    public static final int MIN_PET_SIZE = 84;     // 极小屏兜底
}
