package com.wrmndfzzy.atomize.locale;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Base activity that binds resources to the system primary language on attach,
 * configuration updates, and resume without persisting any stale first-launch language.
 */
public abstract class BaseLocalizedActivity extends AppCompatActivity {

    private String appliedLocaleTag;

    @Override
    protected void attachBaseContext(Context newBase) {
        appliedLocaleTag = AppLocaleHelper.getSystemResolvedTag();
        super.attachBaseContext(AppLocaleHelper.wrapContext(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        if (appliedLocaleTag == null) {
            appliedLocaleTag = AppLocaleHelper.getSystemResolvedTag();
        }
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (AppLocaleHelper.hasResolvedLanguageChanged(appliedLocaleTag)) {
            appliedLocaleTag = AppLocaleHelper.getSystemResolvedTag();
            recreate();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (AppLocaleHelper.hasResolvedLanguageChanged(appliedLocaleTag)) {
            appliedLocaleTag = AppLocaleHelper.getSystemResolvedTag();
            recreate();
        }
    }
}
