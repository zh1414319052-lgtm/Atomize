package com.wrmndfzzy.atomize;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.locale.AppLocaleHelper;
import com.wrmndfzzy.atomize.locale.BaseLocalizedActivity;
import com.wrmndfzzy.atomize.storage.HistoryStore;
import com.wrmndfzzy.atomize.ui.PaletteSwatchBarView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Offline compression history & cumulative savings telemetry dashboard (Braun Style B).
 */
public class HistoryActivity extends BaseLocalizedActivity {

    private View historyRoot;
    private TextView tvTotalSaved;
    private TextView tvFilesCount;
    private TextView tvOriginalTotal;
    private TextView tvAvgRatio;
    private TextView tvEmpty;
    private ImageButton btnClear;
    private HistoryAdapter adapter;
    private HistoryStore store;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);

        store = HistoryStore.fromContext(this);

        historyRoot = findViewById(R.id.historyRoot);
        View topBar = findViewById(R.id.historyTopBar);
        View body = findViewById(R.id.historyBody);
        ViewCompat.setOnApplyWindowInsetsListener(historyRoot, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            topBar.setPadding(bars.left, bars.top, bars.right, 0);
            body.setPadding(
                    Math.round(16 * getResources().getDisplayMetrics().density) + bars.left,
                    Math.round(14 * getResources().getDisplayMetrics().density),
                    Math.round(16 * getResources().getDisplayMetrics().density) + bars.right,
                    bars.bottom
            );
            return WindowInsetsCompat.CONSUMED;
        });

        MaterialToolbar toolbar = findViewById(R.id.toolbarHistory);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        tvTotalSaved = findViewById(R.id.tvHistoryTotalSaved);
        tvFilesCount = findViewById(R.id.tvHistoryFilesCount);
        tvOriginalTotal = findViewById(R.id.tvHistoryOriginalTotal);
        tvAvgRatio = findViewById(R.id.tvHistoryAvgRatio);
        tvEmpty = findViewById(R.id.tvHistoryEmpty);
        btnClear = findViewById(R.id.btnClearHistory);

        RecyclerView rv = findViewById(R.id.rvHistory);
        adapter = new HistoryAdapter(this::shareHistoryEntry);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        btnClear.setOnClickListener(v -> confirmClearHistory());
        refreshHistory();
    }

    private void refreshHistory() {
        HistoryStore.HistorySnapshot snap = store.load();
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();

        tvTotalSaved.setText(PngFormatUtils.formatFileSize(snap.getTotalSavedBytes(), loc));
        tvFilesCount.setText(String.valueOf(snap.totalFiles));
        tvOriginalTotal.setText(PngFormatUtils.formatFileSize(snap.totalOriginalBytes, loc));
        double pct = PngFormatUtils.calculateSavingsPercent(snap.totalOriginalBytes, snap.totalCompressedBytes);
        tvAvgRatio.setText(String.format(loc, "-%.1f%%", pct));

        boolean empty = snap.entries.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        btnClear.setVisibility(empty && snap.totalFiles == 0 ? View.INVISIBLE : View.VISIBLE);
        adapter.submit(snap.entries);
    }

    private void confirmClearHistory() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_clear_title)
                .setMessage(R.string.history_clear_message)
                .setNegativeButton(R.string.cancelText, null)
                .setPositiveButton(R.string.confirmText, (d, w) -> {
                    store.clear();
                    refreshHistory();
                })
                .show();
    }

    private void shareHistoryEntry(HistoryStore.HistoryEntry entry) {
        if (entry.savedUri == null || entry.savedUri.isEmpty()) {
            Snackbar.make(historyRoot, R.string.history_share_unavailable, Snackbar.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri uri = Uri.parse(entry.savedUri);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("WebP".equalsIgnoreCase(entry.outputFormat) ? "image/webp" : "image/png");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.msg_share_chooser_title)));
        } catch (Exception e) {
            Snackbar.make(historyRoot, R.string.history_share_unavailable, Snackbar.LENGTH_SHORT).show();
        }
    }

    private interface ShareCallback {
        void onShare(HistoryStore.HistoryEntry entry);
    }

    private final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.Holder> {
        private final List<HistoryStore.HistoryEntry> list = new ArrayList<>();
        private final ShareCallback callback;

        HistoryAdapter(ShareCallback callback) {
            this.callback = callback;
        }

        void submit(List<HistoryStore.HistoryEntry> entries) {
            list.clear();
            if (entries != null) {
                list.addAll(entries);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_history_entry, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            HistoryStore.HistoryEntry e = list.get(position);
            Locale loc = AppLocaleHelper.getSystemResolvedLocale();
            h.tvName.setText(e.fileName);

            String orig = PngFormatUtils.formatFileSize(e.originalBytes, loc);
            String comp = PngFormatUtils.formatFileSize(e.compressedBytes, loc);
            double pct = PngFormatUtils.calculateSavingsPercent(e.originalBytes, e.compressedBytes);
            h.tvSavings.setText(getString(R.string.status_done, orig, comp, pct));

            h.swatchBar.setSwatchColors(e.swatches);

            String timeStr = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, loc)
                    .format(new Date(e.timestampMs));
            StringBuilder meta = new StringBuilder();
            meta.append(e.sourceFormat).append(" → ").append(e.outputFormat);
            if (e.outWidth > 0 && e.outHeight > 0) {
                meta.append(" · ").append(e.outWidth).append("×").append(e.outHeight);
            }
            if (e.actualColors > 0) {
                meta.append(" · ").append(e.actualColors).append(getString(R.string.unit_colors_short));
            }
            if (e.durationMs > 0) {
                meta.append(" · ").append(e.durationMs).append(" ms");
            }
            meta.append(" · ").append(timeStr);
            h.tvMeta.setText(meta.toString());

            boolean canShare = e.savedUri != null && !e.savedUri.isEmpty();
            h.btnShare.setVisibility(canShare ? View.VISIBLE : View.GONE);
            h.btnShare.setOnClickListener(v -> callback.onShare(e));
        }

        @Override
        public int getItemCount() {
            return list.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView tvName;
            final TextView tvSavings;
            final PaletteSwatchBarView swatchBar;
            final TextView tvMeta;
            final MaterialButton btnShare;

            Holder(@NonNull View itemView) {
                super(itemView);
                tvName = itemView.findViewById(R.id.tvHistoryFileName);
                tvSavings = itemView.findViewById(R.id.tvHistorySavings);
                swatchBar = itemView.findViewById(R.id.historySwatchBar);
                tvMeta = itemView.findViewById(R.id.tvHistoryMeta);
                btnShare = itemView.findViewById(R.id.btnHistoryShare);
            }
        }
    }
}
