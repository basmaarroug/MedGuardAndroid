package com.medguard.ai.notifications;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import com.medguard.ai.MainActivity;

/**
 * BroadcastReceiver triggered by AlarmManager to display daily medication reminders.
 */
public class ReminderReceiver extends BroadcastReceiver {

    public static final String CHANNEL_ID = "medguard_reminders_channel";
    public static final String EXTRA_MED_NAME = "extra_med_name";
    public static final String EXTRA_DOSAGE = "extra_dosage";
    public static final String EXTRA_TIME = "extra_time";
    public static final String EXTRA_INSTRUCTION = "extra_instruction";
    public static final String EXTRA_SHIFT_REASON = "extra_shift_reason";
    public static final String EXTRA_NOTIFICATION_ID = "extra_notification_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        String medName = intent.getStringExtra(EXTRA_MED_NAME);
        String dosage = intent.getStringExtra(EXTRA_DOSAGE);
        String time = intent.getStringExtra(EXTRA_TIME);
        String instruction = intent.getStringExtra(EXTRA_INSTRUCTION);
        String shiftReason = intent.getStringExtra(EXTRA_SHIFT_REASON);
        int notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 1001);

        if (medName == null) {
            medName = "Medication";
        }

        ensureNotificationChannel(context);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            int granted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS);
            if (granted != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }

        StringBuilder body = new StringBuilder();
        body.append("Scheduled intake at ").append(time != null ? time : "--:--");
        if (dosage != null && !dosage.isEmpty()) {
            body.append(" • ").append(dosage);
        }
        if (instruction != null && !instruction.isEmpty()) {
            body.append("\n").append(instruction);
        }
        if (shiftReason != null && !shiftReason.isEmpty()) {
            body.append("\nSpacing: ").append(shiftReason);
        }

        Intent openAppIntent = new Intent(context, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                context,
                notificationId,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("MedGuard Reminder: " + medName)
                .setContentText("Dosage: " + (dosage != null ? dosage : "see prescription"))
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body.toString()))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(contentIntent);

        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(notificationId, builder.build());
        }

        // Reschedule automatically for the next day
        if (time != null) {
            AlarmScheduler.scheduleSingleDaily(
                    context,
                    notificationId,
                    medName,
                    dosage,
                    time,
                    instruction,
                    shiftReason,
                    true
            );
        }
    }

    public static void ensureNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "MedGuard Medication Reminders",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("Daily notifications for medication intakes and spacing intervals.");
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }
}
