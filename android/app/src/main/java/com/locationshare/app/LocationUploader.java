package com.locationshare.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 위치를 Firebase REST로 올리는 공용 코드 (포그라운드 서비스와 LocationHeartbeatWorker가 같이 쓴다).
 *
 * v1.21: 위치와 함께 이 폰의 상태(diag: 앱 버전, "항상 허용", 배터리 최적화 제외, 정확한 알람,
 * 알림 허용, 마지막 중단 사유)를 같이 올린다. 신호가 끊겼을 때 친구 화면에서 "왜" 끊겼는지
 * (예: 이 폰은 '항상 허용'이 꺼져 있음) 바로 보이게 하기 위함 - 지금까지는 끊긴 원인을 알
 * 방법이 없어서 매번 추측으로 고쳐야 했다.
 */
final class LocationUploader {
    private static final long LOCATION_HISTORY_INTERVAL_MS = 20 * 60 * 1000L;

    private LocationUploader() {}

    /** 성공하면 true. 네트워크 작업이므로 메인 스레드에서 부르지 말 것. */
    static boolean upload(Context ctx, double lat, double lng, float accuracy) {
        String memberId = ProfileStore.getMemberId(ctx);
        String groupCode = ProfileStore.getGroupCode(ctx);
        String databaseURL = ProfileStore.getDatabaseURL(ctx);
        String name = ProfileStore.getName(ctx);
        if (memberId == null || groupCode == null || databaseURL == null) return false;

        String base = databaseURL + "/groups/" + encode(groupCode) + "/members/" + encode(memberId);
        boolean ok = false;
        try {
            JSONObject body = new JSONObject();
            body.put("name", name);
            body.put("lat", lat);
            body.put("lng", lng);
            body.put("accuracy", accuracy);
            body.put("updatedAt", serverTimestamp());
            body.put("diag", diag(ctx));
            // PATCH: 친구의 위치 요청 표시(locationRequestedAt)나 history 등 다른 필드는 지우지 않는다.
            ok = requestWithRetry(base + ".json", "PATCH", body.toString());
            if (!ok) {
                // PATCH가 어떤 이유로든 안 되면 PUT으로라도 보낸다(history는 덮어써지지만 위치는 남는다).
                ok = requestWithRetry(base + ".json", "PUT", body.toString());
            }
        } catch (Exception ignored) {}
        if (ok) ProfileStore.setLastSentAt(ctx, System.currentTimeMillis());

        long now = System.currentTimeMillis();
        if (ok && now - ProfileStore.getLastHistoryWriteAt(ctx) >= LOCATION_HISTORY_INTERVAL_MS) {
            try {
                JSONObject h = new JSONObject();
                h.put("lat", lat);
                h.put("lng", lng);
                h.put("accuracy", accuracy);
                h.put("ts", serverTimestamp());
                if (requestWithRetry(base + "/history.json", "POST", h.toString())) {
                    ProfileStore.setLastHistoryWriteAt(ctx, now);
                }
            } catch (Exception ignored) {}
        }
        return ok;
    }

    /** 위치 없이 진단 정보만 갱신한다(updatedAt은 건드리지 않음 - "살아있음"으로 속이지 않기 위해). */
    static void uploadDiagOnly(Context ctx) {
        String memberId = ProfileStore.getMemberId(ctx);
        String groupCode = ProfileStore.getGroupCode(ctx);
        String databaseURL = ProfileStore.getDatabaseURL(ctx);
        if (memberId == null || groupCode == null || databaseURL == null) return;
        try {
            String url = databaseURL + "/groups/" + encode(groupCode) + "/members/" + encode(memberId) + "/diag.json";
            requestWithRetry(url, "PUT", diag(ctx).toString());
        } catch (Exception ignored) {}
    }

    static boolean hasBackgroundLocation(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return hasAnyLocation(ctx);
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasAnyLocation(Context ctx) {
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static JSONObject diag(Context ctx) throws Exception {
        JSONObject d = new JSONObject();
        d.put("v", versionName(ctx));
        d.put("os", Build.VERSION.SDK_INT);
        d.put("maker", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER);
        d.put("loc", hasAnyLocation(ctx));
        d.put("bg", hasBackgroundLocation(ctx));
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        d.put("batt", pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName()));
        d.put("exact", LocationWatchdog.canUseExactAlarms(ctx));
        d.put("notif", NotificationManagerCompat.from(ctx).areNotificationsEnabled());
        String stop = ProfileStore.getStopReason(ctx);
        if (stop != null) {
            d.put("stop", stop);
            d.put("stopAt", ProfileStore.getStopReasonAt(ctx));
        }
        d.put("at", serverTimestamp());
        return d;
    }

    private static String versionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private static JSONObject serverTimestamp() throws Exception {
        JSONObject ts = new JSONObject();
        ts.put(".sv", "timestamp");
        return ts;
    }

    // 잠깐 네트워크가 끊긴(엘리베이터, 지하, 기지국 전환 등) 경우를 위해 몇 번 다시 시도한다.
    static boolean requestWithRetry(String url, String method, String body) {
        long[] backoff = {0L, 3000L, 8000L, 15000L};
        for (long wait : backoff) {
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException e) { return false; }
            }
            try {
                int status = httpRequest(url, method, body);
                if (status >= 200 && status < 300) return true;
                if (status >= 400 && status < 500) return false; // 규칙/주소 문제는 재시도해도 소용없다
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static int httpRequest(String urlStr, String method, String body) throws Exception {
        // 안드로이드의 HttpURLConnection(OkHttp 기반)은 PATCH를 그대로 지원한다.
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            return conn.getResponseCode();
        } finally {
            conn.disconnect();
        }
    }
}
