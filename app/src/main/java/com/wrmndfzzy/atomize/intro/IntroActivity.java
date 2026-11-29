package com.wrmndfzzy.atomize.intro;

import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.wrmndfzzy.atomize.R;
import com.wrmndfzzy.atomize.locale.BaseLocalizedActivity;

public class IntroActivity extends BaseLocalizedActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_intro);

        View topBar = findViewById(R.id.introTopBar);
        View bottomBar = findViewById(R.id.introBottomBar);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            topBar.setPadding(bars.left, bars.top, bars.right, 0);
            bottomBar.setPadding(bars.left, 0, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        MaterialToolbar toolbar = findViewById(R.id.toolbarIntro);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        LinearLayout container = findViewById(R.id.introCardsContainer);
        addGuideCard(container, "01", R.string.intro_slide1_title, R.string.intro_slide1_content);
        addGuideCard(container, "02", R.string.intro_slide2_title, R.string.intro_slide2_content);
        addGuideCard(container, "03", R.string.intro_slide3_title, R.string.intro_slide3_content);
        addGuideCard(container, "04", R.string.intro_slide4_title, R.string.intro_slide4_content);

        findViewById(R.id.btnIntroDone).setOnClickListener(v -> finish());
    }

    private void addGuideCard(LinearLayout container, String index, int titleRes, int bodyRes) {
        float d = getResources().getDisplayMetrics().density;
        MaterialCardView card = new MaterialCardView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = Math.round(10 * d);
        card.setLayoutParams(lp);
        card.setRadius(10 * d);
        card.setCardElevation(0f);
        card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.atom_surface));
        card.setStrokeColor(ContextCompat.getColor(this, R.color.atom_outline));
        card.setStrokeWidth(Math.max(1, Math.round(d)));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16 * d);
        inner.setPadding(pad, pad, pad, pad);

        TextView tvBadge = new TextView(this);
        tvBadge.setText(index);
        tvBadge.setTextSize(12f);
        tvBadge.setTextColor(ContextCompat.getColor(this, R.color.atom_accent));
        tvBadge.setTypeface(tvBadge.getTypeface(), android.graphics.Typeface.BOLD);
        inner.addView(tvBadge);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleRes);
        tvTitle.setTextSize(16f);
        tvTitle.setTextColor(ContextCompat.getColor(this, R.color.atom_text_primary));
        tvTitle.setTypeface(tvTitle.getTypeface(), android.graphics.Typeface.BOLD);
        tvTitle.setPadding(0, Math.round(4 * d), 0, Math.round(6 * d));
        inner.addView(tvTitle);

        TextView tvBody = new TextView(this);
        tvBody.setText(bodyRes);
        tvBody.setTextSize(13.5f);
        tvBody.setLineSpacing(2 * d, 1f);
        tvBody.setTextColor(ContextCompat.getColor(this, R.color.atom_text_secondary));
        inner.addView(tvBody);

        card.addView(inner);
        container.addView(card);
    }
}
