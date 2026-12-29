package com.snowdesk.app;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Main control panel for SnowDesk Android.
 */
public class MainActivity extends Activity {
    private static final int REQ_OVERLAY = 101;
    private static final int REQ_NOTIF = 102;

    private static final float[] INTENSITIES = { 0.45f, 1.0f, 1.8f, 2.8f };
    private static final String[] INTENSITY_LABELS = { "Лёгкий", "Обычный", "Сильный", "Метель" };

    private TextView statusBadge;
    private Button toggleOverlayBtn;
    private Button toggleHideBtn;
    private Button togglePlayBtn;
    private Button[] intensityBtns = new Button[4];
    private SnowOverlayView previewSnow;
    private float dp;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;

        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { Color.parseColor("#0B1424"), Color.parseColor("#13233C") }
        );
        root.setBackground(bg);

        // Live snow preview in background of the app when system overlay is off
        previewSnow = new SnowOverlayView(this);
        previewSnow.setShowExitPill(false);
        previewSnow.setPlayMode(false);
        root.addView(previewSnow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        content.setPadding(pad, dp(48), pad, dp(32));

        // Header
        TextView title = new TextView(this);
        title.setText("❄ SnowDesk");
        title.setTextColor(Color.WHITE);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Снег поверх всех приложений на телефоне");
        subtitle.setTextColor(Color.parseColor("#A7C4E5"));
        subtitle.setTextSize(14);
        subtitle.setPadding(0, dp(4), 0, dp(14));
        content.addView(subtitle);

        // Status pill
        statusBadge = new TextView(this);
        statusBadge.setTextSize(13);
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        statusBadge.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.bottomMargin = dp(18);
        content.addView(statusBadge, badgeLp);

        // Primary Start/Stop button
        toggleOverlayBtn = makeButton("", Color.parseColor("#2B7FFF"), Color.WHITE, 16);
        toggleOverlayBtn.setOnClickListener(v -> onToggleOverlay());
        content.addView(toggleOverlayBtn, marginBottom(dp(12)));

        // Volume double-press info card
        LinearLayout tipCard = makeCard();
        TextView tipTitle = new TextView(this);
        tipTitle.setText("🔊  2× нажатие громкости — скрыть снег");
        tipTitle.setTextColor(Color.parseColor("#E6F2FF"));
        tipTitle.setTextSize(15);
        tipTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tipCard.addView(tipTitle);

        TextView tipDesc = new TextView(this);
        tipDesc.setText("Быстро нажмите кнопку громкости два раза подряд в любом приложении — снег мгновенно пропадёт. Повторное двойное нажатие вернёт его обратно.");
        tipDesc.setTextColor(Color.parseColor("#9DB8D6"));
        tipDesc.setTextSize(13);
        tipDesc.setPadding(0, dp(6), 0, 0);
        tipCard.addView(tipDesc);
        content.addView(tipCard, marginBottom(dp(14)));

        // Controls card
        LinearLayout ctrlCard = makeCard();

        toggleHideBtn = makeButton("Скрыть снег", Color.parseColor("#1E3352"), Color.WHITE, 14);
        toggleHideBtn.setOnClickListener(v -> sendServiceAction(SnowOverlayService.ACTION_TOGGLE_HIDE));
        ctrlCard.addView(toggleHideBtn, marginBottom(dp(10)));

        togglePlayBtn = makeButton("⛄ Режим игры (лепить снежки)", Color.parseColor("#1E3352"), Color.WHITE, 14);
        togglePlayBtn.setOnClickListener(v -> {
            if (!SnowOverlayService.isRunning()) {
                Toast.makeText(this, "Сначала включите снег на экране", Toast.LENGTH_SHORT).show();
                return;
            }
            sendServiceAction(SnowOverlayService.ACTION_TOGGLE_PLAY);
        });
        ctrlCard.addView(togglePlayBtn, marginBottom(dp(14)));

        // Intensity label & row
        TextView intLabel = new TextView(this);
        intLabel.setText("Сила снегопада");
        intLabel.setTextColor(Color.parseColor("#A7C4E5"));
        intLabel.setTextSize(13);
        intLabel.setPadding(0, 0, 0, dp(8));
        ctrlCard.addView(intLabel);

        LinearLayout intRow = new LinearLayout(this);
        intRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = makeButton(INTENSITY_LABELS[i], Color.parseColor("#1A2D49"), Color.WHITE, 12);
            b.setPadding(dp(4), dp(10), dp(4), dp(10));
            b.setOnClickListener(v -> setIntensity(INTENSITIES[idx]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            intRow.addView(b, lp);
            intensityBtns[i] = b;
        }
        ctrlCard.addView(intRow, marginBottom(dp(14)));

        // Drift & Clear row
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        Button driftBtn = makeButton("Насыпать сугроб", Color.parseColor("#1E3352"), Color.WHITE, 13);
        driftBtn.setOnClickListener(v -> {
            previewSnow.getWorld().addDrift();
            if (SnowOverlayService.isRunning()) sendServiceAction(SnowOverlayService.ACTION_ADD_DRIFT);
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(6);
        actionRow.addView(driftBtn, lp1);

        Button clearBtn = makeButton("Убрать снег", Color.parseColor("#35243A"), Color.parseColor("#FFB4C4"), 13);
        clearBtn.setOnClickListener(v -> {
            previewSnow.getWorld().clearSnow();
            if (SnowOverlayService.isRunning()) sendServiceAction(SnowOverlayService.ACTION_CLEAR_SNOW);
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = dp(6);
        actionRow.addView(clearBtn, lp2);

        ctrlCard.addView(actionRow);
        content.addView(ctrlCard, marginBottom(dp(14)));

        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(SnowOverlayService.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(stateReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null
                && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                VolumeDoublePressDetector.onVolumePress(this);
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void onToggleOverlay() {
        if (SnowOverlayService.isRunning()) {
            Intent i = new Intent(this, SnowOverlayService.class);
            i.setAction(SnowOverlayService.ACTION_STOP);
            startService(i);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разрешите SnowDesk отображение поверх других приложений", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())
            );
            startActivityForResult(intent, REQ_OVERLAY);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF);
        }
        startSnowService();
    }

    private void startSnowService() {
        Intent i = new Intent(this, SnowOverlayService.class);
        i.setAction(SnowOverlayService.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }

    private void sendServiceAction(String action) {
        if (!SnowOverlayService.isRunning()) return;
        Intent i = new Intent(this, SnowOverlayService.class);
        i.setAction(action);
        startService(i);
    }

    private void setIntensity(float k) {
        previewSnow.getWorld().setIntensity(k);
        getSharedPreferences("snowdesk_prefs", MODE_PRIVATE).edit().putFloat("intensity", k).apply();
        if (SnowOverlayService.isRunning()) {
            Intent i = new Intent(this, SnowOverlayService.class);
            i.setAction(SnowOverlayService.ACTION_SET_INTENSITY);
            i.putExtra(SnowOverlayService.EXTRA_INTENSITY, k);
            startService(i);
        } else {
            refreshUi();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY && Settings.canDrawOverlays(this)) {
            startSnowService();
        }
    }

    private void refreshUi() {
        boolean running = SnowOverlayService.isRunning();
        boolean hidden = SnowOverlayService.isSnowHidden();
        boolean play = SnowOverlayService.isPlayMode();
        float curIntensity = running
                ? SnowOverlayService.getIntensity()
                : getSharedPreferences("snowdesk_prefs", MODE_PRIVATE).getFloat("intensity", 1.0f);

        previewSnow.setVisibility(running ? View.GONE : View.VISIBLE);
        previewSnow.setPaused(running);

        if (!running) {
            statusBadge.setText("●  Остановлен");
            statusBadge.setTextColor(Color.parseColor("#B0C4DE"));
            statusBadge.setBackground(roundRect(Color.parseColor("#1D2E47"), 20));
            toggleOverlayBtn.setText("❄  Включить снег на экране");
            toggleOverlayBtn.setBackground(roundRect(Color.parseColor("#2B7FFF"), 14));
        } else if (hidden) {
            statusBadge.setText("●  Снег скрыт (2× громкость — вернуть)");
            statusBadge.setTextColor(Color.parseColor("#FFD27D"));
            statusBadge.setBackground(roundRect(Color.parseColor("#3B301C"), 20));
            toggleOverlayBtn.setText("Выключить SnowDesk");
            toggleOverlayBtn.setBackground(roundRect(Color.parseColor("#C93B4B"), 14));
        } else {
            statusBadge.setText(play ? "●  Режим игры активен" : "●  Снег идёт поверх экрана");
            statusBadge.setTextColor(Color.parseColor("#7CF2B0"));
            statusBadge.setBackground(roundRect(Color.parseColor("#14382A"), 20));
            toggleOverlayBtn.setText("Выключить SnowDesk");
            toggleOverlayBtn.setBackground(roundRect(Color.parseColor("#C93B4B"), 14));
        }

        toggleHideBtn.setEnabled(running);
        toggleHideBtn.setAlpha(running ? 1.0f : 0.45f);
        toggleHideBtn.setText(hidden ? "Показать снег" : "Скрыть снег");

        togglePlayBtn.setText(play ? "Выйти из режима игры" : "⛄ Режим игры (лепить снежки)");
        togglePlayBtn.setBackground(roundRect(
                play ? Color.parseColor("#1D6B52") : Color.parseColor("#1E3352"), 12));

        for (int i = 0; i < 4; i++) {
            boolean active = Math.abs(curIntensity - INTENSITIES[i]) < 0.2f;
            intensityBtns[i].setBackground(roundRect(
                    active ? Color.parseColor("#2B7FFF") : Color.parseColor("#1A2D49"), 10));
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(roundRect(Color.argb(215, 19, 34, 58), 16));
        return card;
    }

    private Button makeButton(String text, int bgColor, int textColor, float textSp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(textSp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(13), dp(14), dp(13));
        b.setBackground(roundRect(bgColor, 12));
        b.setStateListAnimator(null);
        return b;
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * dp);
    }
}
