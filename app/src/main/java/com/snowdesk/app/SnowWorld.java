package com.snowdesk.app;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Faithful Android/Java port of SnowDesk's platform-independent snow simulation (src/sim.cpp),
 * with hardware-accelerated Canvas rendering.
 */
public class SnowWorld {
    private static final float FLAKE_MASS = 3.0f;
    private static final float PI = 3.14159265f;

    public static final int BALL_FLY = 0;
    public static final int BALL_REST = 1;
    public static final int BALL_HELD = 2;
    public static final int BALL_DEAD = 3;

    public static final class Particle {
        float x, y, vx, vy, mass, size, phase, amp, freq;
        int kind; // 0 = front flake, 1 = falling chunk, 2 = far flake
    }

    public static final class Ball {
        float x, y, vx, vy, vol, r;
        int state, support;
        boolean thrown;
        float noKick;
    }

    private static final class Sample {
        float x, y;
        double t;
        Sample(float x, float y, double t) { this.x = x; this.y = y; this.t = t; }
    }

    private int W = 0, H = 0, groundY = 0;
    private float S = 1.0f;
    private float intensity = 1.0f;
    private double time = 0;
    private float wind = 0;
    private int rng = 0x9E3779B9;

    private float[] ground = new float[0];
    private final ArrayList<Particle> parts = new ArrayList<>(512);
    private final ArrayList<Ball> balls = new ArrayList<>(32);
    private int held = -1;
    private boolean touchIsDown = false;
    private float mx = 0, my = 0;
    private final ArrayList<Sample> hist = new ArrayList<>(16);
    private int relaxDir = 0;

    private boolean cursorPhysics = true;
    private boolean cursorValid = false;
    private float curX = 0, curY = 0, curVx = 0, curVy = 0;
    private double curT = 0;

    // Reusable rendering objects to avoid per-frame GC allocations
    private final Path driftPath = new Path();
    private final Path driftEdgePath = new Path();
    private final Path carrotPath = new Path();
    private final Paint driftPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint driftEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flakePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ballPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ballRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint carrotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public SnowWorld() {
        driftPaint.setStyle(Paint.Style.FILL);
        driftEdgePaint.setStyle(Paint.Style.STROKE);
        driftEdgePaint.setColor(Color.argb(46, 90, 110, 140));
        driftEdgePaint.setStrokeCap(Paint.Cap.ROUND);
        driftEdgePaint.setStrokeJoin(Paint.Join.ROUND);

        haloPaint.setStyle(Paint.Style.FILL);
        flakePaint.setStyle(Paint.Style.FILL);

        ballPaint.setStyle(Paint.Style.FILL);
        ballRimPaint.setStyle(Paint.Style.STROKE);
        ballRimPaint.setColor(Color.argb(50, 110, 130, 160));

        coalPaint.setStyle(Paint.Style.FILL);
        coalPaint.setColor(Color.rgb(32, 32, 38));

        carrotPaint.setStyle(Paint.Style.FILL);
        carrotPaint.setColor(Color.rgb(240, 122, 32));
    }

    private static float clampf(float v, float a, float b) {
        return v < a ? a : (v > b ? b : v);
    }

    private static int clampi(int v, int a, int b) {
        return v < a ? a : (v > b ? b : v);
    }

    private float rnd() {
        rng ^= (rng << 13);
        rng ^= (rng >>> 17);
        rng ^= (rng << 5);
        return (rng >>> 8) * (1.0f / 16777216.0f);
    }

    private float rndr(float a, float b) {
        return a + (b - a) * rnd();
    }

    private float groundCap() {
        return Math.min(110.0f * S, groundY * 0.25f);
    }

    public synchronized void init(int w, int h, int gy, float scale) {
        W = w;
        H = h;
        groundY = gy;
        S = Math.max(0.5f, scale);
        ground = new float[Math.max(1, W)];
        parts.clear();
        balls.clear();
        held = -1;
        driftEdgePaint.setStrokeWidth(Math.max(1.2f, 1.2f * S));
        ballRimPaint.setStrokeWidth(Math.max(1.0f, 1.2f * S));

        int target = targetFlakeCount();
        for (int i = 0; i < target; i++) {
            spawnFlake(true);
        }
    }

    public synchronized void resize(int w, int h, int gy, float scale) {
        if (W <= 0) {
            init(w, h, gy, scale);
            return;
        }
        float[] old = ground;
        int oldW = W;
        W = w;
        H = h;
        groundY = gy;
        S = Math.max(0.5f, scale);
        ground = new float[Math.max(1, W)];
        if (oldW > 0 && old.length > 0) {
            for (int x = 0; x < W; x++) {
                ground[x] = old[Math.min(oldW - 1, x * oldW / W)];
            }
        }
        for (int i = 0; i < balls.size(); i++) {
            Ball b = balls.get(i);
            b.x = clampf(b.x, b.r, W - b.r);
            if (b.state == BALL_REST && b.support < 0) {
                restPosition(b);
            }
        }
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (parts.get(i).kind == 1) {
                parts.set(i, parts.get(parts.size() - 1));
                parts.remove(parts.size() - 1);
            }
        }
    }

    private int targetFlakeCount() {
        // Scale nicely for phone screens while staying true to SnowDesk density
        float areaScale = ((float) W * H) / (1920.0f * 1080.0f);
        float densityBoost = Math.max(0.75f, areaScale);
        int target = (int) (intensity * 220.0f * densityBoost);
        return clampi(target, 0, 1500);
    }

    private void spawnFlake(boolean anywhere) {
        Particle p = new Particle();
        p.kind = rnd() < 0.62f ? 0 : 2;
        p.size = (p.kind == 0 ? (1.4f + rnd() * 1.4f) : (0.9f + rnd() * 0.9f)) * S;
        p.x = rndr(-60.0f, W + 60.0f);
        p.y = anywhere ? rndr(-20.0f, groundY) : rndr(-30.0f, -4.0f);
        p.vy = (30.0f + (p.size / S) * 22.0f + rndr(0, 12)) * S;
        p.vx = 0;
        p.phase = rndr(0, 2 * PI);
        p.amp = (8.0f + rnd() * 16.0f) * S;
        p.freq = 0.6f + rnd() * 1.3f;
        p.mass = FLAKE_MASS * S;
        parts.add(p);
    }

    private void spawnChunk(float x, float y, float vx, float vy, float mass) {
        if (parts.size() > 2500) return;
        Particle p = new Particle();
        p.kind = 1;
        p.x = x;
        p.y = y;
        p.vx = vx;
        p.vy = vy;
        p.mass = mass;
        p.size = clampf(0.8f * (float) Math.sqrt(mass), 1.0f * S, 3.2f * S);
        parts.add(p);
    }

    private void deposit(float[] h, int c, float m, float cap) {
        int n = h.length;
        int rad = m <= 4.0f * S ? 1 : Math.min(6, (int) Math.sqrt(m));
        float wsum = 0;
        for (int k = -rad; k <= rad; k++) wsum += (rad + 1 - Math.abs(k));
        for (int k = -rad; k <= rad; k++) {
            int i = c + k;
            if (i < 0 || i >= n) continue;
            float add = m * (rad + 1 - Math.abs(k)) / wsum;
            if (h[i] < cap) h[i] = Math.min(cap, h[i] + add);
        }
    }

    private void relax(float[] h, float slope) {
        int n = h.length;
        if (n < 2) return;
        if ((relaxDir & 1) != 0) {
            for (int i = 0; i < n - 1; i++) {
                float d = h[i] - h[i + 1];
                if (d > slope) {
                    float m = (d - slope) * 0.3f;
                    h[i] -= m;
                    h[i + 1] += m;
                } else if (d < -slope) {
                    float m = (-d - slope) * 0.3f;
                    h[i] += m;
                    h[i + 1] -= m;
                }
            }
        } else {
            for (int i = n - 2; i >= 0; i--) {
                float d = h[i] - h[i + 1];
                if (d > slope) {
                    float m = (d - slope) * 0.3f;
                    h[i] -= m;
                    h[i + 1] += m;
                } else if (d < -slope) {
                    float m = (-d - slope) * 0.3f;
                    h[i] += m;
                    h[i + 1] -= m;
                }
            }
        }
        for (int i = 0; i < n - 1; i++) {
            float f = 0.08f * (h[i] - h[i + 1]);
            h[i] -= f;
            h[i + 1] += f;
        }
    }

    private int slideDown(float[] h, int c) {
        final float loose = 0.3f;
        int n = h.length;
        for (int step = 0; step < 120; step++) {
            float hc = h[c];
            float dl = c > 0 ? hc - h[c - 1] : 0.0f;
            float dr = c < n - 1 ? hc - h[c + 1] : 0.0f;
            if (dl <= loose && dr <= loose) break;
            int dir = (dl > dr) ? -1 : (dr > dl ? 1 : ((step & 1) != 0 ? 1 : -1));
            c += dir;
            if (c < 0) return 0;
            if (c >= n) return n - 1;
        }
        return c;
    }

    private boolean landLoose(float[] h, int c, float m, float cap) {
        while (m > 0.001f) {
            float piece = Math.min(m, 0.25f);
            m -= piece;
            int at = slideDown(h, c);
            if (h[at] < cap) h[at] = Math.min(cap, h[at] + piece);
            c = at;
        }
        return true;
    }

    private boolean tryLand(Particle p) {
        int cx = (int) Math.floor(p.x);
        if (cx < 0 || cx >= W) return false;
        float gs = groundY - ground[cx];
        if (p.y >= gs) {
            if (p.kind == 1) return landLoose(ground, cx, p.mass, groundCap());
            deposit(ground, cx, p.mass, groundCap());
            return true;
        }
        return false;
    }

    public synchronized void setCursor(float x, float y, double t, boolean valid) {
        if (valid && cursorValid && t > curT) {
            float dt = (float) (t - curT);
            if (dt > 0.001f) {
                float k = Math.min(1.0f, dt / 0.05f);
                curVx += ((x - curX) / dt - curVx) * k;
                curVy += ((y - curY) / dt - curVy) * k;
            }
        } else {
            curVx = 0;
            curVy = 0;
        }
        curX = x;
        curY = y;
        curT = t;
        cursorValid = valid;
    }

    private void cursorStep(float dt) {
        if (!cursorPhysics || !cursorValid || held >= 0) return;
        final float R = 14.0f * S;
        final float ox = curX, oy = curY;
        float speed = (float) Math.sqrt(curVx * curVx + curVy * curVy);

        for (int i = 0; i < parts.size(); i++) {
            Particle p = parts.get(i);
            float dx = p.x - ox, dy = p.y - oy;
            float d2 = dx * dx + dy * dy;
            if (d2 >= R * R) continue;
            float d = (float) Math.sqrt(d2);
            float nx = d > 1e-3f ? dx / d : 0.0f;
            float ny = d > 1e-3f ? dy / d : -1.0f;
            p.x = ox + nx * R;
            p.y = oy + ny * R;
            if (p.kind == 1) {
                float vn = (p.vx - curVx) * nx + (p.vy - curVy) * ny;
                if (vn < 0) {
                    p.vx -= 1.5f * vn * nx;
                    p.vy -= 1.5f * vn * ny;
                }
            } else {
                p.x += (nx >= 0 ? 1.0f : -1.0f) * 25.0f * S * dt;
            }
        }

        if (speed > 300.0f * S) {
            int x0 = Math.max(0, (int) (ox - R));
            int x1 = Math.min(W - 1, (int) (ox + R));
            float carried = 0, cxSum = 0;
            for (int col = x0; col <= x1; col++) {
                float dx = col + 0.5f - ox;
                float dy = (float) Math.sqrt(Math.max(0.0f, R * R - dx * dx));
                float surf = groundY - ground[col];
                float lo = Math.max(surf, oy - dy);
                float hi = Math.min((float) groundY, oy + dy);
                float ov = hi - lo;
                if (ov > 0) {
                    float take = Math.min(ov, ground[col]);
                    ground[col] -= take;
                    carried += take;
                    cxSum += take * col;
                }
            }
            if (carried > 0.5f) {
                float mx_ = cxSum / carried;
                int n = Math.min(40, Math.max(1, (int) (carried / 3.0f)));
                float m = carried / n;
                float vx = clampf(curVx, -900.0f * S, 900.0f * S);
                float vy = clampf(curVy, -900.0f * S, 900.0f * S);
                for (int k = 0; k < n; k++) {
                    spawnChunk(
                            mx_ + rndr(-R, R) * 0.6f,
                            oy - R - rndr(0, 4) * S,
                            vx * rndr(0.3f, 0.7f) + rndr(-60, 60) * S,
                            Math.min(vy * 0.4f, 0.0f) - rndr(80, 220) * S,
                            m
                    );
                }
            }
        }

        for (int i = 0; i < balls.size(); i++) {
            Ball b = balls.get(i);
            if (b.state == BALL_DEAD || b.state == BALL_HELD) continue;
            float dx = b.x - ox, dy = b.y - oy;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            float minD = b.r + R * 0.7f;
            if (d >= minD || d < 1e-3f) continue;
            float nx = dx / d;
            if (b.noKick > 0 || speed < 500.0f * S) continue;
            b.x = ox + nx * minD;
            if (b.state == BALL_REST) {
                b.state = BALL_FLY;
                b.support = -1;
                b.vy = -40.0f * S;
            }
            b.thrown = false;
            b.vx = b.vx * 0.3f + curVx * 0.7f;
            b.vy = Math.min(b.vy, curVy * 0.5f);
        }
    }

    public synchronized void step(float dt) {
        if (W <= 0) return;
        dt = clampf(dt, 0.001f, 0.05f);
        time += dt;
        wind = (float) (14.0 * Math.sin(time * 0.05) + 7.0 * Math.sin(time * 0.13 + 1.3)) * S;

        int flakes = 0;
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i).kind != 1) flakes++;
        }
        int target = targetFlakeCount();
        int deficit = target - flakes;
        int maxSpawn = Math.max(1, (int) (target * dt * 0.25f) + 1);
        for (int i = 0; i < deficit && i < maxSpawn; i++) {
            spawnFlake(false);
        }

        float g = 1000.0f * S;
        for (int i = 0; i < parts.size(); ) {
            Particle p = parts.get(i);
            if (p.kind != 1) {
                p.x += (wind + (float) Math.sin(time * p.freq + p.phase) * p.amp) * dt;
                p.y += p.vy * dt;
                if (p.x < -60) p.x += W + 120;
                if (p.x > W + 60) p.x -= W + 120;
            } else {
                p.vy = Math.min(p.vy + g * dt, 900.0f * S);
                p.vx *= 0.995f;
                p.x += p.vx * dt;
                p.y += p.vy * dt;
                if (p.x < 0) { p.x = 0; p.vx = -p.vx * 0.3f; }
                if (p.x > W - 1) { p.x = W - 1; p.vx = -p.vx * 0.3f; }
            }
            boolean gone = false;
            if (p.y > -2 && tryLand(p)) gone = true;
            else if (p.y > H + 20) gone = true;
            if (gone) {
                int last = parts.size() - 1;
                parts.set(i, parts.get(last));
                parts.remove(last);
            } else {
                i++;
            }
        }

        cursorStep(dt);

        relaxDir++;
        relax(ground, 1.3f);

        stepBalls(dt);
    }

    private void restPosition(Ball b) {
        int gx = clampi((int) b.x, 0, W - 1);
        b.y = groundY - ground[gx] - b.r * 0.75f;
    }

    private boolean isSupporting(int idx) {
        for (int j = 0; j < balls.size(); j++) {
            if (j != idx && balls.get(j).state == BALL_REST && balls.get(j).support == idx) {
                return true;
            }
        }
        return false;
    }

    private boolean isTopOfStack(int idx) {
        Ball b = balls.get(idx);
        return b.state == BALL_REST && b.support >= 0 && !isSupporting(idx);
    }

    private void collect(Ball b, float dt) {
        final float maxVol = PI * (60.0f * S) * (60.0f * S);
        if (b.vol >= maxVol) return;
        float R = Math.max(22.0f * S, b.r + 12.0f * S);
        float rate = 65.0f * S * dt;
        int x0 = clampi((int) (b.x - R), 0, W - 1);
        int x1 = clampi((int) (b.x + R), 0, W - 1);
        for (int cx = x0; cx <= x1; cx++) {
            float dx = cx + 0.5f - b.x;
            if (Math.abs(dx) > R) continue;
            float dy = (float) Math.sqrt(R * R - dx * dx);
            float surf = groundY - ground[cx];
            float lo = Math.max(surf, b.y - dy);
            float hi = Math.min((float) groundY, b.y + dy);
            float ov = hi - lo;
            if (ov > 0) {
                float take = Math.min(Math.min(ov, ground[cx]), rate);
                ground[cx] -= take;
                b.vol += take;
            }
        }
    }

    private void splat(int idx, float nx, float ny) {
        Ball b = balls.get(idx);
        if (b.state == BALL_DEAD) return;
        int n = clampi((int) (b.vol / 6.0f), 8, 220);
        float m = b.vol * 0.65f / n;
        float tx = -ny, ty = nx;
        float vt = b.vx * tx + b.vy * ty;
        float vn = Math.abs(b.vx * nx + b.vy * ny);
        float base = (float) Math.atan2(ny, nx);
        for (int k = 0; k < n; k++) {
            float a = base + rndr(-1.35f, 1.35f);
            float sp = rndr(40.0f, 140.0f) * S + vn * rndr(0.05f, 0.22f);
            float ox = rndr(-0.7f, 0.7f) * b.r;
            float on = rndr(0.0f, 0.35f) * b.r + 1.5f * S;
            spawnChunk(
                    b.x + tx * ox + nx * on,
                    b.y + ty * ox + ny * on,
                    (float) Math.cos(a) * sp + tx * vt * rndr(0.15f, 0.45f),
                    (float) Math.sin(a) * sp + ty * vt * rndr(0.15f, 0.45f),
                    m
            );
        }
        b.state = BALL_DEAD;
        if (held == idx) held = -1;
        for (int j = 0; j < balls.size(); j++) {
            Ball o = balls.get(j);
            if (o.support == idx) {
                o.support = -1;
                if (o.state == BALL_REST) {
                    o.state = BALL_FLY;
                    o.thrown = false;
                }
            }
        }
    }

    private void compactBalls() {
        int[] remap = new int[balls.size()];
        Arrays.fill(remap, -1);
        int n = 0;
        for (int i = 0; i < balls.size(); i++) {
            if (balls.get(i).state != BALL_DEAD) remap[i] = n++;
        }
        ArrayList<Ball> out = new ArrayList<>(n);
        for (int i = 0; i < balls.size(); i++) {
            Ball b = balls.get(i);
            if (b.state == BALL_DEAD) continue;
            if (b.support >= 0) {
                b.support = remap[b.support];
                if (b.support < 0 && b.state == BALL_REST) b.state = BALL_FLY;
            }
            out.add(b);
        }
        if (held >= 0) held = remap[held];
        balls.clear();
        balls.addAll(out);
    }

    private void stepBalls(float dt) {
        final float G = 1500.0f * S;
        final float splatSpeed = 700.0f * S;
        boolean anyDead = false;

        for (int i = 0; i < balls.size(); i++) {
            Ball b = balls.get(i);
            if (b.state == BALL_DEAD) continue;
            b.r = (float) Math.sqrt(b.vol / PI);
            if (b.noKick > 0) b.noKick -= dt;

            if (b.state == BALL_HELD) {
                b.x = mx;
                b.y = my;
                if (touchIsDown) collect(b, dt);
                b.r = (float) Math.sqrt(b.vol / PI);
                continue;
            }
            if (b.state == BALL_REST) {
                if (b.support >= 0) {
                    Ball s = balls.get(b.support);
                    if (s.state != BALL_REST) {
                        b.state = BALL_FLY;
                        b.support = -1;
                        b.vx = 0;
                        b.vy = 0;
                        b.thrown = false;
                    } else {
                        b.x = s.x;
                        b.y = s.y - (s.r + b.r) * 0.82f;
                    }
                } else {
                    int gx = clampi((int) b.x, 0, W - 1);
                    float target = groundY - ground[gx] - b.r * 0.75f;
                    if (target > b.y + 2.0f * S) {
                        b.state = BALL_FLY;
                        b.vx = 0;
                        b.vy = 0;
                        b.thrown = false;
                    }
                }
                continue;
            }

            // Flying
            b.vy += G * dt;
            b.vx *= 0.999f;
            b.x += b.vx * dt;
            b.y += b.vy * dt;
            if (b.x - b.r < 0) { b.x = b.r; b.vx = -b.vx * 0.35f; }
            if (b.x + b.r > W) { b.x = W - b.r; b.vx = -b.vx * 0.35f; }
            float speed = (float) Math.sqrt(b.vx * b.vx + b.vy * b.vy);

            boolean done = false;
            for (int j = 0; j < balls.size() && !done; j++) {
                if (j == i) continue;
                Ball o = balls.get(j);
                if (o.state != BALL_REST) continue;
                float dx = b.x - o.x, dy = b.y - o.y;
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                if (d >= b.r + o.r * 0.95f || d < 1e-3f) continue;
                if (b.thrown && speed > splatSpeed) {
                    if (speed > 1200.0f * S) splat(j, 0, -1);
                    splat(i, 0, -1);
                    anyDead = true;
                    done = true;
                } else if (dy < 0 && Math.abs(dx) < o.r * 0.85f) {
                    b.state = BALL_REST;
                    b.support = j;
                    b.vx = 0;
                    b.vy = 0;
                    b.x = o.x;
                    b.y = o.y - (o.r + b.r) * 0.82f;
                    done = true;
                } else {
                    float nx = dx / d, ny = dy / d;
                    b.x = o.x + nx * (b.r + o.r);
                    b.y = o.y + ny * (b.r + o.r);
                    float vn = b.vx * nx + b.vy * ny;
                    if (vn < 0) {
                        b.vx -= 1.4f * vn * nx;
                        b.vy -= 1.4f * vn * ny;
                    }
                }
            }
            if (done) continue;

            int gx = clampi((int) b.x, 0, W - 1);
            float gs = groundY - ground[gx];
            if (b.y + b.r * 0.75f >= gs) {
                if (b.thrown && speed > splatSpeed) {
                    splat(i, 0, -1);
                    anyDead = true;
                    continue;
                }
                b.y = gs - b.r * 0.75f;
                b.vy = 0;
                if (Math.abs(b.vx) > 35.0f * S) {
                    b.vx *= (float) Math.exp(-1.6f * dt);
                    float take = Math.min(ground[gx], Math.abs(b.vx) * dt * 0.03f);
                    ground[gx] -= take;
                    b.vol += take;
                    b.thrown = false;
                } else {
                    b.state = BALL_REST;
                    b.support = -1;
                    b.vx = 0;
                }
                continue;
            }
            if (b.y > H + b.r) {
                b.state = BALL_DEAD;
                anyDead = true;
            }
        }
        if (anyDead) compactBalls();
    }

    public synchronized void touchDown(float x, float y, double t) {
        mx = x;
        my = y;
        touchIsDown = true;
        hist.clear();
        hist.add(new Sample(x, y, t));
        if (held >= 0) return;

        for (int i = balls.size() - 1; i >= 0; i--) {
            Ball b = balls.get(i);
            if (b.state == BALL_DEAD || b.state == BALL_HELD) continue;
            float dx = x - b.x, dy = y - b.y;
            float hitR = b.r + 12.0f * S;
            if (dx * dx + dy * dy < hitR * hitR) {
                for (int j = 0; j < balls.size(); j++) {
                    Ball o = balls.get(j);
                    if (o.support == i) {
                        o.support = -1;
                        o.state = BALL_FLY;
                        o.vx = 0;
                        o.vy = 0;
                        o.thrown = false;
                    }
                }
                b.state = BALL_HELD;
                b.support = -1;
                held = i;
                return;
            }
        }
        if (balls.size() >= 40) return;
        Ball b = new Ball();
        b.x = x;
        b.y = y;
        b.state = BALL_HELD;
        b.support = -1;
        balls.add(b);
        held = balls.size() - 1;
    }

    public synchronized void touchMove(float x, float y, double t) {
        mx = x;
        my = y;
        hist.add(new Sample(x, y, t));
        while (hist.size() > 2 && t - hist.get(0).t > 0.15) {
            hist.remove(0);
        }
    }

    public synchronized void touchUp(float x, float y, double t) {
        touchMove(x, y, t);
        touchIsDown = false;
        if (held < 0) return;
        Ball b = balls.get(held);
        if (b.vol < 25.0f * S) {
            if (b.vol > 0) spawnChunk(b.x, b.y, 0, 0, b.vol);
            b.state = BALL_DEAD;
            held = -1;
            compactBalls();
            return;
        }
        float vx = 0, vy = 0;
        for (int i = 0; i < hist.size(); i++) {
            Sample s = hist.get(i);
            double dt = t - s.t;
            if (dt <= 0.1 && dt > 0.008) {
                vx = (float) ((x - s.x) / dt);
                vy = (float) ((y - s.y) / dt);
                break;
            }
        }
        float sp = (float) Math.sqrt(vx * vx + vy * vy);
        float maxSp = 3500.0f * S;
        if (sp > maxSp) {
            vx *= maxSp / sp;
            vy *= maxSp / sp;
        }
        b.vx = vx;
        b.vy = vy;
        b.state = BALL_FLY;
        b.support = -1;
        b.thrown = sp > 350.0f * S;
        b.noKick = 0.8f;
        held = -1;
    }

    public synchronized void cancelHold() {
        touchIsDown = false;
        if (held >= 0) {
            Ball b = balls.get(held);
            b.state = BALL_FLY;
            b.vx = 0;
            b.vy = 0;
            b.thrown = false;
            b.noKick = 0.8f;
            held = -1;
        }
    }

    public synchronized void clearSnow() {
        Arrays.fill(ground, 0.0f);
        balls.clear();
        held = -1;
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (parts.get(i).kind == 1) {
                parts.set(i, parts.get(parts.size() - 1));
                parts.remove(parts.size() - 1);
            }
        }
    }

    public synchronized void addDrift() {
        if (W <= 0) return;
        float p1 = rndr(0, 6.28f), p2 = rndr(0, 6.28f);
        float cap = groundCap();
        for (int x = 0; x < W; x++) {
            float add = (22.0f + 9.0f * (float) Math.sin(x * 0.006f / S + p1)
                    + 5.0f * (float) Math.sin(x * 0.023f / S + p2)) * S;
            ground[x] = Math.min(cap, ground[x] + add);
        }
    }

    public synchronized void setIntensity(float k) {
        intensity = clampf(k, 0.0f, 3.5f);
    }

    public synchronized float getIntensity() {
        return intensity;
    }

    public synchronized byte[] save() {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(bos);
            dos.writeBytes("SNOWDSK1");
            dos.writeInt(W);
            for (int x = 0; x < W; x++) dos.writeFloat(ground[x] / S);

            int[] idx = new int[balls.size()];
            Arrays.fill(idx, -1);
            int n = 0;
            for (int i = 0; i < balls.size(); i++) {
                if (balls.get(i).state == BALL_REST) idx[i] = n++;
            }
            dos.writeInt(n);
            for (int i = 0; i < balls.size(); i++) {
                if (idx[i] < 0) continue;
                Ball b = balls.get(i);
                int sup = b.support >= 0 ? idx[b.support] : -1;
                dos.writeFloat(b.x / W);
                dos.writeFloat((b.y - groundY) / S);
                dos.writeFloat(b.vol / (S * S));
                dos.writeInt(sup);
            }
            dos.flush();
            return bos.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    public synchronized boolean load(byte[] data) {
        if (data == null || data.length < 16 || W <= 0) return false;
        try {
            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data));
            byte[] magic = new byte[8];
            dis.readFully(magic);
            if (!"SNOWDSK1".equals(new String(magic))) return false;
            int w = dis.readInt();
            if (w <= 0 || w > 100000) return false;
            float[] g = new float[w];
            for (int i = 0; i < w; i++) g[i] = dis.readFloat();
            int n = dis.readInt();
            if (n < 0 || n > 1000) return false;
            ArrayList<Ball> bs = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Ball b = new Ball();
                b.x = dis.readFloat() * W;
                b.y = groundY + dis.readFloat() * S;
                b.vol = dis.readFloat() * S * S;
                b.support = dis.readInt();
                b.state = BALL_REST;
                b.r = (float) Math.sqrt(Math.max(0.0f, b.vol) / PI);
                if (b.support >= i) b.support = -1;
                bs.add(b);
            }
            float cap = groundCap();
            for (int x = 0; x < W; x++) {
                ground[x] = Math.min(cap, Math.max(0.0f, g[Math.min(w - 1, x * w / W)] * S));
            }
            balls.clear();
            balls.addAll(bs);
            held = -1;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public synchronized void render(Canvas canvas) {
        if (W <= 0 || H <= 0) return;

        // 1. Snow drift on ground
        float maxH = 0;
        for (int x = 0; x < W; x++) {
            if (ground[x] > maxH) maxH = ground[x];
        }
        if (maxH > 0.2f) {
            driftPath.rewind();
            driftEdgePath.rewind();
            int stepX = Math.max(1, W / 270);
            driftPath.moveTo(0, groundY);
            float y0 = groundY - ground[0];
            driftPath.lineTo(0, y0);
            driftEdgePath.moveTo(0, y0 - 0.6f * S);

            for (int x = stepX; x < W; x += stepX) {
                float y = groundY - ground[x];
                driftPath.lineTo(x, y);
                driftEdgePath.lineTo(x, y - 0.6f * S);
            }
            float yLast = groundY - ground[W - 1];
            driftPath.lineTo(W, yLast);
            driftEdgePath.lineTo(W, yLast - 0.6f * S);
            driftPath.lineTo(W, H);
            driftPath.lineTo(0, H);
            driftPath.close();

            float topY = Math.max(0, groundY - maxH);
            driftPaint.setShader(new LinearGradient(
                    0, topY, 0, groundY,
                    Color.argb(248, 255, 255, 255),
                    Color.argb(248, 205, 222, 242),
                    Shader.TileMode.CLAMP
            ));
            canvas.drawPath(driftPath, driftPaint);
            canvas.drawPath(driftEdgePath, driftEdgePaint);
        }

        // 2. Falling snowflakes & chunks
        for (int i = 0; i < parts.size(); i++) {
            Particle p = parts.get(i);
            float a = p.kind == 2 ? 0.7f : 0.92f;
            float r = p.size * 0.65f;
            haloPaint.setColor(Color.argb((int) (56 * a), 90, 110, 140));
            canvas.drawCircle(p.x, p.y + 0.35f * S, r + 1.0f * S, haloPaint);
            flakePaint.setColor(Color.argb((int) (255 * a), 255, 255, 255));
            canvas.drawCircle(p.x, p.y, r, flakePaint);
        }

        // 3. Snowballs & snowmen
        for (int i = 0; i < balls.size(); i++) {
            Ball b = balls.get(i);
            if (b.state == BALL_DEAD || b.r < 1.5f) continue;

            ballPaint.setShader(new RadialGradient(
                    b.x - b.r * 0.28f,
                    b.y - b.r * 0.32f,
                    Math.max(1.0f, b.r * 1.35f),
                    Color.rgb(255, 255, 255),
                    Color.rgb(190, 206, 228),
                    Shader.TileMode.CLAMP
            ));
            canvas.drawCircle(b.x, b.y, b.r, ballPaint);
            canvas.drawCircle(b.x, b.y, b.r, ballRimPaint);

            if (b.r < 8 * S) continue;
            if (isTopOfStack(i)) {
                // Snowman head: eyes, carrot nose, smile
                float er = Math.max(1.3f * S, b.r * 0.09f);
                canvas.drawCircle(b.x - 0.32f * b.r, b.y - 0.2f * b.r, er, coalPaint);
                canvas.drawCircle(b.x + 0.12f * b.r, b.y - 0.2f * b.r, er, coalPaint);

                carrotPath.rewind();
                carrotPath.moveTo(b.x - 0.08f * b.r, b.y - 0.02f * b.r);
                carrotPath.lineTo(b.x - 0.08f * b.r, b.y + 0.16f * b.r);
                carrotPath.lineTo(b.x + 0.55f * b.r, b.y + 0.10f * b.r);
                carrotPath.close();
                canvas.drawPath(carrotPath, carrotPaint);

                float mr = Math.max(0.9f * S, b.r * 0.045f);
                for (int k = 0; k < 5; k++) {
                    float ang = 0.35f + k * 0.6f;
                    canvas.drawCircle(
                            b.x - 0.1f * b.r + (float) Math.cos(ang) * 0.38f * b.r,
                            b.y + 0.08f * b.r + (float) Math.sin(ang) * 0.32f * b.r,
                            mr,
                            coalPaint
                    );
                }
            } else if (b.state == BALL_REST && b.support >= 0) {
                // Middle ball: 3 coal buttons
                float br = Math.max(1.2f * S, b.r * 0.07f);
                for (int k = -1; k <= 1; k++) {
                    canvas.drawCircle(b.x, b.y + k * 0.32f * b.r, br, coalPaint);
                }
            }
        }
    }
}
