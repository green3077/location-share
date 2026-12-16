package com.locationshare.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

/**
 * 위치 공유가 스스로 다시 켜지지 못할 때(권한/제조사 제한 등) 그 폰에 알림을 띄운다 (v1.21).
 * 예전엔 조용히 멈춰서 본인은 모르고 친구 화면에서만 회색으로 보였다. 알림을 눌러 앱을 열면
 * 앱 화면이 떠 있는 상태라 서비스가 곧바로 다시 시작된다.
 */
final class SharingStoppedNotifier {
    private static final String CHANNEL_ID = "location_sharing_stopped";
    private static final int NOTIFICATION_ID = 1002;

    private SharingStoppedNotifier() {}

    static void show(Context ctx, String text) {
        // 가족 폰에는 위치 공유 관련 알림이 절대 뜨지 않게 한다 - 관리자 폰에서만 표시.
        if (!ProfileStore.isAdmin(ctx)) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null) {
                    nm.createNotificationChannel(new NotificationChannel(
                            CHANNEL_ID, "위치 공유 중단 알림", NotificationManager.IMPORTANCE_HIGH));
                }
            }
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            PendingIntent pi = launch == null ? null : PendingIntent.getActivity(ctx, 1, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("위치 공유가 멈췄어요")
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH);
            if (pi != null) b.setContentIntent(pi);
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, b.build());
        } catch (SecurityException ignored) {
            // 알림 권한이 없으면 띄울 수 없다(점검 카드에서 안내).
        } catch (Exception ignored) {}
    }

    static void cancel(Context ctx) {
        try {
            NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID);
        } catch (Exception ignored) {}
    }
}
