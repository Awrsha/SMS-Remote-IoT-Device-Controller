package com.example.smscontrol;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.content.SharedPreferences;
import android.telephony.SmsManager;

/**
 * Sends a "Status" SMS in the background on a periodic schedule, independent of whether
 * MainActivity is open. This exists alongside (not instead of) the foreground Handler-based
 * auto-refresh: the Handler gives fast, real-time ticking while the app is open and visible,
 * while this JobService guarantees the refresh still happens -- respecting Doze mode and
 * battery restrictions the OS way -- when the app is backgrounded or closed.
 *
 * Uses android.app.job.JobScheduler directly (part of the Android framework since API 21)
 * rather than androidx.work, so it needs no extra Gradle dependency.
 *
 * Note: Android enforces a minimum periodic interval of 15 minutes for scheduled jobs; this
 * cannot replicate the in-app 5-minute foreground cadence, only supplement it for background
 * reliability.
 */
public class StatusRefreshJobService extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        // Quick, fire-and-forget SMS send -- no need for a background thread here.
        try {
            SharedPreferences prefs = getApplicationContext().getSharedPreferences("SMSControlPrefs", Context.MODE_PRIVATE);
            boolean autoRefreshEnabled = prefs.getBoolean("auto_refresh", false);
            String phone = prefs.getString("phoneNumber", "");

            if (autoRefreshEnabled && !phone.isEmpty()) {
                SmsManager smsManager = SmsManager.getDefault();
                int subId = prefs.getInt("sim_subscription_id", -1);
                if (subId != -1) {
                    try {
                        smsManager = SmsManager.getSmsManagerForSubscriptionId(subId);
                    } catch (Exception ignored) {
                        smsManager = SmsManager.getDefault();
                    }
                }
                smsManager.sendTextMessage(phone, null, "Status", null, null);
            }
        } catch (Exception ignored) {
            // Best-effort background refresh; a failure here just means we try again next cycle.
        }

        jobFinished(params, false);
        return false; // work is already done synchronously, no background thread left running
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false; // nothing to retry beyond the system's own periodic reschedule
    }
}
