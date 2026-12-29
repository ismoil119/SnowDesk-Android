package com.snowdesk.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Foreground service hosting the system-wide snow overlay and listening for
 * double-press volume events to hide/show the snow.
 */
public class SnowOverlayService extends Service {
    public static final String ACTION_START = "com.snowdesk.app.START";
    public static final String ACTION_STOP = "com.snowdesk.app.STOP";
    public static final String ACTION_TOGGLE_HIDE = "com.snowdesk.app.TOGGLE_HIDE";
    public static final String ACTION_TOGGLE_PLAY = "com.snowdesk.app.TOGGLE_PLAY";
    public static final String ACTION_SET_INTENSITY = "com.snowdesk.app.SET_INTENSITY";
    public static final String ACTION_ADD_DRIFT = "com.snowdesk.app.ADD_DRIFT";
    public static final String ACTION_CLEAR_SNOW = "com.snowdesk.app.CLEAR_SNOW";
    public static final String EXTRA_INTENSITY = "intensity";
    public static final String ACTION_STATE_CHANGED = "com.snowdesk.app.STATE_CHANGED";

    private static final String CHANNEL_ID = "snowdesk_overlay";
    private static final int NOTIF_ID = 1001;
    private static final String PREFS = "snowdesk_prefs";

    private static volatile boolean sRunning = false;
    private static volatile boolean sSnowHidden = false;
    private static volatile boolean sPlayMode = false;
    private static volatile float sIntensity = 1.0f;

    public static boolean isRunning() { return sRunning; }
    public static boolean isSnowHidden() { return sSnowHidden; }
    public static boolean isPlayMode() { return sPlayMode; }
    public static float getIntensity() { return sIntensity; }

    private WindowManager windowManager;
    private WindowManager.LayoutParams layoutParams;
    private SnowOverlayView overlayView;
    private boolean receiversRegistered = false;
    private boolean screenOff = false;

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if ("android.media.VOLUME_CHANGED_ACTION".equals(action)) {
                int prev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                int curr = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                // Only trigger on actual user-triggered volume step changes or button presses
                if (prev != curr || curr == 0) {
                    VolumeDoublePressDetector.onVolumePress(context);
                }
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOff = true;
                if (overlayView != null) overlayView.setPaused(true);
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenOff = false;
                if (overlayView != null && !sSnowHidden) overlayView.setPaused(false);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        sIntensity = prefs.getFloat("intensity", 1.0f);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Нужно разрешение «Поверх других приложений»", Toast.LENGTH_SHORT).show();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!sRunning) {
            startForegroundServiceWithNotif();
            setupOverlay();
            registerReceivers();
            sRunning = true;
            sSnowHidden = false;
            sPlayMode = false;
            broadcastState();
        }

        if (ACTION_TOGGLE_HIDE.equals(action)) {
            setSnowHidden(!sSnowHidden, true);
        } else if (ACTION_TOGGLE_PLAY.equals(action)) {
            setPlayMode(!sPlayMode);
        } else if (ACTION_SET_INTENSITY.equals(action) && intent != null) {
            float k = intent.getFloatExtra(EXTRA_INTENSITY, 1.0f);
            sIntensity = k;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("intensity", k).apply();
            if (overlayView != null) overlayView.getWorld().setIntensity(k);
            broadcastState();
        } else if (ACTION_ADD_DRIFT.equals(action)) {
            if (overlayView != null) overlayView.getWorld().addDrift();
        } else if (ACTION_CLEAR_SNOW.equals(action)) {
            if (overlayView != null) overlayView.getWorld().clearSnow();
        }

        return START_STICKY;
    }

    private void startForegroundServiceWithNotif() {
        Notification notif = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void setupOverlay() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        overlayView = new SnowOverlayView(this);
        overlayView.getWorld().setIntensity(sIntensity);
        overlayView.setExitPlayModeListener(() -> setPlayMode(false));

        int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        layoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        windowManager.addView(overlayView, layoutParams);
        // Load saved drifts & snowmen once view is measured
        overlayView.post(this::loadSnowData);
    }

    private void registerReceivers() {
        if (receiversRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction("android.media.VOLUME_CHANGED_ACTION");
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(systemReceiver, filter);
        }
        receiversRegistered = true;
    }

    private void setSnowHidden(boolean hidden, boolean showToast) {
        sSnowHidden = hidden;
        if (hidden && sPlayMode) {
            setPlayMode(false);
        }
        if (overlayView != null) {
            overlayView.setVisibility(hidden ? View.GONE : View.VISIBLE);
            overlayView.setPaused(hidden || screenOff);
        }
        if (hidden) {
            saveSnowData();
        }
        if (showToast) {
            String msg = hidden
                    ? "❄ Снег скрыт (2× громкость — вернуть)"
                    : "❄ Снег снова идёт";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
        updateNotification();
        broadcastState();
    }

    private void setPlayMode(boolean play) {
        if (play && sSnowHidden) {
            setSnowHidden(false, false);
        }
        sPlayMode = play;
        if (overlayView != null && layoutParams != null && windowManager != null) {
            overlayView.setPlayMode(play);
            if (play) {
                layoutParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            } else {
                layoutParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            }
            try {
                windowManager.updateViewLayout(overlayView, layoutParams);
            } catch (IllegalArgumentException ignored) {
            }
        }
        updateNotification();
        broadcastState();
    }

    private void saveSnowData() {
        if (overlayView == null) return;
        byte[] data = overlayView.getWorld().save();
        if (data.length == 0) return;
        File f = new File(getFilesDir(), "snow.dat");
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        } catch (IOException ignored) {
        }
    }

    private void loadSnowData() {
        if (overlayView == null) return;
        File f = new File(getFilesDir(), "snow.dat");
        if (!f.exists() || f.length() > 2 * 1024 * 1024) return;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = fis.read(buf);
            if (read == buf.length) {
                overlayView.getWorld().load(buf);
            }
        } catch (IOException ignored) {
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "SnowDesk — снег на экране",
                    NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Управление снегом поверх экрана");
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent hideIntent = new Intent(this, SnowOverlayService.class).setAction(ACTION_TOGGLE_HIDE);
        PendingIntent hidePi = PendingIntent.getService(this, 1, hideIntent, piFlags);

        Intent playIntent = new Intent(this, SnowOverlayService.class).setAction(ACTION_TOGGLE_PLAY);
        PendingIntent playPi = PendingIntent.getService(this, 2, playIntent, piFlags);

        Intent stopIntent = new Intent(this, SnowOverlayService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 3, stopIntent, piFlags);

        String title = sSnowHidden ? "SnowDesk — снег скрыт"
                : (sPlayMode ? "SnowDesk — режим игры" : "SnowDesk — снег идёт");
        String text = "2× кнопка громкости — " + (sSnowHidden ? "вернуть снег" : "скрыть снег");

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return nb
                .setSmallIcon(R.drawable.ic_snow_notif)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        null, sSnowHidden ? "Показать" : "Скрыть", hidePi).build())
                .addAction(new Notification.Action.Builder(
                        null, sPlayMode ? "Выход из игры" : "Играть", playPi).build())
                .addAction(new Notification.Action.Builder(
                        null, "Стоп", stopPi).build())
                .build();
    }

    private void updateNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification());
    }

    private void broadcastState() {
        Intent i = new Intent(ACTION_STATE_CHANGED);
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    @Override
    public void onDestroy() {
        saveSnowData();
        if (receiversRegistered) {
            try {
                unregisterReceiver(systemReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiversRegistered = false;
        }
        if (overlayView != null && windowManager != null) {
            overlayView.stopLoop();
            try {
                windowManager.removeView(overlayView);
            } catch (IllegalArgumentException ignored) {
            }
            overlayView = null;
        }
        sRunning = false;
        sSnowHidden = false;
        sPlayMode = false;
        broadcastState();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
