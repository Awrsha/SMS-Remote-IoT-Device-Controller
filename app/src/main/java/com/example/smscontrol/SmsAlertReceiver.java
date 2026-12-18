package com.example.smscontrol;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SmsMessage;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

/**
 * Manifest-declared (not tied to MainActivity's lifecycle) so PIR motion alerts still work when
 * the app is fully closed, not just backgrounded. Posts a system notification only if the app
 * isn't already open and showing the alert live (see MainActivity.isAppInForeground), and always
 * persists the alert so the Sensors card renders correctly the next time the app is opened.
 */
public class SmsAlertReceiver extends BroadcastReceiver {

    private static final String CHANNEL_ID = "sms_control_alerts";
    private static final String PREFS_NAME = "SMSControlPrefs";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !"android.provider.Telephony.SMS_RECEIVED".equals(intent.getAction())) return;
        if (intent.getExtras() == null) return;

        Object[] pdus = (Object[]) intent.getExtras().get("pdus");
        if (pdus == null) return;

        String format = intent.getStringExtra("format");
        StringBuilder fullBody = new StringBuilder();
        String sender = null;

        for (Object pdu : pdus) {
            SmsMessage sms;
            try {
                sms = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                        ? SmsMessage.createFromPdu((byte[]) pdu, format)
                        : SmsMessage.createFromPdu((byte[]) pdu);
            } catch (Exception e) {
                continue;
            }
            if (sms == null) continue;
            if (sender == null) sender = sms.getOriginatingAddress();
            fullBody.append(sms.getMessageBody());
        }

        if (sender == null) return;

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String savedNumber = prefs.getString("phoneNumber", "");
        if (savedNumber.isEmpty() || !isSameNumber(sender, savedNumber)) return;

        String bodyLower = fullBody.toString().toLowerCase();
        if (!bodyLower.contains("pir motion detected")) return;

        // Persist regardless of foreground state -- the Sensors card needs this the next time
        // MainActivity opens or resumes.
        prefs.edit().putBoolean("sensor_alert_active", true).apply();

        if (!MainActivity.isAppInForeground) {
            showNotification(context, bodyLower);
        }
    }

    private boolean isSameNumber(String a, String b) {
        String digitsA = a.replaceAll("[^0-9]", "");
        String digitsB = b.replaceAll("[^0-9]", "");
        if (digitsA.isEmpty() || digitsB.isEmpty()) return false;
        int len = Math.min(Math.min(digitsA.length(), digitsB.length()), 10);
        if (len < 7) return digitsA.equals(digitsB);
        return digitsA.substring(digitsA.length() - len).equals(digitsB.substring(digitsB.length() - len));
    }

    private void showNotification(Context context, String bodyLower) {
        createChannelIfNeeded(context);

        String motionType = bodyLower.contains("long motion") ? "Long motion detected"
                : (bodyLower.contains("double trigger") ? "Double trigger - Alert!" : "Motion detected");

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("🏃 PIR Motion Sensor")
                .setContentText(motionType)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setVibrate(new long[]{0, 500, 200, 500})
                .setCategory(NotificationCompat.CATEGORY_ALARM);

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(context).notify((int) System.currentTimeMillis(), builder.build());
        }
    }

    private void createChannelIfNeeded(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Sensor Alerts", NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("Motion and door sensor notifications");
                manager.createNotificationChannel(channel);
            }
        }
    }
}
