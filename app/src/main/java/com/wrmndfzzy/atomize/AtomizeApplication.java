package com.wrmndfzzy.atomize;

import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;

import androidx.annotation.NonNull;

import com.wrmndfzzy.atomize.locale.AppLocaleHelper;

public class AtomizeApplication extends Application {

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLocaleHelper.wrapContext(base));
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        AppLocaleHelper.wrapContext(this);
    }
}
