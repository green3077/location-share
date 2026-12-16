package com.locationshare.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationTokenSource;
import com.google.android.gms.tasks.Tasks;

import java.util.concurrent.TimeUnit;

/**
 * 세 번째 안전장치 (v1.21). 포그라운드 서비스(1)와 3분 정확한 알람 사슬(2)이 둘 다 끊겨도,
 * 안드로이드 작업 스케줄러(JobScheduler, WorkManager)가 15분마다 이 작업을 깨운다. 알람과는
 * 다른 시스템 경로라 한쪽이 막혀도 다른 쪽이 살아 있을 가능성이 높고, 재부팅 후에도 유지된다.
 *
 * 하는 일: (a) 알람 사슬을 다시 걸어 서비스를 되살리고, (b) 그래도 최근 8분간 보낸 게 없으면
 * 여기서 직접 위치를 받아 올린다("항상 허용"이 있을 때만 가능), (c) 못 올리면 진단 정보만이라도
 * 올리고 사용자에게 알림을 띄운다.
 */
public class LocationHeartbeatWorker extends Worker {
    private static final String UNIQUE_NAME = "location_heartbeat";
    private static final long STALE_MS = 8 * 60 * 1000L;

    public LocationHeartbeatWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    static void schedule(Context ctx) {
        try {
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(LocationHeartbeatWorker.class, 15, TimeUnit.MINUTES).build();
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, req);
        } catch (Exception ignored) {}
    }

    static void cancel(Context ctx) {
        try {
            WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_NAME);
        } catch (Exception ignored) {}
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        if (!ProfileStore.isSharingEnabled(ctx) || !ProfileStore.hasValidProfile(ctx)) return Result.success();

        // (a) 알람 사슬 재가동 - 정확한 알람이 울리면 백그라운드 서비스 시작 제한의 예외가 된다.
        LocationWatchdog.scheduleNext(ctx, 5 * 1000L);

        if (System.currentTimeMillis() - ProfileStore.getLastSentAt(ctx) < STALE_MS) return Result.success();

        // (b) 서비스가 한동안 아무것도 못 보냈다 - 여기서 직접 시도.
        boolean sent = false;
        Location loc = null;
        if (LocationUploader.hasBackgroundLocation(ctx)) {
            loc = currentLocation(ctx);
            if (loc != null) {
                ProfileStore.setLastLocation(ctx, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy());
                sent = LocationUploader.upload(ctx, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy());
            }
        } else {
            ProfileStore.setStopReason(ctx, "no_background_location");
        }

        // (c) 그래도 실패 - 원인을 남기고 본인에게 알린다.
        if (!sent) {
            LocationUploader.uploadDiagOnly(ctx);
            String msg;
            if (!LocationUploader.hasBackgroundLocation(ctx)) {
                msg = "위치 공유가 멈췄어요. 눌러서 다시 시작하고, 위치 권한을 '항상 허용'으로 바꿔주세요.";
            } else if (loc != null) {
                msg = "위치를 보내지 못하고 있어요. 인터넷 연결을 확인해주세요.";
            } else {
                msg = "위치를 확인하지 못하고 있어요. 휴대폰의 위치(GPS)가 켜져 있는지 확인해주세요.";
            }
            SharingStoppedNotifier.show(ctx, msg);
        }
        return Result.success();
    }

    @SuppressLint("MissingPermission")
    private static Location currentLocation(Context ctx) {
        try {
            FusedLocationProviderClient fused = LocationServices.getFusedLocationProviderClient(ctx);
            CancellationTokenSource cts = new CancellationTokenSource();
            Location loc = null;
            try {
                loc = Tasks.await(fused.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.getToken()), 30, TimeUnit.SECONDS);
            } catch (Exception e) {
                cts.cancel();
            }
            if (loc == null) loc = Tasks.await(fused.getLastLocation(), 5, TimeUnit.SECONDS);
            return loc;
        } catch (Exception e) {
            return null;
        }
    }
}
