package com.wrmndfzzy.atomize;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.wrmndfzzy.atomize.engine.NativePngQuant;
import com.wrmndfzzy.atomize.intro.IntroActivity;
import com.wrmndfzzy.atomize.locale.BaseLocalizedActivity;
import com.wrmndfzzy.atomize.updates.HaokeUpdateController;

public class AboutActivity extends BaseLocalizedActivity {

    private static final String HAOKE_TOOLS_URL = "https://www.haoke.org/software/2b0084c050f2806f";
    private static final String UPSTREAM_GITHUB_URL = "https://github.com/wrmndfzzy/Atomize";

    private View aboutRoot;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);

        aboutRoot = findViewById(R.id.aboutRoot);
        View topBar = findViewById(R.id.aboutTopBar);
        View scroll = findViewById(R.id.aboutScroll);
        ViewCompat.setOnApplyWindowInsetsListener(aboutRoot, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            topBar.setPadding(bars.left, bars.top, bars.right, 0);
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        MaterialToolbar toolbar = findViewById(R.id.toolbarAbout);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        TextView tvVersion = findViewById(R.id.tvAboutVersion);
        tvVersion.setText(getString(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));

        TextView tvEngine = findViewById(R.id.tvAboutEngine);
        tvEngine.setText(R.string.about_engine_format);

        LinearLayout container = findViewById(R.id.aboutItemsContainer);

        // 1. Manual Haoke signed update check entry
        addRow(container,
                getString(R.string.haoke_update_check_title),
                getString(R.string.haoke_update_check_subtitle),
                R.drawable.ic_update,
                true,
                v -> HaokeUpdateController.getInstance().checkManually(this, new HaokeUpdateController.ManualFeedback() {
                    @Override
                    public void onChecking() {
                        Snackbar.make(aboutRoot, R.string.haoke_update_checking, Snackbar.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onResultMessage(@NonNull String message) {
                        Snackbar.make(aboutRoot, message, Snackbar.LENGTH_LONG).show();
                    }
                }));

        // 2. Haoke Tools website entry
        addRow(container,
                getString(R.string.about_item_haoke_title),
                getString(R.string.about_item_haoke_subtitle),
                R.drawable.ic_open_external,
                true,
                v -> openExternalBrowser(HAOKE_TOOLS_URL));

        // 3. About Atomize
        addRow(container,
                getString(R.string.about_item_app_title),
                getString(R.string.about_item_app_subtitle),
                R.drawable.ic_chevron_right,
                true,
                v -> showAboutAppDialog());

        // 4. Upstream Authors
        addRow(container,
                getString(R.string.about_item_upstream_title),
                getString(R.string.about_item_upstream_subtitle),
                R.drawable.ic_chevron_right,
                true,
                v -> showUpstreamDialog());

        // 5. Open Source Licenses
        addRow(container,
                getString(R.string.about_item_licenses_title),
                getString(R.string.about_item_licenses_subtitle),
                R.drawable.ic_chevron_right,
                true,
                v -> startActivity(new Intent(this, LicenseActivity.class)));

        // 6. Quick Guide
        addRow(container,
                getString(R.string.about_item_intro_title),
                getString(R.string.about_item_intro_subtitle),
                R.drawable.ic_chevron_right,
                false,
                v -> startActivity(new Intent(this, IntroActivity.class)));
    }

    @Override
    protected void onPause() {
        HaokeUpdateController.getInstance().onHostPaused(this);
        super.onPause();
    }

    private void addRow(
            LinearLayout parent,
            String title,
            String subtitle,
            int endIconRes,
            boolean showDivider,
            View.OnClickListener listener
    ) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_about_row, parent, false);
        TextView tvTitle = row.findViewById(R.id.tvAboutRowTitle);
        TextView tvSub = row.findViewById(R.id.tvAboutRowSubtitle);
        ImageView ivEnd = row.findViewById(R.id.ivAboutRowEnd);

        tvTitle.setText(title);
        tvSub.setText(subtitle);
        ivEnd.setImageResource(endIconRes);
        if (endIconRes == R.drawable.ic_update) {
            ivEnd.setColorFilter(ContextCompat.getColor(this, R.color.atom_accent));
        }
        row.setOnClickListener(listener);
        parent.addView(row);

        if (showDivider) {
            View divider = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Math.max(1, Math.round(getResources().getDisplayMetrics().density))
            );
            int margin = Math.round(16 * getResources().getDisplayMetrics().density);
            lp.setMarginStart(margin);
            lp.setMarginEnd(margin);
            divider.setLayoutParams(lp);
            divider.setBackgroundColor(ContextCompat.getColor(this, R.color.atom_outline));
            parent.addView(divider);
        }
    }

    private void showAboutAppDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_item_app_title)
                .setMessage(R.string.about_app_dialog_body)
                .setPositiveButton(R.string.confirmText, null)
                .show();
    }

    private void showUpstreamDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_item_upstream_title)
                .setMessage(R.string.about_upstream_dialog_body)
                .setNeutralButton(R.string.about_open_upstream_github, (d, w) -> openExternalBrowser(UPSTREAM_GITHUB_URL))
                .setPositiveButton(R.string.confirmText, null)
                .show();
    }

    private void openExternalBrowser(String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Snackbar.make(aboutRoot, R.string.msg_open_browser_failed, Snackbar.LENGTH_LONG).show();
        }
    }
}
