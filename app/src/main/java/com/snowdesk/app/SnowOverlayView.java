package com.snowdesk.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

/**
 * Transparent View that runs and renders SnowWorld using Choreographer.
 * Supports passive overlay mode (30 FPS) and interactive Play Mode (60 FPS).
 */
public class SnowOverlayView extends View implements Choreographer.FrameCallback {
    public interface ExitPlayModeListener {
        void onExitPlayMode();
    }

    private final SnowWorld world = new SnowWorld();
    private boolean running = false;
    private boolean paused = false;
    private boolean playMode = false;
    private boolean showExitPill = true;
    private long lastFrameNs = 0L;
    private long lastDrawNs = 0L;

    private ExitPlayModeListener exitListener;
    private final RectF exitPillRect = new RectF();
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float density = 1.0f;

    public SnowOverlayView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);

        pillBgPaint.setStyle(Paint.Style.FILL);
        pillBgPaint.setColor(Color.argb(200, 16, 28, 48));

        pillBorderPaint.setStyle(Paint.Style.STROKE);
        pillBorderPaint.setColor(Color.argb(140, 168, 212, 255));
        pillBorderPaint.setStrokeWidth(1.2f * density);

        pillTextPaint.setColor(Color.WHITE);
        pillTextPaint.setTextSize(13.5f * density);
        pillTextPaint.setTextAlign(Paint.Align.CENTER);
        pillTextPaint.setFakeBoldText(true);
    }

    public SnowWorld getWorld() {
        return world;
    }

    public void setExitPlayModeListener(ExitPlayModeListener listener) {
        this.exitListener = listener;
    }

    public void setShowExitPill(boolean show) {
        this.showExitPill = show;
        invalidate();
    }

    public void setPlayMode(boolean playMode) {
        this.playMode = playMode;
        if (!playMode) {
            world.cancelHold();
        }
        invalidate();
    }

    public boolean isPlayMode() {
        return playMode;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        if (paused) {
            stopLoop();
        } else if (isAttachedToWindow()) {
            startLoop();
        }
    }

    public void startLoop() {
        if (running || paused) return;
        running = true;
        lastFrameNs = 0L;
        lastDrawNs = 0L;
        Choreographer.getInstance().postFrameCallback(this);
    }

    public void stopLoop() {
        if (!running) return;
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!paused) startLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopLoop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        // Scale relative to ~1080p desktop feel, tuned for phone DPI
        float scale = Math.max(0.85f, density * 0.55f);
        if (oldw == 0 || oldh == 0) {
            world.init(w, h, h, scale);
        } else {
            world.resize(w, h, h, scale);
        }
        float pillW = Math.min(w - 32 * density, 260 * density);
        float pillH = 38 * density;
        float top = 46 * density;
        exitPillRect.set((w - pillW) * 0.5f, top, (w + pillW) * 0.5f, top + pillH);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || paused) return;

        // 60 FPS in Play Mode, ~30 FPS in passive mode for battery savings
        long minIntervalNs = playMode ? 14_000_000L : 30_000_000L;
        if (lastDrawNs == 0L || (frameTimeNanos - lastDrawNs) >= minIntervalNs) {
            float dt = lastFrameNs == 0L
                    ? 0.033f
                    : (float) ((frameTimeNanos - lastFrameNs) * 1e-9);
            lastFrameNs = frameTimeNanos;
            lastDrawNs = frameTimeNanos;
            world.step(dt);
            invalidate();
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        world.render(canvas);

        if (playMode && showExitPill && exitPillRect.width() > 0) {
            float r = exitPillRect.height() * 0.5f;
            canvas.drawRoundRect(exitPillRect, r, r, pillBgPaint);
            canvas.drawRoundRect(exitPillRect, r, r, pillBorderPaint);
            float textY = exitPillRect.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) * 0.5f;
            canvas.drawText("❄ Режим игры • Выход", exitPillRect.centerX(), textY, pillTextPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!playMode) return false;
        float x = event.getX();
        float y = event.getY();
        double t = SystemClock.uptimeMillis() * 0.001;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (showExitPill && exitPillRect.contains(x, y)) {
                    if (exitListener != null) exitListener.onExitPlayMode();
                    return true;
                }
                world.touchDown(x, y, t);
                world.setCursor(x, y, t, true);
                return true;
            case MotionEvent.ACTION_MOVE:
                world.touchMove(x, y, t);
                world.setCursor(x, y, t, true);
                return true;
            case MotionEvent.ACTION_UP:
                world.touchUp(x, y, t);
                world.setCursor(x, y, t, false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                world.cancelHold();
                world.setCursor(x, y, t, false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }
}
