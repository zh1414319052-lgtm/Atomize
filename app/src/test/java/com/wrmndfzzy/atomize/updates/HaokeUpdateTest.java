package com.wrmndfzzy.atomize.updates;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies exact Haoke v2 Android Ed25519 wire contract against:
 * 1. Real server-generated Android v2 fixtures (none, published, withdrawn),
 * 2. Fresh Atomize identity/cert/compatibility/rollback/tamper envelopes,
 * 3. HaokeUpdateClient debounce, single-ack, 24h snooze, ignore, manual bypass, and fail-closed storage.
 */
public class HaokeUpdateTest {

    // Exact Android server-signed fixtures from Haoke v2 contract suite (server-v2.json)
    private static final long FIXTURE_NOW = 1791158400000L; // 2026-10-05T00:00:00.000Z
    private static final String FIXTURE_KEY_ID = "haoke-v2-isolated-test";
    private static final String FIXTURE_PUB_B64 = "8K/areUIrRnmHuxk/2IV6E2F714KSsrFl5r71luewbc=";
    private static final String FIXTURE_CERT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    private static final String FIXTURE_NONE_JSON =
            "{\"algorithm\":\"Ed25519\",\"keyId\":\"haoke-v2-isolated-test\","
            + "\"payload\":\"eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MCwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJub25lIiwicmVsZWFzZSI6bnVsbH0=\","
            + "\"signature\":\"xpwkdRUWpwBWHHIij1SeX0RcQruAEQOw/tB9z4b9AnhG8Bj2hD4O86J2fMV3I3L/mVZ/CNZzeTs5vAm+xF52AA==\"}";

    private static final String FIXTURE_PUBLISHED_JSON =
            "{\"algorithm\":\"Ed25519\",\"keyId\":\"haoke-v2-isolated-test\","
            + "\"payload\":\"eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MSwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJwdWJsaXNoZWQiLCJyZWxlYXNlIjp7InJlbGVhc2VJZCI6InJlbGVhc2UtMSIsInNvZnR3YXJlSWQiOiJ2Mi1tdXVxYnJ3Zy1wcm9kdWN0IiwidmVyc2lvbkNvZGUiOjEwLCJ2ZXJzaW9uTmFtZSI6IjEuMCIsInB1Ymxpc2hlZEF0IjoiMjAyNi0xMC0wNVQwMDowMDowMC4wMDBaIiwibm90ZXMiOnsiemgiOiLpmpTnprvmtYvor5XniYjmnKwiLCJlbiI6Iklzb2xhdGVkIHRlc3QgcmVsZWFzZSJ9LCJwYWdlVXJsIjoiaHR0cHM6Ly9oYW9rZS5vcmcvc29mdHdhcmUvdjItbXV1cWJyd2ctcHJvZHVjdC9yZWxlYXNlcy92Mi9BbmRyb2lkL3N0YWJsZS9yZWxlYXNlLTEiLCJhcnRpZmFjdCI6eyJkaXN0cmlidXRpb24iOiJkaXJlY3QiLCJzaGEyNTYiOiJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiIiwic2l6ZUJ5dGVzIjoxMjM0NTYsIm1pbk9TIjoiMjMiLCJhcmNoaXRlY3R1cmVzIjpbImFybTY0LXY4YSJdLCJhY3Rpb25VcmwiOiJodHRwczovL2hhb2tlLm9yZy9hcGkvY2xpZW50LXVwZGF0ZXMvdjIvcmVsZWFzZXMvdjItbXV1cWJyd2ctcHJvZHVjdC9BbmRyb2lkL3N0YWJsZS9yZWxlYXNlLTEvZG93bmxvYWQifX19\","
            + "\"signature\":\"vVmJDWXjbDwGW5hbh1F9/B8NHnDnp3b+V4KvahONou0ulCb5E+jPiXbzAj8+yqsKkNiAMdRD+wBq/OeYuC8HAQ==\"}";

    private static final String FIXTURE_WITHDRAWN_JSON =
            "{\"algorithm\":\"Ed25519\",\"keyId\":\"haoke-v2-isolated-test\","
            + "\"payload\":\"eyJzY2hlbWFWZXJzaW9uIjoyLCJwbGF0Zm9ybSI6IkFuZHJvaWQiLCJzb2Z0d2FyZUlkIjoidjItbXV1cWJyd2ctcHJvZHVjdCIsImFwcGxpY2F0aW9uSWQiOiJvcmcuaGFva2UudjJtdXVxYnJ3ZyIsImNoYW5uZWwiOiJzdGFibGUiLCJpZGVudGl0eSI6eyJraW5kIjoiYW5kcm9pZCIsImNlcnRpZmljYXRlU2hhMjU2IjoiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSJ9LCJyZXZpc2lvbiI6MiwiaXNzdWVkQXQiOiIyMDI2LTEwLTA1VDAwOjAwOjAwLjAwMFoiLCJleHBpcmVzQXQiOiIyMDI2LTEwLTA2VDAwOjAwOjAwLjAwMFoiLCJzdGF0dXMiOiJ3aXRoZHJhd24iLCJyZWxlYXNlIjpudWxsfQ==\","
            + "\"signature\":\"G6oI3UXXdFllIK+Q2OiaAM/BJjsnvIm7MR48cxzEl+K6LYmIgXXv201+Mxh6wEsB779WrXrf/iJQI+SJ24msAA==\"}";

    private static final String ATOMIZE_CERT = "8b85e2e34a745418285e0b8c434a4a9548761f1766d8dafe1690bd2f8b5b4985";
    private static final String TEST_ARTIFACT_SHA = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";

    private static HaokeUpdateVerifier.Config fixtureConfig() {
        return new HaokeUpdateVerifier.Config(
                "v2-muuqbrwg-product",
                "org.haoke.v2muuqbrwg",
                "stable",
                FIXTURE_CERT,
                Collections.singletonMap(FIXTURE_KEY_ID, FIXTURE_PUB_B64)
        );
    }

    private static byte[] signEnvelope(Ed25519PrivateKeyParameters priv, String keyId, JSONObject payload) throws Exception {
        byte[] payloadBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, priv);
        signer.update(payloadBytes, 0, payloadBytes.length);
        byte[] sig = signer.generateSignature();

        JSONObject env = new JSONObject();
        env.put("algorithm", "Ed25519");
        env.put("keyId", keyId);
        env.put("payload", Base64.toBase64String(payloadBytes));
        env.put("signature", Base64.toBase64String(sig));
        return env.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static JSONObject atomizePublishedPayload(
            long revision,
            long versionCode,
            String versionName,
            String issuedAt,
            String expiresAt,
            String minOs,
            String... abis
    ) throws Exception {
        JSONObject identity = new JSONObject()
                .put("kind", "android")
                .put("certificateSha256", ATOMIZE_CERT);

        JSONArray abiArr = new JSONArray();
        for (String a : abis) abiArr.put(a);

        String releaseId = "android-build-" + versionCode;
        JSONObject artifact = new JSONObject()
                .put("distribution", "direct")
                .put("sha256", TEST_ARTIFACT_SHA)
                .put("sizeBytes", 5040000L)
                .put("minOS", minOs)
                .put("architectures", abiArr)
                .put("actionUrl", "https://haoke.org/api/client-updates/v2/releases/2b0084c050f2806f/Android/stable/" + releaseId + "/download");

        JSONObject release = new JSONObject()
                .put("releaseId", releaseId)
                .put("softwareId", "2b0084c050f2806f")
                .put("versionCode", versionCode)
                .put("versionName", versionName)
                .put("publishedAt", "2026-11-29T11:00:00.000Z")
                .put("notes", new JSONObject().put("zh", "修复若干问题并优化体验").put("en", "Bug fixes and refinements"))
                .put("pageUrl", "https://haoke.org/software/2b0084c050f2806f/releases/v2/Android/stable/" + releaseId)
                .put("artifact", artifact);

        return new JSONObject()
                .put("schemaVersion", 2)
                .put("platform", "Android")
                .put("softwareId", "2b0084c050f2806f")
                .put("applicationId", "com.wrmndfzzy.atomize.haoke")
                .put("channel", "stable")
                .put("identity", identity)
                .put("revision", revision)
                .put("issuedAt", issuedAt)
                .put("expiresAt", expiresAt)
                .put("status", "published")
                .put("release", release);
    }

    private static void expectFailure(String expectedCode, ThrowingRunnable r) {
        try {
            r.run();
            fail("Expected HaokeUpdateVerifier.Failure(" + expectedCode + ")");
        } catch (HaokeUpdateVerifier.Failure ex) {
            assertEquals(expectedCode, ex.code);
        } catch (Exception ex) {
            fail("Unexpected exception: " + ex);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    public void verifiesRealServerAndroidFixturesLifecycle() throws Exception {
        HaokeUpdateVerifier.Config cfg = fixtureConfig();
        HaokeUpdateVerifier.Device dev = new HaokeUpdateVerifier.Device(5, 35, "arm64-v8a");

        // 1. Server-signed none (revision 0)
        HaokeUpdateVerifier.Receipt r0 = HaokeUpdateVerifier.verify(
                FIXTURE_NONE_JSON.getBytes(StandardCharsets.UTF_8), cfg, dev, null, FIXTURE_NOW + 1000L);
        assertEquals("none", r0.availability);
        assertNull(r0.release);
        assertEquals(0L, r0.checkpoint.revision);

        // 2. Server-signed published (revision 1, versionCode 10 > 5)
        HaokeUpdateVerifier.Receipt r1 = HaokeUpdateVerifier.verify(
                FIXTURE_PUBLISHED_JSON.getBytes(StandardCharsets.UTF_8), cfg, dev, r0.checkpoint, FIXTURE_NOW + 2000L);
        assertEquals("available", r1.availability);
        assertNotNull(r1.release);
        assertEquals(10L, r1.release.versionCode);
        assertEquals("隔离测试版本", r1.release.notesZh);
        assertEquals("Isolated test release", r1.release.notesEn);
        assertEquals(1L, r1.checkpoint.revision);
        assertEquals(10L, r1.checkpoint.maxVersionCode);

        // 3. Server-signed withdrawn (revision 2)
        HaokeUpdateVerifier.Receipt r2 = HaokeUpdateVerifier.verify(
                FIXTURE_WITHDRAWN_JSON.getBytes(StandardCharsets.UTF_8), cfg, dev, r1.checkpoint, FIXTURE_NOW + 3000L);
        assertEquals("withdrawn", r2.availability);
        assertNull(r2.release);
        assertEquals(2L, r2.checkpoint.revision);
        assertEquals(10L, r2.checkpoint.maxVersionCode);

        // 4. Rolling back from revision 2 to revision 1 MUST fail
        expectFailure("REVISION_ROLLBACK", () ->
                HaokeUpdateVerifier.verify(
                        FIXTURE_PUBLISHED_JSON.getBytes(StandardCharsets.UTF_8), cfg, dev, r2.checkpoint, FIXTURE_NOW + 4000L));
    }

    @Test
    public void rejectsTamperedSignatureAndIdentityMismatch() throws Exception {
        HaokeUpdateVerifier.Config cfg = fixtureConfig();
        HaokeUpdateVerifier.Device dev = new HaokeUpdateVerifier.Device(5, 35, "arm64-v8a");

        // Flip one character in signature
        String badSig = FIXTURE_PUBLISHED_JSON.replace("vVmJDWX", "vVmJDWY");
        expectFailure("INVALID_SIGNATURE", () ->
                HaokeUpdateVerifier.verify(badSig.getBytes(StandardCharsets.UTF_8), cfg, dev, null, FIXTURE_NOW + 1000L));

        // Wrong certificate pin
        HaokeUpdateVerifier.Config wrongCert = new HaokeUpdateVerifier.Config(
                "v2-muuqbrwg-product", "org.haoke.v2muuqbrwg", "stable", ATOMIZE_CERT,
                Collections.singletonMap(FIXTURE_KEY_ID, FIXTURE_PUB_B64));
        expectFailure("IDENTITY_MISMATCH", () ->
                HaokeUpdateVerifier.verify(FIXTURE_PUBLISHED_JSON.getBytes(StandardCharsets.UTF_8), wrongCert, dev, null, FIXTURE_NOW + 1000L));

        // Expired feed
        expectFailure("EXPIRED_OR_FUTURE", () ->
                HaokeUpdateVerifier.verify(FIXTURE_PUBLISHED_JSON.getBytes(StandardCharsets.UTF_8), cfg, dev, null, FIXTURE_NOW + 2 * HaokeUpdateVerifier.DAY_MS));
    }

    @Test
    public void checksDeviceCompatibilityAndSameRevisionResigning() throws Exception {
        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(new SecureRandom());
        String pubB64 = Base64.toBase64String(priv.generatePublicKey().getEncoded());
        HaokeUpdateVerifier.Config cfg = new HaokeUpdateVerifier.Config(
                "2b0084c050f2806f",
                "com.wrmndfzzy.atomize.haoke",
                "stable",
                ATOMIZE_CERT,
                Collections.singletonMap(HaokeUpdateConfig.TRUSTED_KEY_ID, pubB64)
        );
        long now = HaokeUpdateVerifier.time("2026-11-29T12:00:00.000Z");

        JSONObject p1 = atomizePublishedPayload(1, 3, "1.0.1-haoke.1",
                "2026-11-29T11:00:00.000Z", "2026-11-30T11:00:00.000Z", "21", "arm64-v8a", "armeabi-v7a");
        byte[] env1 = signEnvelope(priv, HaokeUpdateConfig.TRUSTED_KEY_ID, p1);

        // Compatible newer device
        HaokeUpdateVerifier.Receipt r1 = HaokeUpdateVerifier.verify(
                env1, cfg, new HaokeUpdateVerifier.Device(2, 35, "arm64-v8a"), null, now);
        assertEquals("available", r1.availability);

        // Already current device (versionCode == 3)
        HaokeUpdateVerifier.Receipt rCur = HaokeUpdateVerifier.verify(
                env1, cfg, new HaokeUpdateVerifier.Device(3, 35, "arm64-v8a"), null, now);
        assertEquals("current", rCur.availability);

        // Incompatible ABI (x86_64 not in payload)
        HaokeUpdateVerifier.Receipt rAbi = HaokeUpdateVerifier.verify(
                env1, cfg, new HaokeUpdateVerifier.Device(2, 35, "x86_64"), null, now);
        assertEquals("incompatible", rAbi.availability);

        // Same revision re-signed with ONLY issuedAt/expiresAt refreshed MUST succeed
        JSONObject p1Resigned = atomizePublishedPayload(1, 3, "1.0.1-haoke.1",
                "2026-11-29T11:30:00.000Z", "2026-11-30T11:30:00.000Z", "21", "arm64-v8a", "armeabi-v7a");
        byte[] env1Resigned = signEnvelope(priv, HaokeUpdateConfig.TRUSTED_KEY_ID, p1Resigned);
        HaokeUpdateVerifier.Receipt rResigned = HaokeUpdateVerifier.verify(
                env1Resigned, cfg, new HaokeUpdateVerifier.Device(2, 35, "arm64-v8a"), r1.checkpoint, now);
        assertEquals("available", rResigned.availability);

        // Same revision with altered versionName MUST fail REVISION_CONTENT_CHANGED
        JSONObject p1Altered = atomizePublishedPayload(1, 3, "1.0.1-tampered",
                "2026-11-29T11:30:00.000Z", "2026-11-30T11:30:00.000Z", "21", "arm64-v8a", "armeabi-v7a");
        byte[] env1Altered = signEnvelope(priv, HaokeUpdateConfig.TRUSTED_KEY_ID, p1Altered);
        expectFailure("REVISION_CONTENT_CHANGED", () ->
                HaokeUpdateVerifier.verify(env1Altered, cfg, new HaokeUpdateVerifier.Device(2, 35, "arm64-v8a"), r1.checkpoint, now));
    }

    @Test
    public void enforcesClientDebounceSingleAckLaterIgnoreAndFailClosedStorage() throws Exception {
        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(new SecureRandom());
        String pubB64 = Base64.toBase64String(priv.generatePublicKey().getEncoded());
        HaokeUpdateVerifier.Config cfg = new HaokeUpdateVerifier.Config(
                "2b0084c050f2806f",
                "com.wrmndfzzy.atomize.haoke",
                "stable",
                ATOMIZE_CERT,
                Collections.singletonMap(HaokeUpdateConfig.TRUSTED_KEY_ID, pubB64)
        );
        HaokeUpdateVerifier.Device dev = new HaokeUpdateVerifier.Device(2, 35, "arm64-v8a");
        long t0 = HaokeUpdateVerifier.time("2026-11-29T12:00:00.000Z");
        AtomicLong clock = new AtomicLong(t0);

        byte[] env = signEnvelope(priv, HaokeUpdateConfig.TRUSTED_KEY_ID,
                atomizePublishedPayload(1, 3, "1.0.1-haoke.1",
                        "2026-11-29T11:00:00.000Z", "2026-11-30T23:00:00.000Z", "21", "arm64-v8a"));

        AtomicReference<String> persisted = new AtomicReference<>(null);
        AtomicBoolean failWrites = new AtomicBoolean(false);
        HaokeUpdateClient.Store memStore = new HaokeUpdateClient.Store() {
            @Override public String read() { return persisted.get(); }
            @Override public boolean write(String json) {
                if (failWrites.get()) return false;
                persisted.set(json);
                return true;
            }
        };
        HaokeUpdateClient.Fetcher fetcher = new HaokeUpdateClient.Fetcher() {
            @Override public byte[] fetch(long generation) { return env; }
            @Override public void cancel() {}
        };

        HaokeUpdateClient client = new HaokeUpdateClient(cfg, dev, memStore, fetcher, clock::get);
        client.setAllowed(true);

        // First auto check succeeds and returns available
        HaokeUpdateClient.Result r1 = client.check(false);
        assertEquals("available", r1.kind);
        assertNotNull(r1.release);

        // Immediate second auto check within 60s is throttled
        clock.set(t0 + 10_000L);
        HaokeUpdateClient.Result rThrottled = client.check(false);
        assertEquals("throttled", rThrottled.kind);
        assertEquals(50_000L, rThrottled.retryAfterMs);

        // Manual check bypasses 60s throttle
        HaokeUpdateClient.Result rManual = client.check(true);
        assertEquals("available", rManual.kind);

        // Present persists single-ack before invoking UI; subsequent auto check after 61s is suppressed
        AtomicInteger showCount = new AtomicInteger(0);
        assertTrue(client.present(showCount::incrementAndGet, true));
        assertEquals(1, showCount.get());
        assertNotNull(client.pageUrlFromUserGesture());

        clock.set(t0 + 75_000L);
        HaokeUpdateClient.Result rSuppressed = client.check(false);
        assertEquals("suppressed", rSuppressed.kind);

        // User chooses Later -> suppressed for 24h, then eligible again on auto check
        HaokeUpdateClient.Result rManual2 = client.check(true);
        assertEquals("available", rManual2.kind);
        assertTrue(client.later());

        clock.set(t0 + 100_000L + HaokeUpdateVerifier.DAY_MS + 61_000L);
        // Re-sign valid window for next day
        byte[] envDay2 = signEnvelope(priv, HaokeUpdateConfig.TRUSTED_KEY_ID,
                atomizePublishedPayload(1, 3, "1.0.1-haoke.1",
                        "2026-11-30T11:00:00.000Z", "2026-12-01T23:00:00.000Z", "21", "arm64-v8a"));
        HaokeUpdateClient clientDay2 = new HaokeUpdateClient(cfg, dev, memStore, new HaokeUpdateClient.Fetcher() {
            @Override public byte[] fetch(long g) { return envDay2; }
            @Override public void cancel() {}
        }, clock::get);
        clientDay2.setAllowed(true);
        assertEquals("available", clientDay2.check(false).kind);

        // User chooses Ignore -> suppressed even after another 24h, while manual still works
        assertTrue(clientDay2.ignore());
        clock.addAndGet(120_000L);
        assertEquals("suppressed", clientDay2.check(false).kind);
        assertEquals("available", clientDay2.check(true).kind);

        // Storage write failure fails closed
        failWrites.set(true);
        HaokeUpdateClient.Result rFail = clientDay2.check(true);
        assertEquals("error", rFail.kind);
        assertEquals("STORAGE_UNAVAILABLE", rFail.errorCode);
        assertFalse(clientDay2.present(showCount::incrementAndGet, true));
    }
}
