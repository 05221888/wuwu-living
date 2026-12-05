package com.wuwu.dafeizhu;

import java.util.ArrayList;

/**
 * 桌宠连贯动作引擎（与电脑版预览 engine 一一对应，纯逻辑，不碰任何 View）。
 *
 * 三件事保证「上一个动作和下一个动作有关联」：
 *   1) 姿态层叠：换姿态不硬切，新姿态淡入、旧姿态淡出，随时可被打断；
 *   2) 形变弹簧：缩放/旋转/位移/支点都有当前值与目标值，用弹簧追目标；
 *   3) 动作链：睡醒、犯困、落地都是一串关键帧，链与链之间靠 1)2) 衔接。
 */
public class PetEngine {

    /* 形变字段索引 */
    public static final int SX = 0, SY = 1, ROT = 2, TX = 3, TY = 4, PX = 5, PY = 6, ALPHA = 7;

    /* 通道索引 */
    public static final int CH_BREATH = 0, CH_PULSE = 1, CH_BOB = 2, CH_SWAY = 3,
            CH_SHAKE = 4, CH_HOP = 5, CH_NOD = 6;

    public static final class Layer {
        public int id;
        public String name;
        public float a, from, to, t0, dur, k, k0, k1, flip;

        Layer(int id, String name, float a, float from, float to, float t0, float dur,
              float flip, float k, float k0, float k1) {
            this.id = id; this.name = name; this.a = a; this.from = from; this.to = to;
            this.t0 = t0; this.dur = dur; this.flip = flip; this.k = k; this.k0 = k0; this.k1 = k1;
        }
    }

    /** 形变目标：只写要改的字段（NaN = 不改），其余沿用上一次 */
    public static final class Base {
        float sx = Float.NaN, sy = Float.NaN, rot = Float.NaN, tx = Float.NaN, ty = Float.NaN,
                px = Float.NaN, py = Float.NaN, alpha = Float.NaN;

        public Base sx(float v) { sx = v; return this; }
        public Base sy(float v) { sy = v; return this; }
        public Base rot(float v) { rot = v; return this; }
        public Base tx(float v) { tx = v; return this; }
        public Base ty(float v) { ty = v; return this; }
        public Base px(float v) { px = v; return this; }
        public Base py(float v) { py = v; return this; }
        public Base alpha(float v) { alpha = v; return this; }

        public static Base id() {
            return new Base().sx(1).sy(1).rot(0).tx(0).ty(0).px(0.5f).py(1).alpha(1);
        }
    }

    /** 动作幅度：只写要改的通道 */
    public static final class Ch {
        float breath = Float.NaN, pulse = Float.NaN, bob = Float.NaN, sway = Float.NaN,
                shake = Float.NaN, hop = Float.NaN, nod = Float.NaN;

        public Ch breath(float v) { breath = v; return this; }
        public Ch pulse(float v) { pulse = v; return this; }
        public Ch bob(float v) { bob = v; return this; }
        public Ch sway(float v) { sway = v; return this; }
        public Ch shake(float v) { shake = v; return this; }
        public Ch hop(float v) { hop = v; return this; }
        public Ch nod(float v) { nod = v; return this; }
    }

    public static final class Step {
        String pose;
        float dur;
        float fade = Float.NaN;      // 姿态交叉淡入毫秒；0 = 这一段只改形变不换图
        Base base;
        Ch ch;
        boolean spin;
        Runnable enter;

        Step(String pose, float dur) { this.pose = pose; this.dur = dur; }
        Step fade(float v) { fade = v; return this; }
        Step base(Base b) { base = b; return this; }
        Step ch(Ch c) { ch = c; return this; }
        Step spin() { spin = true; return this; }
        Step enter(Runnable r) { enter = r; return this; }
    }

    /* ── 配置 ─────────────────────────────────────────────── */
    public int size;              // 猪身像素
    public int stageW, stageH;
    public final int padX, padTop, padBot;
    final float walkSpeed;        // px/s
    final float hangLift;         // 提起时离地 px

    static final float IDLE_BREATH = 0.75f, SLEEP_BREATH = 2.2f;
    static final float DOCK_ALPHA = 0.84f, DOCK_SY = 0.80f, DOCK_SX = 1.00f, DOCK_OVER = 0.66f;
    static final float SLEEP_AFTER = 40f;    // 秒
    static final float MOVE_AFTER = 7f;      // 秒

    /* ── 状态 ─────────────────────────────────────────────── */
    public float t;
    public String state = "idle";
    public String pose = "stand";
    public float face = 1;
    public boolean docked, dragging;
    public String dockSide = "R";
    public String lastSeq = "";

    public final ArrayList<Layer> layers = new ArrayList<>();
    int layerId;

    final float[] B = new float[8], BT = new float[8], BV = new float[8];
    final float[][] CH = new float[7][5];    // amp, ampT, freq, freqT, ph

    final float[] frame = new float[4];      // x, y, vx, vy
    boolean frameSpring;
    float frameTx, frameTy;

    final float[] hang = new float[4];       // dx, dy, vx, vy
    float hangTdx, hangTdy;

    final float[] SW = new float[4];         // th, om, pvx, lastLegFlag
    static final float SW_W = 6.5f, SW_Z = 0.2f, SW_GAIN = 0.007f, SW_DRAG = 0.02f;

    float[] spin;                            // t0, dur, from, to
    ArrayList<Step> seq;
    int seqI = -1;
    float seqT0;
    String seqName = "", seqEnd = "idle";

    float blinkAt = 2.5f, blinkOff, nextZzz, nextMove, lastInteract;

    boolean ptrDown, ptrMoved, ptrWasDocked;
    float ptrX0, ptrY0, ptrX, ptrY, ptrFx0, ptrFy0, ptrVx;

    String gait = "quad";
    float gaitT, walkUntil;
    int gaitI, walkDir = 1;

    Runnable onZzz, onChange, onWake, onLand;

    public float swingTh, swingOm;

    /* ── 构造 ─────────────────────────────────────────────── */
    public PetEngine(int size, int stageW, int stageH, int padX, int padTop, int padBot,
                     float walkSpeed, float hangLift) {
        this.size = size;
        this.stageW = stageW;
        this.stageH = stageH;
        this.padX = padX;
        this.padTop = padTop;
        this.padBot = padBot;
        this.walkSpeed = walkSpeed;
        this.hangLift = hangLift;

        setBase(Base.id());
        for (int i = 0; i < 8; i++) { B[i] = BT[i]; BV[i] = 0; }
        float[] fq = {1.3f, 2.0f, 3.0f, 1.6f, 6.0f, 1.8f, 0.9f};
        for (int i = 0; i < 7; i++) { CH[i][0] = 0; CH[i][1] = 0; CH[i][2] = fq[i]; CH[i][3] = fq[i]; CH[i][4] = 0; }
        setCh(new Ch().breath(IDLE_BREATH));

        frame[0] = stageW - frameW() - 6;
        frame[1] = Math.round(stageH * 0.62f);
        frameTx = frame[0]; frameTy = frame[1];
        nextMove = MOVE_AFTER;
        setPose("stand", 0);
    }

    public int frameW() { return size + padX * 2; }
    public int frameH() { return size + padTop + padBot; }

    void setBase(Base o) {
        if (o == null) return;
        if (!Float.isNaN(o.sx)) BT[SX] = o.sx;
        if (!Float.isNaN(o.sy)) BT[SY] = o.sy;
        if (!Float.isNaN(o.rot)) BT[ROT] = o.rot;
        if (!Float.isNaN(o.tx)) BT[TX] = o.tx;
        if (!Float.isNaN(o.ty)) BT[TY] = o.ty;
        if (!Float.isNaN(o.px)) BT[PX] = o.px;
        if (!Float.isNaN(o.py)) BT[PY] = o.py;
        if (!Float.isNaN(o.alpha)) BT[ALPHA] = o.alpha;
    }

    void setCh(Ch o) {
        if (o == null) return;
        if (!Float.isNaN(o.breath)) CH[CH_BREATH][1] = o.breath;
        if (!Float.isNaN(o.pulse)) CH[CH_PULSE][1] = o.pulse;
        if (!Float.isNaN(o.bob)) CH[CH_BOB][1] = o.bob;
        if (!Float.isNaN(o.sway)) CH[CH_SWAY][1] = o.sway;
        if (!Float.isNaN(o.shake)) CH[CH_SHAKE][1] = o.shake;
        if (!Float.isNaN(o.hop)) CH[CH_HOP][1] = o.hop;
        if (!Float.isNaN(o.nod)) CH[CH_NOD][1] = o.nod;
    }

    public void interact() { lastInteract = t; }

    void changed() { if (onChange != null) onChange.run(); }

    static float ease(float p) {
        if (p <= 0) return 0;
        if (p >= 1) return 1;
        return p * p * (3 - 2 * p);
    }

    static float easeIO(float p) {
        if (p <= 0) return 0;
        if (p >= 1) return 1;
        return p < 0.5f ? 2 * p * p : 1 - (float) Math.pow(-2 * p + 2, 2) / 2;
    }

    static float clamp(float v, float a, float b) { return v < a ? a : (v > b ? b : v); }

    /* ── 1) 姿态层叠 ──────────────────────────────────────── */
    public void setPose(String name, float fade, float flip, float mk) {
        Layer top = layers.isEmpty() ? null : layers.get(layers.size() - 1);
        if (top != null && top.name.equals(name) && top.to == 1 && top.flip == flip) {
            pose = name;
            return;
        }
        float dur = fade / 1000f;
        if (dur <= 0) {
            layers.clear();
            layers.add(new Layer(++layerId, name, 1, 1, 1, t, 0, flip, 1, 1, 1));
            pose = name;
            return;
        }
        for (int i = 0; i < layers.size(); i++) {
            Layer L = layers.get(i);
            L.from = L.a; L.to = 0; L.t0 = t; L.dur = dur; L.k0 = L.k; L.k1 = 1 + mk;
        }
        layers.add(new Layer(++layerId, name, 0, 0, 1, t, dur, flip, 1 - mk, 1 - mk, 1));
        while (layers.size() > 4) layers.remove(0);
        pose = name;
    }

    public void setPose(String name, float fade) { setPose(name, fade, face, 0.045f); }

    void stepLayers() {
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer L = layers.get(i);
            float raw = L.dur > 0 ? Math.min(1, (t - L.t0) / L.dur) : 1;
            float p = Math.min(1, raw / 0.62f);   // 新旧互补，过渡更利落
            float e = ease(p);
            L.a = L.from + (L.to - L.from) * e;
            L.k = L.k0 + (L.k1 - L.k0) * e;
            if (raw >= 1 && L.to == 0) layers.remove(i);
        }
    }

    /* ── 2) 弹簧 ──────────────────────────────────────────── */
    void stepBase(float dt) {
        final float k = 240f, c = 2 * 0.82f * (float) Math.sqrt(240f);
        int n = Math.max(1, (int) Math.ceil(dt / 0.008f));
        float h = dt / n;
        for (int s = 0; s < n; s++) {
            for (int i = 0; i < 8; i++) {
                BV[i] += (-k * (B[i] - BT[i]) - c * BV[i]) * h;
                B[i] += BV[i] * h;
            }
        }
    }

    void stepChannels(float dt) {
        float a = 1 - (float) Math.exp(-dt / 0.12f);
        float f = 1 - (float) Math.exp(-dt / 0.25f);
        for (int i = 0; i < 7; i++) {
            CH[i][0] += (CH[i][1] - CH[i][0]) * a;
            CH[i][2] += (CH[i][3] - CH[i][2]) * f;
            CH[i][4] += CH[i][2] * 2 * Math.PI * dt;
        }
    }

    void stepFrame(float dt) {
        if (!frameSpring) { frame[2] = 0; frame[3] = 0; return; }
        final float k = 170f, c = 2 * 0.62f * (float) Math.sqrt(170f);
        int n = Math.max(1, (int) Math.ceil(dt / 0.008f));
        float h = dt / n;
        for (int s = 0; s < n; s++) {
            frame[2] += (-k * (frame[0] - frameTx) - c * frame[2]) * h;
            frame[0] += frame[2] * h;
            frame[3] += (-k * (frame[1] - frameTy) - c * frame[3]) * h;
            frame[1] += frame[3] * h;
        }
        if (Math.abs(frame[0] - frameTx) < 0.3f && Math.abs(frame[2]) < 2f
                && Math.abs(frame[1] - frameTy) < 0.3f && Math.abs(frame[3]) < 2f) {
            frame[0] = frameTx; frame[1] = frameTy; frameSpring = false;
        }
    }

    void stepHang(float dt) {
        final float k = 320f, c = 2 * 0.9f * (float) Math.sqrt(320f);
        int n = Math.max(1, (int) Math.ceil(dt / 0.008f));
        float h = dt / n;
        for (int s = 0; s < n; s++) {
            hang[2] += (-k * (hang[0] - hangTdx) - c * hang[2]) * h;
            hang[0] += hang[2] * h;
            hang[3] += (-k * (hang[1] - hangTdy) - c * hang[3]) * h;
            hang[1] += hang[3] * h;
        }
    }

    public float swingShow() { return 0.44f * (float) Math.tanh(swingTh / 0.44f); }

    float spinAngle() {
        if (spin == null) return 0;
        float p = (t - spin[0]) / spin[1];
        if (p >= 1) { spin = null; return 0; }
        return spin[2] + (spin[3] - spin[2]) * easeIO(p);
    }

    /* ── 3) 动作链 ────────────────────────────────────────── */
    void play(String name, ArrayList<Step> steps, String endState) {
        seq = steps; seqI = -1; seqName = name; lastSeq = name; seqEnd = endState == null ? "idle" : endState;
        nextStep();
        changed();
    }

    void nextStep() {
        seqI++;
        if (seq == null || seqI >= seq.size()) {
            seq = null; seqName = ""; state = seqEnd; setBase(Base.id()); changed();
            return;
        }
        Step s = seq.get(seqI);
        if (s.pose != null) {
            float f = Float.isNaN(s.fade) ? 180f : s.fade;
            if (f != 0) setPose(s.pose, f, face, 0.045f);
        }
        if (s.base != null) setBase(s.base);
        if (s.ch != null) setCh(s.ch);
        if (s.spin) {
            float c = spinAngle();
            float R = 360f - (c % 360f);
            if (R < 270f) R += 360f;
            spin = new float[]{t, s.dur * R / 360f, c, c + R};
        }
        seqT0 = t;
        if (s.dur == Float.POSITIVE_INFINITY) { state = seqEnd; seqName = ""; }
        if (s.enter != null) s.enter.run();
    }

    public void stopSeq() {
        seq = null; seqName = "";
        // 打断时把"一次性"通道归零：不然跳到一半被点击切走，跳/抖/脉动/摇/颠会永远留在半路
        setCh(new Ch().hop(0).shake(0).pulse(0).nod(0).sway(0).bob(0));
        if (spin != null) {
            float p = (t - spin[0]) / spin[1];
            if (p < 1) {
                float cur = ((spin[2] + (spin[3] - spin[2]) * easeIO(p)) % 360f + 360f) % 360f;
                float to = cur < 180f ? 360f : 0f;
                spin = new float[]{t, 0.2f + 0.35f * Math.abs(to - cur) / 180f, cur, to};
            } else spin = null;
        }
    }

    /* ── 动作链表 ─────────────────────────────────────────── */
    static ArrayList<Step> list(Step... s) {
        ArrayList<Step> l = new ArrayList<>();
        for (Step x : s) l.add(x);
        return l;
    }

    static final ArrayList<Step> SEQ_SLEEPY = list(
            new Step("droop", 1.1f).fade(460).base(new Base().rot(-3).sy(0.97f).sx(1.01f))
                    .ch(new Ch().nod(5).breath(1.3f)),
            new Step("sleep", Float.POSITIVE_INFINITY).fade(560)
                    .base(new Base().rot(0).sy(1).sx(1))
                    .ch(new Ch().nod(0).breath(SLEEP_BREATH))
    );

    static final ArrayList<Step> SEQ_WAKE = list(
            new Step("sleep", 0.42f).fade(0).base(new Base().rot(0)).ch(new Ch().shake(2.5f).breath(1.6f)),
            new Step("rise", 0.62f).fade(260).base(new Base().rot(-2).sy(0.97f)).ch(new Ch().shake(0).breath(1.1f)),
            new Step("yawn", 0.90f).fade(240).base(new Base().rot(-4).sy(1.03f).sx(0.98f)).ch(new Ch().breath(1.3f)),
            new Step("wake", 0.82f).fade(220).base(new Base().rot(0).sy(1).sx(1)).ch(new Ch().sway(6).breath(1)),
            new Step("stretch", 0.78f).fade(240).base(new Base().sy(1.05f).sx(0.97f)).ch(new Ch().sway(0).breath(1.2f)),
            new Step("happy", 0.72f).fade(200).base(new Base().sy(1).sx(1)).ch(new Ch().pulse(1)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(260).base(Base.id())
                    .ch(new Ch().pulse(0).breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_HAPPY = list(
            new Step("stand", 0.09f).fade(0).base(new Base().sy(0.93f).sx(1.05f)).ch(new Ch().breath(0.4f)),
            new Step("happy", 0.95f).fade(180).base(Base.id()).ch(new Ch().pulse(1)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(220).base(Base.id())
                    .ch(new Ch().pulse(0).breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_WINK = list(
            new Step("wink", 0.82f).fade(180).base(new Base().rot(2)).ch(new Ch().breath(0.6f)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(250).base(Base.id()).ch(new Ch().breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_LOVE = list(
            new Step("love", 0.95f).fade(180).base(Base.id()).ch(new Ch().pulse(0.6f)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(220).base(Base.id())
                    .ch(new Ch().pulse(0).breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_SHY = list(
            new Step("shy", 1.10f).fade(190).base(Base.id()).ch(new Ch().sway(5)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(240).base(Base.id())
                    .ch(new Ch().sway(0).breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_SURPRISE = list(
            new Step("surprise", 0.80f).fade(170).base(new Base().sy(1.10f).sx(0.94f)).ch(new Ch().breath(0.3f)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(230).base(Base.id()).ch(new Ch().breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_SPIN = list(
            new Step("stand", 0.09f).fade(0).base(new Base().sy(0.92f).sx(1.05f)).ch(new Ch().breath(0.4f)),
            new Step("stand", 0.90f).fade(0).base(new Base().sx(0.78f).sy(0.78f).py(0.54f)).spin(),
            new Step("stand", Float.POSITIVE_INFINITY).fade(0).base(Base.id()).ch(new Ch().breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_SHAKE = list(
            new Step("happy", 0.76f).fade(180).base(Base.id()).ch(new Ch().shake(11)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(200).base(Base.id())
                    .ch(new Ch().shake(0).breath(IDLE_BREATH))
    );

    static final ArrayList<Step> SEQ_HOP = list(
            new Step("stand", 0.10f).fade(0).base(new Base().sy(0.88f).sx(1.08f)).ch(new Ch().breath(0.3f)),
            new Step("happy", 1.00f).fade(180).base(Base.id()).ch(new Ch().hop(1)),
            new Step("stand", Float.POSITIVE_INFINITY).fade(220).base(Base.id())
                    .ch(new Ch().hop(0).breath(IDLE_BREATH))
    );

    ArrayList<Step> SEQ_LAND;

    ArrayList<Step> table(String kind) {
        switch (kind) {
            case "sleepy": return SEQ_SLEEPY;
            case "wake": return SEQ_WAKE;
            case "happy": return SEQ_HAPPY;
            case "wink": return SEQ_WINK;
            case "love": return SEQ_LOVE;
            case "shy": return SEQ_SHY;
            case "surprise": return SEQ_SURPRISE;
            case "spin": return SEQ_SPIN;
            case "shake": return SEQ_SHAKE;
            case "hop": return SEQ_HOP;
            case "land": return landSeq();
            default: return SEQ_HAPPY;
        }
    }

    ArrayList<Step> landSeq() {
        if (SEQ_LAND == null) {
            SEQ_LAND = list(
                    new Step("stand", 0.16f).fade(240).base(new Base().ty(0).px(0.5f).py(1).rot(0).sx(1).sy(1.02f))
                            .ch(new Ch().breath(0.4f)),
                    new Step("stand", 0.13f).fade(0).base(new Base().sy(0.86f).sx(1.10f)).ch(new Ch().breath(0.4f)),
                    new Step("stand", Float.POSITIVE_INFINITY).fade(0).base(Base.id())
                            .ch(new Ch().breath(IDLE_BREATH))
            );
        }
        return SEQ_LAND;
    }

    /* ── 对外动作 ─────────────────────────────────────────── */
    public void react(String kind) {
        if (docked || dragging) return;
        stopSeq();
        state = "react";
        play(kind, table(kind), "idle");
    }

    public void sleep() {
        if (docked || dragging) return;
        stopSeq();
        state = "sleepy";
        setCh(new Ch().bob(0).sway(0).shake(0).pulse(0).hop(0).nod(0));
        play("sleepy", table("sleepy"), "sleep");
        changed();
    }

    public void wake() {
        if (docked || dragging) return;
        stopSeq();
        if (onWake != null) onWake.run();
        state = "wake";
        play("wake", table("wake"), "idle");
        interact();
    }

    public void walk(int dir, String gaitKind, float secs) {
        if (docked || dragging) return;
        stopSeq();
        state = "walk";
        walkDir = dir != 0 ? dir : (Math.random() < 0.5 ? -1 : 1);
        gait = gaitKind != null ? gaitKind : (Math.random() < 0.5 ? "quad" : "two");
        gaitT = 0; gaitI = 0;
        walkUntil = t + (secs > 0 ? secs : 1.6f + (float) Math.random() * 2.4f);
        face = walkDir;
        setBase(Base.id());
        setCh(new Ch().bob(1).breath(0.5f).sway(0).shake(0).pulse(0).hop(0).nod(0));
        setPose("quad".equals(gait) ? "walk1" : "walkL", 170);
        changed();
    }

    void turn() {
        if (face == walkDir) return;
        face = walkDir;
        setPose(pose, 230, face, 0.02f);
    }

    public void stopWalk() {
        state = "idle";
        setCh(new Ch().bob(0).breath(IDLE_BREATH));
        setBase(Base.id());
        setPose("stand", 230);
        nextMove = t + MOVE_AFTER + (float) Math.random() * 8;
        changed();
    }

    public void dock(String side) {
        if (side != null) dockSide = side;
        docked = true; dragging = false;
        stopSeq();
        state = "dock";
        setPose("pill", 220);
        setBase(new Base().sx("L".equals(dockSide) ? -DOCK_SX : DOCK_SX).sy(DOCK_SY)
                .px(0.5f).py(0.5f).rot(0).tx(0).ty(0).alpha(DOCK_ALPHA));
        setCh(new Ch().bob(0).sway(0).shake(0).pulse(0).hop(0).nod(0).breath(1.4f));
        face = 1;
        frameTx = dockedX(dockSide);
        // 贴边保留松手时的高度：拖到哪个高度就停在哪个高度，只夹回屏幕内
        frameTy = clamp(frame[1], 0, stageH - frameH());
        frameSpring = true;
        interact();
        changed();
    }

    public void undock() {
        if (!docked) return;
        docked = false;
        stopSeq();
        state = "idle";
        setPose("stand", 280);
        setBase(Base.id());
        setCh(new Ch().breath(IDLE_BREATH));
        frameTx = clamp("L".equals(dockSide) ? 6 : stageW - frameW() - 6, 0, stageW - frameW());
        frameTy = frame[1];
        frameSpring = true;
        interact();
        changed();
    }

    public float dockedX(String side) {
        int visW = Math.round(size * DOCK_SX * pillAspect());
        int over = Math.round(visW * DOCK_OVER);
        return "L".equals(side) ? -Math.round((frameW() - visW) / 2f) - over
                : stageW - Math.round((frameW() + visW) / 2f) + over;
    }

    public float pillAspect = 505f / 760f;

    float pillAspect() { return pillAspect; }

    /* ── 触摸 ─────────────────────────────────────────────── */
    public void pointerDown(float x, float y) {
        ptrDown = true; ptrX0 = ptrX = x; ptrY0 = ptrY = y;
        ptrFx0 = frame[0]; ptrFy0 = frame[1]; ptrMoved = false; ptrWasDocked = docked;
        ptrVx = 0;
        frameSpring = false;
        interact();
    }

    public void pointerMove(float x, float y, float dt) {
        if (!ptrDown) return;
        float dx = x - ptrX0, dy = y - ptrY0;
        if (!ptrMoved && (Math.abs(dx) > 6 || Math.abs(dy) > 6)) {
            ptrMoved = true; dragging = true;
            stopSeq();
            if (docked) docked = false;
            state = "drag";
            setPose("lift", 200);
            setBase(new Base().px(0.5f).py(0.04f).sy(1.03f).sx(0.98f).rot(0).alpha(1).tx(0).ty(-hangLift));
            setCh(new Ch().bob(0).sway(0).shake(0).pulse(0).hop(0).nod(0).breath(0.6f));
            face = 1;
            swingTh = 0; swingOm = 0; SW[2] = 0;
            hang[0] = hang[1] = hang[2] = hang[3] = 0;
            changed();
        }
        if (ptrMoved) {
            float d = Math.max(dt <= 0 ? 0.016f : dt, 0.004f);
            ptrVx = (x - ptrX) / d;
            ptrX = x; ptrY = y;
            hangTdx = (x - padX - size * BT[PX]) - (ptrFx0 + dx);
            hangTdy = (y - padTop - size * BT[PY] - BT[TY]) - (ptrFy0 + dy);
            frame[0] = clamp(ptrFx0 + dx + hang[0], -padX, stageW - padX - size);
            frame[1] = clamp(ptrFy0 + dy + hang[1], 0, stageH - frameH());
        }
    }

    /** 松手：返回 "dock" / "land" / "tap" */
    public String pointerUp() {
        if (!ptrDown) return "";
        ptrDown = false;
        if (ptrMoved) {
            dragging = false;
            float bodyL = frame[0] + padX, bodyR = bodyL + size;
            // 拖拽时钟摆会让猪身滞后于手指，松手瞬间未必正好压线，留一点吸附余量
            float edge = Math.max(2, padX);
            if (bodyL <= edge) { dock("L"); return "dock"; }
            else if (bodyR >= stageW - edge) { dock("R"); return "dock"; }
            else {
                state = "fall";
                swingOm *= 0.4f;
                play("land", table("land"), "idle");
                if (onLand != null) onLand.run();
                interact();
                changed();
                return "land";
            }
        } else {
            tap();
            return "tap";
        }
    }

    /** 贴边时被点：不动猪，交给外部处理点击（应用条 / 打开 App） */
    public void pointerCancel() { ptrDown = false; ptrMoved = false; }

    public void tap() {
        interact();
        if (docked) { undock(); return; }
        if (dragging) return;
        if ("sleep".equals(state) || "sleepy".equals(state)) { wake(); return; }
        String[] kinds = {"happy", "wink", "love", "spin", "shake", "hop", "shy", "surprise"};
        react(kinds[(int) (Math.random() * kinds.length)]);
    }

    /* ── 每帧 ─────────────────────────────────────────────── */
    public void update(float dt) {
        if (dt <= 0) return;
        t += dt;

        if (seq != null && seqI >= 0 && seqI < seq.size() && t - seqT0 >= seq.get(seqI).dur) nextStep();

        if ("sleep".equals(state) && "sleepy".equals(seqName) && t - seqT0 > 0.7f && t >= nextZzz) {
            nextZzz = t + 1.6f;
            if (onZzz != null) onZzz.run();
        }

        if (("idle".equals(state) || "walk".equals(state)) && !docked && !dragging
                && t - lastInteract > SLEEP_AFTER) {
            sleep();
        }

        if ("idle".equals(state) && seq == null && !docked) {
            if (blinkOff > 0 && t >= blinkOff) { blinkOff = 0; setPose("stand", 170); }
            else if (blinkOff == 0 && t >= blinkAt) {
                setPose("blink", 140);
                blinkOff = t + 0.17f;
                blinkAt = t + 2.4f + (float) Math.random() * 3.2f;
            }
            if (t > nextMove && t - lastInteract < SLEEP_AFTER - 1.5f) {
                double r = Math.random();
                if (r < 0.5) walk(0, null, 0);
                else if (r < 0.62) react("happy");
                else if (r < 0.72) react("wink");
                else nextMove = t + 8 + (float) Math.random() * 10;
            }
        } else if ("idle".equals(state) && blinkOff > 0 && seq != null) {
            blinkOff = 0;
        }

        if ("walk".equals(state)) {
            frame[0] += walkDir * walkSpeed * dt;
            if (frame[0] <= 0) { frame[0] = 0; walkDir = 1; turn(); }
            if (frame[0] >= stageW - frameW()) { frame[0] = stageW - frameW(); walkDir = -1; turn(); }
            gaitT += dt;
            float period = "quad".equals(gait) ? 0.2f : 0.3f;
            if (gaitT >= period) {
                gaitT -= period; gaitI++;
                setPose("quad".equals(gait) ? (gaitI % 2 != 0 ? "walk2" : "walk1")
                                : (gaitI % 2 != 0 ? "walkR" : "walkL"),
                        "quad".equals(gait) ? 150 : 170, face, 0);
            }
            if (t > walkUntil) stopWalk();
        }

        if (dragging) {
            float acc = (ptrVx - SW[2]) / Math.max(dt, 0.004f);
            SW[2] = ptrVx;
            swingOm += (-(SW_W * SW_W) * (float) Math.sin(swingTh)
                    - 2 * SW_Z * SW_W * swingOm - acc * SW_GAIN - ptrVx * SW_DRAG) * dt;
            swingTh = clamp(swingTh + swingOm * dt, -1.1f, 1.1f);
            ptrVx *= (float) Math.exp(-dt / 0.05f);
            if (swingOm > 0.7f && SW[3] != 1) { SW[3] = 1; setPose("lift2", 130); }
            else if (swingOm < -0.7f && SW[3] != -1) { SW[3] = -1; setPose("lift", 130); }
        } else if (swingTh != 0 || swingOm != 0) {
            swingOm += (-(SW_W * SW_W) * (float) Math.sin(swingTh) - 2 * 0.5f * SW_W * swingOm) * dt;
            swingTh += swingOm * dt;
            if (Math.abs(swingTh) < 0.002f && Math.abs(swingOm) < 0.01f) { swingTh = 0; swingOm = 0; }
        }

        stepLayers();
        stepBase(dt);
        stepChannels(dt);
        stepFrame(dt);
        if (dragging) stepHang(dt);
        else { hang[0] = 0; hang[1] = 0; }
    }

    /** 输出一帧的形变：{sx, sy, rot(度), tx, ty, px, py, alpha} */
    public final float[] xf = new float[8];

    public float[] xform() {
        float br = CH[CH_BREATH][0] * (float) Math.sin(CH[CH_BREATH][4]);
        float pu = CH[CH_PULSE][0] * Math.abs((float) Math.sin(CH[CH_PULSE][4]));
        float bo = CH[CH_BOB][0] * Math.abs((float) Math.sin(CH[CH_BOB][4]));
        float sy = B[SY] * (1 + 0.030f * br + 0.11f * pu + 0.045f * bo);
        float sx = B[SX] * (1 - 0.022f * br - 0.07f * pu - 0.03f * bo);
        float rot = B[ROT]
                + CH[CH_SWAY][0] * (float) Math.sin(CH[CH_SWAY][4])
                + CH[CH_SHAKE][0] * (float) Math.sin(CH[CH_SHAKE][4])
                + CH[CH_NOD][0] * (float) Math.sin(CH[CH_NOD][4])
                + spinAngle()
                + swingShow() * 180f / (float) Math.PI;
        float ty = B[TY] - size * (0.06f * bo + 0.20f * CH[CH_HOP][0] * Math.abs((float) Math.sin(CH[CH_HOP][4])));
        xf[SX] = sx; xf[SY] = sy; xf[ROT] = rot; xf[TX] = B[TX]; xf[TY] = ty;
        xf[PX] = B[PX]; xf[PY] = B[PY]; xf[ALPHA] = B[ALPHA];
        return xf;
    }

    public void setSize(int px) {
        size = px;
        if (!docked) {
            frame[0] = clamp(frame[0], 0, stageW - frameW());
            frame[1] = clamp(frame[1], 0, stageH - frameH());
        } else {
            frameTx = dockedX(dockSide); frame[0] = frameTx;
            frameTy = clamp(frame[1], 0, stageH - frameH()); frame[1] = frameTy;
        }
        changed();
    }

    /** 屏幕转方向时换画布：保持原来的相对高度，并且直接贴到新方向的那一侧边 */
    public void setStage(int w, int h) {
        if (w <= 0 || h <= 0 || (w == stageW && h == stageH)) return;
        float cx = stageW > 0 ? (frame[0] + frameW() * 0.5f) / stageW : 0.5f;
        float cy = stageH > 0 ? (frame[1] + frameH() * 0.5f) / stageH : 0.62f;
        boolean left = cx < 0.5f;
        stageW = w;
        stageH = h;
        frame[1] = clamp(h * cy - frameH() * 0.5f, 0, h - frameH());
        frameTy = frame[1];
        if (docked) {
            dockSide = left ? "L" : "R";
            frame[0] = dockedX(dockSide);
            // 高度沿用上面按相对比例换算的结果，保留用户原来贴边的高度
        } else {
            frame[0] = left ? 2 : w - frameW() - 2;
        }
        frameTx = frame[0];
        frameSpring = false;
    }

    public void setFrame(float x, float y) {
        frame[0] = x; frame[1] = y; frameSpring = false;
    }

    public void setAutoWake() {
        lastInteract = t;
        nextMove = t + MOVE_AFTER;
    }
}
