package com.wrmndfzzy.atomize.engine;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.wrmndfzzy.atomize.MainActivity;
import com.wrmndfzzy.atomize.R;
import com.wrmndfzzy.atomize.locale.AppLocaleHelper;

import java.util.Locale;

/**
 * Foreground keep-alive service for long-running 10,000–100,000+ image batches:
 * - Shows a live localized progress notification with a one-tap Cancel action
 * - Holds a bounded PARTIAL_WAKE_LOCK while compressing so screen-off doesn't stall workers
 * - Automatically shuts itself down as soon as compression finishes or is cancelled
 */
public class CompressionForegroundService extends Service {

    private static final String CHANNEL_ID = "atomize_batch_progress";
    private static final int NOTIFICATION_ID = 4201;
    private static final String ACTION_START = "com.wrmndfzzy.atomize.action.FGS_START";
    private static final String ACTION_UPDATE = "com.wrmndfzzy.atomize.action.FGS_UPDATE";
    private static final String ACTION_CANCEL = "com.wrmndfzzy.atomize.action.FGS_CANCEL";
    private static final String ACTION_STOP = "com.wrmndfzzy.atomize.action.FGS_STOP";

    private static final String EXTRA_PROCESSED = "processed";
    private static final String EXTRA_TOTAL = "total";
    private static final String EXTRA_FAILED = "failed";
    private static final String EXTRA_SAVED_BYTES = "saved_bytes";
    private static final String EXTRA_CANCELLING = "cancelling";

    private static volatile long lastNotifyPushMs = 0L;

    @Nullable
    private PowerManager.WakeLock wakeLock;
    private boolean inForeground = false;

    public static void startForBatch(Context context, int processed, int total) {
        if (context == null) return;
        lastNotifyPushMs = 0L;
        Context app = context.getApplicationContext();
        Intent i = new Intent(app, CompressionForegroundService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_PROCESSED, processed);
        i.putExtra(EXTRA_TOTAL, total);
        try {
            ContextCompat.startForegroundService(app, i);
        } catch (Exception ignored) {
            // Gracefully degrade if OEM/Android 12+ restricts background FGS start
        }
    }

    public static void updateProgressThrottled(
            Context context,
            int processed,
            int total,
            int failed,
            long savedBytes,
            boolean cancelling,
            boolean force
    ) {
        if (context == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - lastNotifyPushMs) < 1000L) {
            return;
        }
        lastNotifyPushMs = now;
        Context app = context.getApplicationContext();
        Intent i = new Intent(app, CompressionForegroundService.class);
        i.setAction(ACTION_UPDATE);
        i.putExtra(EXTRA_PROCESSED, processed);
        i.putExtra(EXTRA_TOTAL, total);
        i.putExtra(EXTRA_FAILED, failed);
        i.putExtra(EXTRA_SAVED_BYTES, savedBytes);
        i.putExtra(EXTRA_CANCELLING, cancelling);
        try {
            app.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stopServiceSafe(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        try {
            app.stopService(new Intent(app, CompressionForegroundService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocaleHelper.wrapContext(newBase));
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureNotificationChannel();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_CANCEL.equals(action)) {
            CompressionSession.getInstance().requestCancel();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            inForeground = false;
            releaseWakeLock();
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        int processed = intent != null ? intent.getIntExtra(EXTRA_PROCESSED, 0) : 0;
        int total = intent != null ? intent.getIntExtra(EXTRA_TOTAL, 0) : 0;
        int failed = intent != null ? intent.getIntExtra(EXTRA_FAILED, 0) : 0;
        long savedBytes = intent != null ? intent.getLongExtra(EXTRA_SAVED_BYTES, 0L) : 0L;
        boolean cancelling = intent != null && intent.getBooleanExtra(EXTRA_CANCELLING, false);

        Notification notif = buildNotification(processed, total, failed, savedBytes, cancelling);

        if (ACTION_START.equals(action) || !inForeground) {
            acquireWakeLock();
            try {
                int fgsType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        : 0;
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgsType);
                inForeground = true;
            } catch (Exception ignored) {
                inForeground = false;
                stopSelf();
                return START_NOT_STICKY;
            }
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                try {
                    nm.notify(NOTIFICATION_ID, notif);
                } catch (Exception ignored) {
                }
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        // Android 15+ dataSync foreground service 6-hour safety timeout handler:
        // stop cleanly so the OS never throws RemoteServiceException; SQLite state remains resumable.
        inForeground = false;
        releaseWakeLock();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        inForeground = false;
        releaseWakeLock();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private Notification buildNotification(int processed, int total, int failed, long savedBytes, boolean cancelling) {
        Context locCtx = AppLocaleHelper.wrapContext(this);
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent contentPi = PendingIntent.getActivity(this, 100, openIntent, piFlags);

        Intent cancelIntent = new Intent(this, CompressionForegroundService.class);
        cancelIntent.setAction(ACTION_CANCEL);
        PendingIntent cancelPi = PendingIntent.getService(this, 101, cancelIntent, piFlags);

        String title = cancelling
                ? locCtx.getString(R.string.notif_cancelling_title)
                : locCtx.getString(R.string.notif_compressing_title);

        String savedStr = PngFormatUtils.formatFileSize(Math.max(0L, savedBytes), loc);
        String body = failed > 0
                ? locCtx.getString(R.string.notif_progress_body_with_fail, processed, Math.max(1, total), failed, savedStr)
                : locCtx.getString(R.string.notif_progress_body, processed, Math.max(1, total), savedStr);

        int maxProg = Math.max(1, total);
        int curProg = Math.max(0, Math.min(maxProg, processed));

        NotificationCompat.Builder builder = new NotificationCompat.Builder(locCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_atomize)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(contentPi)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(maxProg, curProg, total <= 0);

        if (!cancelling) {
            builder.addAction(0, locCtx.getString(R.string.cancelText), cancelPi);
        }
        return builder.build();
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Context locCtx = AppLocaleHelper.wrapContext(this);
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    locCtx.getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(locCtx.getString(R.string.notif_channel_desc));
            channel.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Atomize:BatchCompression");
                wakeLock.setReferenceCounted(false);
                // Safety cap of 6 hours per acquire; always released in onDestroy
                wakeLock.acquire(6L * 60L * 60L * 1000L);
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Exception ignored) {
            }
            wakeLock = null;
        }
    }
}
