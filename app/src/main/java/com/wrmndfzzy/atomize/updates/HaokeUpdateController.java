package com.wrmndfzzy.atomize.updates;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.wrmndfzzy.atomize.BuildConfig;
import com.wrmndfzzy.atomize.R;
import com.wrmndfzzy.atomize.engine.CompressionSession;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Coordinates Haoke signed v2 read-only update checks:
 * - Automatic foreground checks on MainActivity only when idle (never during compression) with
 *   60s debounce and bounded 1m / 5m retries.
 * - Manual checks from AboutActivity with explicit feedback and bypass of throttle/ignore/ack/snooze.
 */
public final class HaokeUpdateController {

    public interface ManualFeedback {
        void onChecking();
        void onResultMessage(@NonNull String message);
    }

    private static final long SETTLE_MS = 500L;
    private static volatile HaokeUpdateController instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "haoke-update-worker");
        t.setDaemon(true);
        return t;
    });

    @Nullable
    private HaokeUpdateClient client;
    @Nullable
    private WeakReference<Activity> hostRef;
    @Nullable
    private ManualFeedback activeFeedback;
    @Nullable
    private AlertDialog dialog;

    private boolean hostResumed;
    private boolean hostIsMain;
    private boolean ownDialog;
    private boolean busy;
    private boolean manualInFlight;
    private boolean retryScheduled;
    private int retries;
    private long generation;
    private long flightGeneration;

    private final Runnable scheduledAutoCheck = () -> {
        Activity host = getLiveHost();
        if (host != null && hostIsMain && isAutoHostSafe(host)) {
            startCheck(host, false, null);
        }
    };

    private HaokeUpdateController() {
    }

    public static HaokeUpdateController getInstance() {
        if (instance == null) {
            synchronized (HaokeUpdateController.class) {
                if (instance == null) {
                    instance = new HaokeUpdateController();
                }
            }
        }
        return instance;
    }

    private synchronized HaokeUpdateClient getClient(Context context) {
        if (client == null) {
            client = new HaokeUpdateClient(context.getApplicationContext());
        }
        return client;
    }

    /** Called from MainActivity.onResume(). */
    public void checkOnForeground(@NonNull Activity activity) {
        hostRef = new WeakReference<>(activity);
        hostIsMain = true;
        hostResumed = true;
        activeFeedback = null;
        retries = 0;
        updateAutoEligibility(activity);
    }

    /** Called from MainActivity.onPause(). */
    public void onHostPaused(@NonNull Activity activity) {
        Activity current = hostRef != null ? hostRef.get() : null;
        if (current != activity) return;
        hostResumed = false;
        becomeUnsafe();
        dismissDialog();
    }

    /** Called from MainActivity.onWindowFocusChanged(). */
    public void onHostWindowFocusChanged(@NonNull Activity activity, boolean hasFocus) {
        Activity current = hostRef != null ? hostRef.get() : null;
        if (current != activity) return;
        if (!hasFocus && !ownDialog) {
            becomeUnsafe();
        } else if (hasFocus && hostResumed && hostIsMain) {
            updateAutoEligibility(activity);
        }
    }

    /** Called from AboutActivity when user explicitly taps "Check for Haoke Updates". */
    public void checkManually(@NonNull Activity activity, @Nullable ManualFeedback feedback) {
        if (activity.isFinishing() || activity.isDestroyed() || ownDialog) return;
        cancelScheduled();
        hostRef = new WeakReference<>(activity);
        hostIsMain = false;
        hostResumed = true;
        activeFeedback = feedback;
        if (feedback != null) {
            feedback.onChecking();
        }
        startCheck(activity, true, feedback);
    }

    @Nullable
    private Activity getLiveHost() {
        Activity host = hostRef != null ? hostRef.get() : null;
        if (host == null || host.isFinishing() || host.isDestroyed()) return null;
        return host;
    }

    private boolean isAutoHostSafe(Activity host) {
        return hostResumed
                && hostIsMain
                && !host.isFinishing()
                && !host.isDestroyed()
                && !CompressionSession.getInstance().isRunning()
                && (host.hasWindowFocus() || ownDialog);
    }

    private boolean isManualHostSafe(Activity host) {
        return !host.isFinishing() && !host.isDestroyed();
    }

    private void updateAutoEligibility(Activity host) {
        if (!isAutoHostSafe(host)) {
            becomeUnsafe();
            return;
        }
        HaokeUpdateClient c = getClient(host);
        c.setAllowed(true);
        if (ownDialog || busy || retryScheduled) return;
        main.removeCallbacks(scheduledAutoCheck);
        main.postDelayed(scheduledAutoCheck, SETTLE_MS);
    }

    private void becomeUnsafe() {
        generation++;
        cancelScheduled();
        if (client != null) {
            client.setAllowed(false);
        }
        if (ownDialog && !hostResumed) {
            dismissDialog();
        }
    }

    private void cancelScheduled() {
        main.removeCallbacks(scheduledAutoCheck);
        retryScheduled = false;
    }

    private void startCheck(Activity host, boolean manual, @Nullable ManualFeedback feedback) {
        cancelScheduled();
        if (manual ? !isManualHostSafe(host) : !isAutoHostSafe(host)) {
            return;
        }
        if (ownDialog) return;

        HaokeUpdateClient c = getClient(host);
        if (busy) {
            if (flightGeneration == generation && manual) {
                manualInFlight = true;
                activeFeedback = feedback;
            } else if (manual) {
                // Cancel stale automatic check and start fresh manual check.
                generation++;
                c.cancel();
            } else {
                return;
            }
            if (busy && flightGeneration == generation) return;
        }

        c.setAllowed(true);
        busy = true;
        manualInFlight = manual;
        activeFeedback = manual ? feedback : null;
        final long ticket = ++generation;
        flightGeneration = ticket;

        worker.execute(() -> {
            final HaokeUpdateClient.Result result = c.check(manual);
            main.post(() -> finishCheck(ticket, host, result));
        });
    }

    private void finishCheck(long ticket, Activity host, HaokeUpdateClient.Result result) {
        if (ticket != flightGeneration) {
            return;
        }
        boolean wasManual = manualInFlight;
        ManualFeedback feedback = activeFeedback;
        busy = false;
        manualInFlight = false;
        activeFeedback = null;

        if (ticket != generation || host.isFinishing() || host.isDestroyed() || ownDialog) {
            return;
        }
        if (!wasManual && !isAutoHostSafe(host)) {
            return;
        }

        if ("throttled".equals(result.kind) && wasManual) {
            startCheck(host, true, feedback);
            return;
        }

        if (("available".equals(result.kind) || "suppressed".equals(result.kind)) && result.release != null) {
            if ("available".equals(result.kind) || wasManual) {
                showUpdateDialog(host, result.release, wasManual, feedback);
            }
            return;
        }

        if ("error".equals(result.kind) || "silent-error".equals(result.kind) || "throttled".equals(result.kind)) {
            if (wasManual) {
                if (feedback != null) {
                    feedback.onResultMessage(host.getString(R.string.haoke_update_check_failed));
                }
            } else if (hostIsMain) {
                scheduleRetry(result.retryAfterMs);
            }
            return;
        }

        // current / none / withdrawn / incompatible / cancelled
        if (wasManual && feedback != null) {
            if ("cancelled".equals(result.kind)) {
                feedback.onResultMessage(host.getString(R.string.haoke_update_check_failed));
            } else {
                feedback.onResultMessage(host.getString(R.string.haoke_update_up_to_date, BuildConfig.VERSION_NAME));
            }
        }
    }

    private void scheduleRetry(long requestedDelayMs) {
        Activity host = getLiveHost();
        if (retries >= 2 || host == null || !isAutoHostSafe(host) || ownDialog) return;
        long delay = Math.max(requestedDelayMs, retries == 0 ? 60_000L : 300_000L);
        retries++;
        retryScheduled = true;
        main.postDelayed(scheduledAutoCheck, delay);
    }

    private void showUpdateDialog(
            Activity activity,
            HaokeUpdateClient.Release release,
            boolean manual,
            @Nullable ManualFeedback feedback
    ) {
        if (activity.isFinishing() || activity.isDestroyed() || ownDialog) return;
        if (!manual && !isAutoHostSafe(activity)) return;

        HaokeUpdateClient c = getClient(activity);
        Configuration config = activity.getResources().getConfiguration();
        Locale primary = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                ? config.getLocales().get(0)
                : config.locale;
        boolean chinese = primary != null && "zh".equalsIgnoreCase(primary.getLanguage());
        String notes = chinese ? release.notesZh : release.notesEn;
        if (notes == null || notes.trim().isEmpty()) {
            notes = chinese ? release.notesEn : release.notesZh;
        }
        if (notes == null || notes.trim().isEmpty()) {
            notes = activity.getString(R.string.haoke_update_dialog_title);
        }

        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_haoke_update, null);
        TextView tvMeta = view.findViewById(R.id.tvUpdateVersionMeta);
        TextView tvNotes = view.findViewById(R.id.tvUpdateNotes);
        tvMeta.setText(activity.getString(
                R.string.haoke_update_dialog_meta,
                BuildConfig.VERSION_NAME,
                release.versionName
        ));
        tvNotes.setText(notes);
        tvNotes.setTextIsSelectable(true);

        AlertDialog prepared = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.haoke_update_dialog_title)
                .setView(view)
                .setPositiveButton(R.string.haoke_update_action_download, (d, which) -> openVersionPage(activity, c))
                .setNeutralButton(R.string.haoke_update_action_later, (d, which) -> {
                    if (!c.later()) {
                        Toast.makeText(activity, R.string.haoke_update_check_failed, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.haoke_update_action_ignore, (d, which) -> {
                    if (!c.ignore()) {
                        Toast.makeText(activity, R.string.haoke_update_check_failed, Toast.LENGTH_LONG).show();
                    }
                })
                .create();

        prepared.setOnDismissListener(ignored -> {
            ownDialog = false;
            dialog = null;
            Activity live = getLiveHost();
            if (live != null && hostIsMain && hostResumed) {
                main.post(() -> updateAutoEligibility(live));
            }
        });

        boolean shown = c.present(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                throw new IllegalStateException("Host activity destroyed");
            }
            if (!manual && !isAutoHostSafe(activity)) {
                throw new IllegalStateException("Host no longer idle");
            }
            ownDialog = true;
            dialog = prepared;
            prepared.show();
        }, manual);

        if (!shown && manual && feedback != null) {
            feedback.onResultMessage(activity.getString(R.string.haoke_update_check_failed));
        }
    }

    private void openVersionPage(Activity activity, HaokeUpdateClient c) {
        String page = c.pageUrlFromUserGesture();
        if (page == null) {
            Toast.makeText(activity, R.string.haoke_update_open_failed, Toast.LENGTH_LONG).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(page));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, R.string.haoke_update_open_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void dismissDialog() {
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        dialog = null;
        ownDialog = false;
    }
}
