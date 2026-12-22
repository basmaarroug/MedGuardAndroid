package com.medguard.ai.notifications;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.model.AnalysisResponse.MedicationScheduleItem;
import java.util.Calendar;
import java.util.List;

/**
 * Programme les alarmes quotidiennes via AlarmManager pour chaque créneau du planning intelligent.
 */
public final class AlarmScheduler {

    private static final String PREFS_NAME = "medguard_alarm_prefs";
    private static final String KEY_ALARM_COUNT = "scheduled_alarm_count";
    private static final String KEY_REMINDERS_ENABLED = "reminders_enabled";
    private static final int BASE_REQUEST_CODE = 2000;

    private AlarmScheduler() {
    }

    private static SharedPreferences userPrefs(Context context) {
        String userId = new AuthRepository(context).getCurrentUserId();
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME + "_" + userId, Context.MODE_PRIVATE);
    }

    private static int requestCodeBase(Context context) {
        String userId = new AuthRepository(context).getCurrentUserId();
        return BASE_REQUEST_CODE + Math.floorMod(userId.hashCode(), 100000) * 128;
    }

    public static boolean isRemindersEnabled(Context context) {
        SharedPreferences prefs = userPrefs(context);
        return prefs.getBoolean(KEY_REMINDERS_ENABLED, false);
    }

    public static void disableReminders(Context context) {
        cancelAll(context);
        SharedPreferences prefs = userPrefs(context);
        prefs.edit().putBoolean(KEY_REMINDERS_ENABLED, false).apply();
    }

    public static int scheduleAll(Context context, List<MedicationScheduleItem> schedule) {
        ReminderReceiver.ensureNotificationChannel(context);
        cancelAll(context);

        if (schedule == null || schedule.isEmpty()) {
            return 0;
        }

        int scheduledCount = 0;
        for (int i = 0; i < schedule.size(); i++) {
            MedicationScheduleItem item = schedule.get(i);
            int requestCode = requestCodeBase(context) + i;
            boolean ok = scheduleSingleDaily(
                    context,
                    requestCode,
                    item.medicationName,
                    item.dosage,
                    item.scheduledTime,
                    item.instructions,
                    item.shiftReason,
                    false
            );
            if (ok) {
                scheduledCount++;
            }
        }

        SharedPreferences prefs = userPrefs(context);
        prefs.edit()
                .putInt(KEY_ALARM_COUNT, schedule.size())
                .putBoolean(KEY_REMINDERS_ENABLED, scheduledCount > 0)
                .apply();
        return scheduledCount;
    }

    public static boolean scheduleSingleDaily(
            Context context,
            int requestCode,
            String medName,
            String dosage,
            String scheduledTime,
            String instruction,
            String shiftReason,
            boolean forceNextDay
    ) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null || scheduledTime == null || !scheduledTime.contains(":")) {
            return false;
        }

        String[] parts = scheduledTime.split(":");
        int hour = Integer.parseInt(parts[0]);
        int minute = Integer.parseInt(parts[1]);

        Calendar trigger = Calendar.getInstance();
        trigger.set(Calendar.HOUR_OF_DAY, hour);
        trigger.set(Calendar.MINUTE, minute);
        trigger.set(Calendar.SECOND, 0);
        trigger.set(Calendar.MILLISECOND, 0);

        if (forceNextDay || trigger.getTimeInMillis() <= System.currentTimeMillis()) {
            trigger.add(Calendar.DAY_OF_YEAR, 1);
        }

        Intent intent = new Intent(context, ReminderReceiver.class);
        intent.putExtra(ReminderReceiver.EXTRA_MED_NAME, medName);
        intent.putExtra(ReminderReceiver.EXTRA_DOSAGE, dosage);
        intent.putExtra(ReminderReceiver.EXTRA_TIME, scheduledTime);
        intent.putExtra(ReminderReceiver.EXTRA_INSTRUCTION, instruction);
        intent.putExtra(ReminderReceiver.EXTRA_SHIFT_REASON, shiftReason);
        intent.putExtra(ReminderReceiver.EXTRA_NOTIFICATION_ID, requestCode);

        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        boolean canExact = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            canExact = alarmManager.canScheduleExactAlarms();
        }

        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    trigger.getTimeInMillis(),
                    pendingIntent
            );
        } else {
            alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    trigger.getTimeInMillis(),
                    pendingIntent
            );
        }
        return true;
    }

    public static void cancelAll(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        SharedPreferences prefs = userPrefs(context);
        int previousCount = prefs.getInt(KEY_ALARM_COUNT, 0);

        for (int i = 0; i < previousCount; i++) {
            Intent intent = new Intent(context, ReminderReceiver.class);
            PendingIntent pendingIntent = PendingIntent.getBroadcast(
                    context,
                    requestCodeBase(context) + i,
                    intent,
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
            );
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent);
                pendingIntent.cancel();
            }
        }
    }
}
