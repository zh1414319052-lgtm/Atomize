package com.wrmndfzzy.atomize.updates;

import com.wrmndfzzy.atomize.BuildConfig;

import java.util.Collections;

/**
 * Fixed Haoke Tools signed-update trust pin for Atomize (Haoke Edition).
 * Only public identity metadata and the pinned Ed25519 public verification key reside in client code.
 */
public final class HaokeUpdateConfig {
    public static final String TRUSTED_KEY_ID = "haoke-updates-000ef7a45a5a58d5";
    public static final String TRUSTED_PUBLIC_KEY_BASE64 = "+8cSV1C+t+6GipgPi3a2zjZ4T3W/Z+tZDKzzO4tQXOY=";

    private HaokeUpdateConfig() {
    }

    static HaokeUpdateVerifier.Config create() {
        return new HaokeUpdateVerifier.Config(
                BuildConfig.HAOKE_UPDATE_SOFTWARE_ID,
                BuildConfig.APPLICATION_ID,
                BuildConfig.HAOKE_UPDATE_CHANNEL,
                BuildConfig.HAOKE_CERT_SHA256,
                Collections.singletonMap(TRUSTED_KEY_ID, TRUSTED_PUBLIC_KEY_BASE64)
        );
    }
}
