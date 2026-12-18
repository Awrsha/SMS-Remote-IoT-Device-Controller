package com.example.smscontrol;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.NotificationChannel;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.NumberPicker;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Switch;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.Toolbar;
import android.app.KeyguardManager;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import android.widget.TimePicker;
import android.widget.DatePicker;
import java.lang.reflect.Type;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {

    private static final int PERMISSION_REQUEST_CODE = 100;
    private static final String CHANNEL_ID = "sms_control_alerts";
    private static final int DEFAULT_COMMAND_COUNT = 16; // built-in commands + section headers set up in setupLists(); custom ones start after this

    // Board's own clock: the SMS response only gives us a snapshot, so we anchor it against
    // the phone's elapsed-time clock and tick it forward locally so it doesn't look frozen.
    private Calendar boardTimeAnchor = null;
    private long boardTimeAnchorElapsedMs = 0;
    private static final String[] WEEKDAY_ABBR = {"Su", "Mo", "Tu", "We", "Th", "Fr", "Sa"};

    // Connection status: green if a status reply arrived recently, orange if it's gone stale,
    // red if we've never heard back (or no number is saved).
    private long lastStatusResponseElapsedMs = -1; // wall-clock millis (System.currentTimeMillis), persisted
    private static final long STATUS_STALE_AFTER_MS = 5 * 60 * 1000L; // 5 minutes

    // SMS delivery status tracking (sent/delivered ticks)
    private static final String ACTION_SMS_SENT = "com.example.smscontrol.SMS_SENT";
    private static final String ACTION_SMS_DELIVERED = "com.example.smscontrol.SMS_DELIVERED";
    private int smsRequestCodeCounter = 0;
    private BroadcastReceiver smsSentReceiver;
    private BroadcastReceiver smsDeliveredReceiver;

    // Debounce: ignore a second tap on the same command within this window
    private static final long COMMAND_DEBOUNCE_MS = 800;
    private final Map<String, Long> lastCommandSentAtByKey = new HashMap<>();

    // Monthly SMS sent counter (SMS costs money depending on the SIM plan)
    private static final String PREF_SMS_COUNT_MONTH = "sms_count_month";
    private static final String PREF_SMS_COUNT_VALUE = "sms_count_value";

    // App lock (biometric / device credential)
    private static final String PREF_APP_LOCK_ENABLED = "app_lock_enabled";
    private static final String PREF_SENSOR_ALERT_ACTIVE = "sensor_alert_active";

    // "What's New" dialog: bump this manually whenever new changelog content is added to
    // strings.xml (whats_new_body); simpler and more reliable than tracking the real APK
    // versionCode, since it's entirely in the developer's control.
    private static final int CURRENT_CHANGELOG_VERSION = 1;

    // Threshold automation (e.g. auto-turn-on the fan above a temperature threshold)
    private static final String PREF_AUTOMATION_ENABLED = "automation_temp_enabled";
    private static final String PREF_AUTOMATION_THRESHOLD = "automation_temp_threshold";
    private static final float AUTOMATION_HYSTERESIS_C = 1.0f; // avoid rapid on/off flapping near the threshold

    // Dual-SIM: which subscription to send commands from (-1 = default/only SIM)
    private static final String PREF_SIM_SUBSCRIPTION_ID = "sim_subscription_id";
    private boolean unlockedThisSession = false;
    private KeyguardManager keyguardManager;
    private final ActivityResultLauncher<Intent> appLockLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK) {
                    unlockedThisSession = true;
                } else {
                    Toast.makeText(this, R.string.msg_device_unlock_failed, Toast.LENGTH_SHORT).show();
                    finish();
                }
            }
    );

    // Voice command
    private final ActivityResultLauncher<Intent> voiceRecognitionLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    ArrayList<String> results = result.getData().getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                    if (results != null && !results.isEmpty()) {
                        handleVoiceCommand(results.get(0));
                    }
                }
            }
    );
    private EditText phoneNumberInput;
    private TextView statusBadge, statusDescriptionText, lastUpdateText, boardTimeText, boardTimeDiffText;
    private View statusSkeletonContainer;
    private RecyclerView commandsRecyclerView, messagesRecyclerView;
    private CommandAdapter commandAdapter;
    private MessageAdapter messageAdapter;
    private final List<CommandItem> commandList = new ArrayList<>();
    private final List<MessageItem> messageList = new ArrayList<>();
    private SharedPreferences prefs;
    private final Handler timeoutHandler = new Handler(Looper.getMainLooper());
    private final Handler liveClockHandler = new Handler(Looper.getMainLooper());
    private Runnable liveClockRunnable;
    private CommandItem pendingCommand = null;
    private long lastResponseTime = 0;
    private int failedAttempts = 0;
    private boolean autoRefreshEnabled = false;
    private Handler autoRefreshHandler = new Handler(Looper.getMainLooper());
    private Runnable autoRefreshRunnable;

    private Map<String, Boolean> deviceStates = new HashMap<>();
    private Map<String, String> alarmInfo = new HashMap<>();

    private final BroadcastReceiver smsReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Bundle bundle = intent.getExtras();
            if (bundle != null) {
                Object[] pdus = (Object[]) bundle.get("pdus");
                if (pdus != null) {
                    for (Object pdu : pdus) {
                        SmsMessage sms = SmsMessage.createFromPdu((byte[]) pdu);
                        String sender = sms.getOriginatingAddress();
                        String messageBody = sms.getMessageBody();
                        String savedNumber = phoneNumberInput.getText().toString().trim();

                        if (sender != null && isSameNumber(sender, savedNumber)) {
                            handleDeviceResponse(messageBody, sms.getTimestampMillis());
                        }
                    }
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        prefs = getSharedPreferences("SMSControlPrefs", MODE_PRIVATE);
        lastStatusResponseElapsedMs = prefs.getLong("last_status_response_millis", -1);
        createNotificationChannel();
        initViews();
        setupLists();
        loadChatHistory();
        loadCommandStates();
        loadDisabledCommands();
        reorderCommandList();
        if (commandAdapter != null) commandAdapter.notifyDataSetChanged();
        checkPermissions();
        registerSmsReceiver();
        registerDeliveryReceivers();
        setupAutoRefresh();
        updateStatusDisplay();
        showWhatsNewIfNeeded();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            CharSequence name = "Sensor Alerts";
            String description = "Motion and door sensor notifications";
            int importance = NotificationManager.IMPORTANCE_HIGH;
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, name, importance);
            channel.setDescription(description);
            channel.enableVibration(true);
            channel.setVibrationPattern(new long[]{0, 500, 200, 500});

            NotificationManager notificationManager = getSystemService(NotificationManager.class);
            notificationManager.createNotificationChannel(channel);
        }
    }

    private void initViews() {
        phoneNumberInput = findViewById(R.id.phoneNumberInput);
        statusBadge = findViewById(R.id.statusBadge);
        statusDescriptionText = findViewById(R.id.statusDescriptionText);
        statusSkeletonContainer = findViewById(R.id.statusSkeletonContainer);
        lastUpdateText = findViewById(R.id.lastUpdateText);
        boardTimeText = findViewById(R.id.boardTimeText);
        boardTimeDiffText = findViewById(R.id.boardTimeDiffText);
        commandsRecyclerView = findViewById(R.id.commandsRecyclerView);
        messagesRecyclerView = findViewById(R.id.messagesRecyclerView);
        Button savePhoneButton = findViewById(R.id.savePhoneButton);
        TextView manageCommandsButton = findViewById(R.id.manageCommandsButton);
        if (manageCommandsButton != null) {
            manageCommandsButton.setOnClickListener(v -> showAddCommandDialog());
        }

        String savedNumber = prefs.getString("phoneNumber", "");
        phoneNumberInput.setText(savedNumber);
        updateStatusUI(savedNumber);

        savePhoneButton.setOnClickListener(v -> {
            String number = phoneNumberInput.getText().toString().trim();
            if (!isValidPhoneNumber(number)) {
                Toast.makeText(this, R.string.msg_invalid_phone, Toast.LENGTH_LONG).show();
                return;
            }
            prefs.edit().putString("phoneNumber", number).commit();
            updateStatusUI(number);
            Toast.makeText(this, R.string.msg_settings_saved, Toast.LENGTH_SHORT).show();

            new Handler().postDelayed(this::sendRefreshCommand, 1000);
        });

        liveClockRunnable = new Runnable() {
            @Override
            public void run() {
                String currentTime = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
                lastUpdateText.setText(getString(R.string.current_time_prefix, currentTime));
                tickBoardTime();
                refreshConnectionStatus();
                liveClockHandler.postDelayed(this, 1000);
            }
        };
        liveClockHandler.post(liveClockRunnable);
    }

    /** Advances the last-known board time forward by however long has elapsed since we received it. */
    private void tickBoardTime() {
        if (boardTimeAnchor == null || boardTimeText == null) return;
        long elapsed = SystemClock.elapsedRealtime() - boardTimeAnchorElapsedMs;
        Calendar ticked = (Calendar) boardTimeAnchor.clone();
        ticked.add(Calendar.MILLISECOND, (int) elapsed);
        boardTimeText.setText(getString(R.string.board_time_prefix, formatBoardTime(ticked)));

        if (boardTimeDiffText != null) {
            // The board only reports whole minutes, so this is how far off (in whole minutes/
            // seconds) our best estimate of the board's clock is from the phone's actual clock.
            long diffMs = System.currentTimeMillis() - ticked.getTimeInMillis();
            long diffSeconds = Math.round(diffMs / 1000.0);
            String label;
            if (Math.abs(diffSeconds) < 2) {
                label = getString(R.string.time_diff_in_sync);
            } else if (diffSeconds > 0) {
                label = getString(R.string.time_diff_behind, diffSeconds);
            } else {
                label = getString(R.string.time_diff_ahead, Math.abs(diffSeconds));
            }
            boardTimeDiffText.setText(label);
        }
    }

    /** Parses a board time string like "21:30 We 02/09/26" and starts ticking it forward locally. */
    private void setBoardTimeFromResponse(String rawBoardTime, long smsTimestampMillis) {
        Calendar parsed = parseBoardTimeString(rawBoardTime);
        if (parsed != null) {
            boardTimeAnchor = parsed;
            // Anchor against the moment the SMS was actually timestamped by the carrier
            // (SmsMessage#getTimestampMillis), not "now" -- the gap between the SMS being
            // sent and our onReceive callback actually running (broadcast dispatch delay,
            // Doze deferral, etc.) would otherwise get baked into the Time Diff as if the
            // board's clock itself were behind.
            long elapsedNow = SystemClock.elapsedRealtime();
            long wallNow = System.currentTimeMillis();
            boardTimeAnchorElapsedMs = elapsedNow - (wallNow - smsTimestampMillis);
            tickBoardTime();
        } else if (boardTimeText != null) {
            // Fall back to showing the raw string as-is if it doesn't match the expected format
            boardTimeAnchor = null;
            boardTimeText.setText(getString(R.string.board_time_prefix, rawBoardTime));
            if (boardTimeDiffText != null) boardTimeDiffText.setText("");
        }
    }

    private Calendar parseBoardTimeString(String raw) {
        // (?<![\d:]) stops the match from starting right after a digit or colon, so a real
        // "17:06:11 Sa 05/09/26" timestamp can't be mis-read as "06:11 Sa 05/09/26" by
        // accidentally matching the seconds field as if it were the hour.
        Pattern p = Pattern.compile("(?<![\\d:])(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s+(?:\\S+\\s+)?(\\d{1,2})/(\\d{1,2})/(\\d{2,4})");
        Matcher m = p.matcher(raw);
        if (!m.find()) return null;
        try {
            int hour = Integer.parseInt(m.group(1));
            int minute = Integer.parseInt(m.group(2));
            int second = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;
            int day = Integer.parseInt(m.group(4));
            int month = Integer.parseInt(m.group(5));
            int year = Integer.parseInt(m.group(6));
            if (year < 100) year += 2000;

            Calendar cal = Calendar.getInstance();
            cal.set(year, month - 1, day, hour, minute, second);
            cal.set(Calendar.MILLISECOND, 0);
            return cal;
        } catch (Exception e) {
            return null;
        }
    }

    private String formatBoardTime(Calendar cal) {
        String hh = String.format(Locale.US, "%02d", cal.get(Calendar.HOUR_OF_DAY));
        String mm = String.format(Locale.US, "%02d", cal.get(Calendar.MINUTE));
        String weekday = WEEKDAY_ABBR[cal.get(Calendar.DAY_OF_WEEK) - 1];
        String dd = String.format(Locale.US, "%02d", cal.get(Calendar.DAY_OF_MONTH));
        String moM = String.format(Locale.US, "%02d", cal.get(Calendar.MONTH) + 1);
        String yy = String.format(Locale.US, "%02d", cal.get(Calendar.YEAR) % 100);
        return hh + ":" + mm + " " + weekday + " " + dd + "/" + moM + "/" + yy;
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        MenuItem autoRefreshItem = menu.findItem(R.id.action_auto_refresh);
        if (autoRefreshItem != null) {
            autoRefreshEnabled = prefs.getBoolean("auto_refresh", false);
            autoRefreshItem.setChecked(autoRefreshEnabled);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();

        if (id == R.id.action_refresh_all) {
            sendRefreshCommand();
            return true;
        } else if (id == R.id.action_auto_refresh) {
            autoRefreshEnabled = !autoRefreshEnabled;
            item.setChecked(autoRefreshEnabled);
            prefs.edit().putBoolean("auto_refresh", autoRefreshEnabled).apply();
            if (autoRefreshEnabled) {
                startAutoRefresh();
                scheduleBackgroundRefresh();
                Toast.makeText(this, R.string.msg_auto_refresh_on, Toast.LENGTH_SHORT).show();
            } else {
                stopAutoRefresh();
                cancelBackgroundRefresh();
                Toast.makeText(this, R.string.msg_auto_refresh_off, Toast.LENGTH_SHORT).show();
            }
            return true;
        } else if (id == R.id.action_clear_log) {
            showClearLogDialog();
            return true;
        } else if (id == R.id.action_add_command) {
            showAddCommandDialog();
            return true;
        } else if (id == R.id.action_settings) {
            showSettingsDialog();
            return true;
        } else if (id == R.id.action_backup) {
            backupConfiguration();
            return true;
        } else if (id == R.id.action_quick_commands) {
            showQuickCommandsDialog();
            return true;
        } else if (id == R.id.action_voice_command) {
            startVoiceRecognition();
            return true;
        } else if (id == R.id.action_voice_help) {
            showVoiceCommandHelp();
            return true;
        } else if (id == R.id.action_commands_guide) {
            showCommandsGuide();
            return true;
        } else if (id == R.id.action_battery_optimization) {
            requestIgnoreBatteryOptimizations();
            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    private static final int BACKGROUND_REFRESH_JOB_ID = 1001;

    /** Guarantees the Status check keeps happening roughly every 15 min (the system's floor for periodic jobs) even when the app is closed. Uses JobScheduler directly -- part of the Android framework, no extra library dependency needed. */
    private void scheduleBackgroundRefresh() {
        try {
            JobScheduler scheduler = (JobScheduler) getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;

            JobInfo jobInfo = new JobInfo.Builder(BACKGROUND_REFRESH_JOB_ID,
                    new ComponentName(this, StatusRefreshJobService.class))
                    .setPeriodic(15 * 60 * 1000L) // 15 minutes: the minimum Android allows for periodic jobs
                    // NOTE: setPersisted(true) is deliberately NOT used -- it requires the
                    // RECEIVE_BOOT_COMPLETED permission and throws otherwise. The job is
                    // re-scheduled every time the app is opened anyway (see onResume), so it
                    // doesn't need to survive a device reboot on its own.
                    .build();
            scheduler.schedule(jobInfo);
        } catch (Exception e) {
            // Background refresh is a nice-to-have, not core functionality -- never let a
            // scheduling failure crash the app.
        }
    }

    private void cancelBackgroundRefresh() {
        try {
            JobScheduler scheduler = (JobScheduler) getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler != null) scheduler.cancel(BACKGROUND_REFRESH_JOB_ID);
        } catch (Exception ignored) {
        }
    }

    private void setupAutoRefresh() {
        autoRefreshRunnable = new Runnable() {
            @Override
            public void run() {
                if (autoRefreshEnabled) {
                    sendRefreshCommand();
                    autoRefreshHandler.postDelayed(this, 300000);
                }
            }
        };
    }

    private void startAutoRefresh() {
        stopAutoRefresh();
        autoRefreshHandler.postDelayed(autoRefreshRunnable, 300000);
    }

    private void stopAutoRefresh() {
        autoRefreshHandler.removeCallbacks(autoRefreshRunnable);
    }

    private void sendRefreshCommand() {
        String phone = phoneNumberInput.getText().toString().trim();
        if (phone.isEmpty()) {
            Toast.makeText(this, R.string.msg_configure_phone_first_short, Toast.LENGTH_SHORT).show();
            return;
        }

        if (commandList.size() > 0) {
            CommandItem statusCmd = commandList.get(0);
            sendCommand("Status", statusCmd, 0);
            Toast.makeText(this, R.string.msg_refreshing, Toast.LENGTH_SHORT).show();
        }
    }

    private void showClearLogDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_log_title)
                .setMessage(R.string.clear_log_message)
                .setPositiveButton(R.string.btn_clear, (d, w) -> {
                    messageList.clear();
                    messageAdapter.notifyDataSetChanged();
                    saveChatHistory();
                    Toast.makeText(this, R.string.msg_history_cleared, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showAddCommandDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_command, null);
        EditText iconInput = view.findViewById(R.id.iconInput);
        EditText labelInput = view.findViewById(R.id.labelInput);
        EditText descInput = view.findViewById(R.id.descInput);
        EditText commandInput = view.findViewById(R.id.commandInput);
        EditText keyInput = view.findViewById(R.id.keyInput);
        Switch toggleSwitch = view.findViewById(R.id.toggleSwitch);

        new AlertDialog.Builder(this)
                .setTitle(R.string.add_command_title)
                .setView(view)
                .setPositiveButton(R.string.btn_add, (d, w) -> {
                    String icon = iconInput.getText().toString().trim();
                    String label = labelInput.getText().toString().trim();
                    String desc = descInput.getText().toString().trim();
                    String command = commandInput.getText().toString().trim();
                    String key = keyInput.getText().toString().trim();
                    boolean toggleable = toggleSwitch.isChecked();

                    if (label.isEmpty() || command.isEmpty()) {
                        Toast.makeText(this, R.string.msg_label_command_required, Toast.LENGTH_SHORT).show();
                        return;
                    }

                    if (icon.isEmpty()) icon = "⚙️";
                    if (key.isEmpty()) key = command.toLowerCase();

                    CommandItem newCmd = new CommandItem(icon, label, desc, command, key, toggleable, false);
                    newCmd.setOriginalOrder(nextOriginalOrder());
                    commandList.add(newCmd);
                    commandAdapter.notifyItemInserted(commandList.size() - 1);
                    saveCommandStates();
                    Toast.makeText(this, R.string.msg_command_added, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * Builds a row of buttons, one per active SIM, only if the device actually has more than
     * one (single-SIM devices and devices without the READ_PHONE_STATE permission granted
     * simply never show this section -- it's an optional convenience, not a hard requirement).
     */
    private void populateSimSelector(View dialogView) {
        View section = dialogView.findViewById(R.id.simSelectorSection);
        LinearLayout container = dialogView.findViewById(R.id.simSelectorContainer);
        if (section == null || container == null) return;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
            section.setVisibility(View.GONE); // SubscriptionManager doesn't exist before API 22
            return;
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            section.setVisibility(View.GONE);
            return;
        }

        List<SubscriptionInfo> subs;
        try {
            SubscriptionManager sm = (SubscriptionManager) getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            subs = (sm != null) ? sm.getActiveSubscriptionInfoList() : null;
        } catch (SecurityException e) {
            subs = null;
        }

        if (subs == null || subs.size() < 2) {
            section.setVisibility(View.GONE);
            return;
        }

        section.setVisibility(View.VISIBLE);
        container.removeAllViews();
        int selectedSubId = prefs.getInt(PREF_SIM_SUBSCRIPTION_ID, -1);

        for (SubscriptionInfo info : subs) {
            Button simButton = new Button(this);
            CharSequence label = info.getDisplayName() != null ? info.getDisplayName() : ("SIM " + info.getSimSlotIndex());
            simButton.setText(label);
            simButton.setTextSize(14f);
            simButton.setAllCaps(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dpToPx(48), 1f);
            lp.setMarginEnd(dpToPx(6));
            simButton.setLayoutParams(lp);

            boolean isSelected = info.getSubscriptionId() == selectedSubId
                    || (selectedSubId == -1 && subs.indexOf(info) == 0); // default to first SIM if none chosen yet
            tintSimButton(simButton, isSelected);

            simButton.setOnClickListener(v -> {
                prefs.edit().putInt(PREF_SIM_SUBSCRIPTION_ID, info.getSubscriptionId()).apply();
                for (int i = 0; i < container.getChildCount(); i++) {
                    View child = container.getChildAt(i);
                    if (child instanceof Button) {
                        tintSimButton((Button) child, child == v);
                    }
                }
            });

            container.addView(simButton);
        }
    }

    private void tintSimButton(Button button, boolean selected) {
        int selectedBg = ContextCompat.getColor(this, R.color.accent_blue);
        int unselectedBg = ContextCompat.getColor(this, R.color.surface_muted);
        int selectedText = ContextCompat.getColor(this, R.color.text_on_accent);
        int unselectedText = ContextCompat.getColor(this, R.color.text_primary);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(selected ? selectedBg : unselectedBg));
        button.setTextColor(selected ? selectedText : unselectedText);
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    /** Returns the SmsManager for the user's chosen SIM, or the device default if none was chosen / only one SIM exists. */
    private SmsManager getPreferredSmsManager() {
        int subId = prefs.getInt(PREF_SIM_SUBSCRIPTION_ID, -1);
        if (subId != -1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            try {
                return SmsManager.getSmsManagerForSubscriptionId(subId);
            } catch (Exception ignored) {
                // Fall through to default if the chosen SIM is no longer available (removed, etc.)
            }
        }
        return SmsManager.getDefault();
    }

    private void showSettingsDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        EditText phoneInput = view.findViewById(R.id.phoneInput);
        EditText timeoutInput = view.findViewById(R.id.timeoutInput);
        Switch vibrateSwitch = view.findViewById(R.id.vibrateSwitch);
        Switch soundSwitch = view.findViewById(R.id.soundSwitch);
        Switch appLockSwitch = view.findViewById(R.id.appLockSwitch);
        Switch autoFanSwitch = view.findViewById(R.id.autoFanSwitch);
        EditText tempThresholdInput = view.findViewById(R.id.tempThresholdInput);
        TextView smsCountText = view.findViewById(R.id.smsCountText);

        String savedNumber = prefs.getString("phoneNumber", "");
        int timeout = prefs.getInt("timeout", 30);
        boolean vibrate = prefs.getBoolean("vibrate", true);
        boolean sound = prefs.getBoolean("sound", false);
        boolean appLock = prefs.getBoolean(PREF_APP_LOCK_ENABLED, false);
        boolean autoFan = prefs.getBoolean(PREF_AUTOMATION_ENABLED, false);
        float tempThreshold = prefs.getFloat(PREF_AUTOMATION_THRESHOLD, 30f);

        phoneInput.setText(savedNumber);
        timeoutInput.setText(String.valueOf(timeout));
        vibrateSwitch.setChecked(vibrate);
        soundSwitch.setChecked(sound);
        appLockSwitch.setChecked(appLock);
        autoFanSwitch.setChecked(autoFan);
        tempThresholdInput.setText(String.valueOf((int) tempThreshold));
        smsCountText.setText(getString(R.string.settings_sms_count, getSmsCountThisMonth()));
        populateSimSelector(view);

        appLockSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked && !canUseDeviceLock()) {
                Toast.makeText(this, R.string.msg_device_lock_required, Toast.LENGTH_LONG).show();
                appLockSwitch.setChecked(false);
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_title)
                .setView(view)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    try {
                        String newPhone = phoneInput.getText().toString().trim();
                        int newTimeout = Integer.parseInt(timeoutInput.getText().toString());
                        float newThreshold = tempThreshold;
                        try {
                            newThreshold = Float.parseFloat(tempThresholdInput.getText().toString());
                        } catch (NumberFormatException ignored) {
                        }

                        if (!isValidPhoneNumber(newPhone)) {
                            Toast.makeText(this, R.string.msg_invalid_phone, Toast.LENGTH_LONG).show();
                            return;
                        }

                        prefs.edit()
                                .putString("phoneNumber", newPhone)
                                .putInt("timeout", newTimeout)
                                .putBoolean("vibrate", vibrateSwitch.isChecked())
                                .putBoolean("sound", soundSwitch.isChecked())
                                .putBoolean(PREF_APP_LOCK_ENABLED, appLockSwitch.isChecked() && canUseDeviceLock())
                                .putBoolean(PREF_AUTOMATION_ENABLED, autoFanSwitch.isChecked())
                                .putFloat(PREF_AUTOMATION_THRESHOLD, newThreshold)
                                .commit();

                        phoneNumberInput.setText(newPhone);
                        updateStatusUI(newPhone);
                        Toast.makeText(this, R.string.msg_settings_saved, Toast.LENGTH_SHORT).show();
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.msg_invalid_value, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void showQuickCommandsDialog() {
        CharSequence[] commands = {
                "🔴 Turn Off All",
                "🟢 Turn On All",
                "🔄 Restart",
                "⚠️ Emergency"
        };

        new AlertDialog.Builder(this)
                .setTitle(R.string.quick_commands_title)
                .setItems(commands, (d, which) -> {
                    String cmd = "";
                    switch (which) {
                        case 0: cmd = "AllOff"; break;
                        case 1: cmd = "AllOn"; break;
                        case 2: cmd = "Restart"; break;
                        case 3: cmd = "Emergency"; break;
                    }
                    if (!cmd.isEmpty()) {
                        CommandItem quickCmd = new CommandItem("⚡", "Quick", cmd, cmd, "quick", false, false);
                        sendCommand(cmd, quickCmd, -1);
                    }
                })
                .show();
    }

    private void startVoiceRecognition() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST_CODE);
            Toast.makeText(this, R.string.msg_mic_permission_needed, Toast.LENGTH_LONG).show();
            return;
        }

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentVoiceRecognitionLanguageTag());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt));

        if (intent.resolveActivity(getPackageManager()) != null) {
            voiceRecognitionLauncher.launch(intent);
        } else {
            Toast.makeText(this, R.string.msg_voice_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    /** Very small keyword-based Persian/English voice command parser -> maps to an existing CommandItem. */
    // Single source of truth for voice commands: {commandKey, displayLabel, keyword1, keyword2, ...}
    // Used both to parse spoken text and to build the "what can I say" help dialog.
    private static final String[][] VOICE_COMMAND_GROUPS = {
            {"water", "پمپ آب", "آب", "پمپ آب", "پمپ", "pump", "water"},
            {"l1", "چراغ ۱", "چراغ یک", "چراغ 1", "لامپ یک", "لامپ 1", "چراغ اول", "led1"},
            {"l2", "چراغ ۲", "چراغ دو", "چراغ 2", "لامپ دو", "لامپ 2", "چراغ دوم", "led2"},
            {"fan", "فن", "فن", "پنکه", "fan"},
            {"sensors", "سنسورها", "سنسور", "حسگر", "sensor"},
            {"alarms", "آژیرها", "آژیر", "الارم", "هشدار", "alarm"},
            {"status", "وضعیت سیستم", "وضعیت", "استاتوس", "status"},
    };

    /** Speech recognition language follows the app's current language (falls back to Persian if unset). */
    private String currentVoiceRecognitionLanguageTag() {
        return "fa-IR";
    }

    /** Lists every command in the grid with what it does, grouped by the same section headers shown in the UI. */
    private void showCommandsGuide() {
        StringBuilder sb = new StringBuilder();

        for (CommandItem item : commandList) {
            if (item.isHeader()) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("▸ ").append(item.getLabel()).append("\n");
                continue;
            }
            String icon = item.getOriginalIcon();
            String label = item.getLabel();
            String desc = item.getDescription();
            sb.append("   ").append(icon).append("  ").append(label);
            if (desc != null && !desc.isEmpty()) {
                sb.append(" — ").append(desc);
            }
            sb.append("\n");
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_commands_guide)
                .setMessage(sb.toString().trim())
                .setPositiveButton(R.string.voice_help_dismiss, null)
                .show();
    }

    private void showVoiceCommandHelp() {
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.voice_help_intro)).append("\n");

        for (String[] group : VOICE_COMMAND_GROUPS) {
            String key = group[0];
            CommandItem existing = findCommandByKey(key);
            String label = existing != null ? existing.getLabel() : group[1];
            sb.append("🔹 ").append(label).append("\n");
            if (key.equals("status")) {
                sb.append(getString(R.string.voice_help_status_hint));
            } else {
                sb.append(getString(R.string.voice_help_on_example, label));
                sb.append(getString(R.string.voice_help_off_example, label));
            }
        }

        sb.append(getString(R.string.voice_help_footer));

        new AlertDialog.Builder(this)
                .setTitle(R.string.voice_help_title)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.voice_help_dismiss, null)
                .setNeutralButton(R.string.voice_help_try, (d, w) -> startVoiceRecognition())
                .show();
    }

    /** True if any of the given words appears as a whole word in text (works for mixed Persian/English sentences, in any order). */
    private boolean containsWord(String text, String... words) {
        for (String word : words) {
            if (Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])").matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private void handleVoiceCommand(String spokenText) {
        String text = spokenText.toLowerCase(Locale.getDefault());

        String matchedKey = null;
        for (String[] group : VOICE_COMMAND_GROUPS) {
            for (int i = 2; i < group.length; i++) {
                if (text.contains(group[i])) {
                    matchedKey = group[0];
                    break;
                }
            }
            if (matchedKey != null) break;
        }

        if (matchedKey == null) {
            Toast.makeText(this, getString(R.string.msg_voice_not_understood, spokenText), Toast.LENGTH_LONG).show();
            return;
        }

        CommandItem item = findCommandByKey(matchedKey);
        if (item == null || item.isDisabled()) {
            Toast.makeText(this, R.string.msg_voice_command_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }

        int position = commandList.indexOf(item);
        boolean hasOn = containsWord(text, "روشن", "روشنش", "باز کن", "فعال", "on");
        boolean hasOff = containsWord(text, "خاموش", "خاموشش", "بستن", "غیرفعال", "off");

        if (item.isToggleable()) {
            boolean newState;
            if (hasOn && !hasOff) newState = true;
            else if (hasOff && !hasOn) newState = false;
            else newState = !item.getCurrentState();

            String cmd = item.getCommandBase() + (newState ? " on" : " off");
            Toast.makeText(this, getString(R.string.msg_voice_executed, item.getLabel(), getString(newState ? R.string.word_on : R.string.word_off)), Toast.LENGTH_SHORT).show();
            sendCommand(cmd, item, position);
        } else {
            Toast.makeText(this, getString(R.string.msg_voice_executed_simple, item.getLabel()), Toast.LENGTH_SHORT).show();
            sendCommand(item.getCommandBase(), item, position);
        }
    }

    private void showWhatsNewIfNeeded() {
        int lastSeen = prefs.getInt("last_seen_changelog_version", 0);
        if (lastSeen >= CURRENT_CHANGELOG_VERSION) return;

        new AlertDialog.Builder(this)
                .setTitle(R.string.whats_new_title)
                .setMessage(R.string.whats_new_body)
                .setPositiveButton(R.string.voice_help_dismiss, null)
                .show();

        prefs.edit().putInt("last_seen_changelog_version", CURRENT_CHANGELOG_VERSION).apply();
    }

    private void backupConfiguration() {
        Map<String, Object> backup = new HashMap<>();
        backup.put("phoneNumber", prefs.getString("phoneNumber", ""));
        backup.put("timestamp", System.currentTimeMillis());

        String json = new Gson().toJson(backup);
        prefs.edit().putString("backup", json).apply();

        Toast.makeText(this, R.string.msg_backup_created, Toast.LENGTH_LONG).show();
    }

    private void updateStatusDisplay() {
        if (statusDescriptionText == null) return;

        StringBuilder status = new StringBuilder();

        if (deviceStates.containsKey("sensors")) {
            status.append("Sensors: ").append(deviceStates.get("sensors") ? "ENABLED" : "DISABLED").append("\n");
        }

        if (deviceStates.containsKey("alarms")) {
            status.append("Timers: ").append(deviceStates.get("alarms") ? "ENABLED" : "DISABLED").append("\n");
        }

        for (int i = 1; i <= 3; i++) {
            String key = "l" + i;
            if (deviceStates.containsKey(key)) {
                status.append("LED").append(i).append(": ").append(deviceStates.get(key) ? "ON" : "OFF");
                if (alarmInfo.containsKey(key)) {
                    status.append(" (").append(alarmInfo.get(key)).append(")");
                }
                status.append("\n");
            }
        }

        if (deviceStates.containsKey("water")) {
            status.append("Water: ").append(deviceStates.get("water") ? "ON" : "OFF");
            if (alarmInfo.containsKey("water")) {
                status.append(" (").append(alarmInfo.get("water")).append(")");
            }
            status.append("\n");
        }

        if (deviceStates.containsKey("fan")) {
            status.append("Fan: ").append(deviceStates.get("fan") ? "ON" : "OFF").append("\n");
        }

        if (status.length() == 0) {
            showStatusSkeleton(true);
        } else {
            showStatusSkeleton(false);
            statusDescriptionText.setText(status.toString().trim());
        }
    }

    /** Shows a gently pulsing skeleton placeholder instead of a blank card before the first status arrives. */
    private void showStatusSkeleton(boolean show) {
        if (statusSkeletonContainer == null || statusDescriptionText == null) return;

        if (show) {
            statusSkeletonContainer.setVisibility(View.VISIBLE);
            statusDescriptionText.setVisibility(View.GONE);
            if (statusSkeletonContainer.getTag() == null) {
                ObjectAnimator pulse = ObjectAnimator.ofFloat(statusSkeletonContainer, "alpha", 0.4f, 1f);
                pulse.setDuration(800);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.start();
                statusSkeletonContainer.setTag(pulse);
            }
        } else {
            Object tag = statusSkeletonContainer.getTag();
            if (tag instanceof ObjectAnimator) {
                ((ObjectAnimator) tag).cancel();
                statusSkeletonContainer.setTag(null);
                statusSkeletonContainer.setAlpha(1f);
            }
            statusSkeletonContainer.setVisibility(View.GONE);
            statusDescriptionText.setVisibility(View.VISIBLE);
        }
    }

    private void registerSmsReceiver() {
        IntentFilter filter = new IntentFilter("android.provider.Telephony.SMS_RECEIVED");
        ContextCompat.registerReceiver(this, smsReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
    }

    private void registerDeliveryReceivers() {
        smsSentReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long msgId = intent.getLongExtra("message_id", -1);
                String status = (getResultCode() == RESULT_OK) ? MessageItem.STATUS_SENT : MessageItem.STATUS_FAILED;
                updateMessageDeliveryStatus(msgId, status);
            }
        };
        smsDeliveredReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long msgId = intent.getLongExtra("message_id", -1);
                if (getResultCode() == RESULT_OK) {
                    updateMessageDeliveryStatus(msgId, MessageItem.STATUS_DELIVERED);
                }
            }
        };

        IntentFilter sentFilter = new IntentFilter(ACTION_SMS_SENT);
        IntentFilter deliveredFilter = new IntentFilter(ACTION_SMS_DELIVERED);
        ContextCompat.registerReceiver(this, smsSentReceiver, sentFilter, ContextCompat.RECEIVER_NOT_EXPORTED);
        ContextCompat.registerReceiver(this, smsDeliveredReceiver, deliveredFilter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private boolean isSameNumber(String a, String b) {
        if (a == null || b == null) return false;
        String digitsA = a.replaceAll("[^0-9]", "");
        String digitsB = b.replaceAll("[^0-9]", "");
        if (digitsA.isEmpty() || digitsB.isEmpty()) return false;
        // Compare the last 9-10 digits so local vs. +country-code formats (e.g. 0912... vs +98912...) still match
        int len = Math.min(Math.min(digitsA.length(), digitsB.length()), 10);
        if (len < 7) return digitsA.equals(digitsB);
        return digitsA.substring(digitsA.length() - len).equals(digitsB.substring(digitsB.length() - len));
    }

    private boolean isValidPhoneNumber(String number) {
        if (number == null) return false;
        // Accepts an optional leading +, then 8-15 digits — covers local (0912...),
        // international (+98912...) and 00-prefixed formats without being overly strict
        // about a specific country.
        return number.matches("^\\+?\\d{8,15}$");
    }

    private boolean canUseDeviceLock() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false; // isDeviceSecure() needs API 23
        if (keyguardManager == null) keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return keyguardManager != null && keyguardManager.isDeviceSecure();
    }

    private void showAppLockPromptIfNeeded() {
        if (unlockedThisSession) return;
        if (!prefs.getBoolean(PREF_APP_LOCK_ENABLED, false) || !canUseDeviceLock()) {
            unlockedThisSession = true;
            return;
        }

        // Reuses the device's own lock screen (PIN/pattern/password/fingerprint, whatever the
        // user already set up in Android Settings) -- no extra library or dependency needed.
        Intent intent = keyguardManager.createConfirmDeviceCredentialIntent(
                "باز کردن قفل", "برای دسترسی به کنترل باغچه، هویتت رو تایید کن");
        if (intent != null) {
            appLockLauncher.launch(intent);
        } else {
            unlockedThisSession = true;
        }
    }

    private String currentMonthKey() {
        return new SimpleDateFormat("yyyy-MM", Locale.US).format(new Date());
    }

    private void incrementSmsCounter() {
        String currentMonth = currentMonthKey();
        String savedMonth = prefs.getString(PREF_SMS_COUNT_MONTH, "");
        int count = currentMonth.equals(savedMonth) ? prefs.getInt(PREF_SMS_COUNT_VALUE, 0) : 0;
        count++;
        prefs.edit()
                .putString(PREF_SMS_COUNT_MONTH, currentMonth)
                .putInt(PREF_SMS_COUNT_VALUE, count)
                .apply();
    }

    private int getSmsCountThisMonth() {
        String currentMonth = currentMonthKey();
        String savedMonth = prefs.getString(PREF_SMS_COUNT_MONTH, "");
        if (!currentMonth.equals(savedMonth)) return 0;
        return prefs.getInt(PREF_SMS_COUNT_VALUE, 0);
    }

    private void requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Toast.makeText(this, R.string.msg_battery_already_exempt, Toast.LENGTH_SHORT).show();
            return; // battery optimization / doze mode doesn't exist before API 23
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        String packageName = getPackageName();
        if (pm != null && pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, R.string.msg_battery_already_exempt, Toast.LENGTH_SHORT).show();
            return;
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.battery_dialog_title)
                .setMessage(R.string.battery_dialog_message)
                .setPositiveButton(R.string.battery_dialog_positive, (d, w) -> {
                    try {
                        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        intent.setData(Uri.parse("package:" + packageName));
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(this, R.string.msg_battery_settings_unavailable, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.battery_dialog_negative, null)
                .show();
    }

    private void updateStatusUI(String number) {
        if (statusBadge == null) return;

        if (number.isEmpty()) {
            statusBadge.setText(R.string.status_not_configured);
            statusBadge.setBackgroundResource(R.drawable.badge_offline);
            return;
        }

        if (lastStatusResponseElapsedMs <= 0) {
            // We have a saved number but have never received a Status reply from it
            statusBadge.setText(getString(R.string.status_disconnected, number));
            statusBadge.setBackgroundResource(R.drawable.badge_offline);
            return;
        }

        long timeSinceStatus = System.currentTimeMillis() - lastStatusResponseElapsedMs;
        if (timeSinceStatus < STATUS_STALE_AFTER_MS) {
            statusBadge.setText(getString(R.string.status_connected, number));
            statusBadge.setBackgroundResource(R.drawable.badge_online);
        } else {
            statusBadge.setText(getString(R.string.status_idle, number));
            statusBadge.setBackgroundResource(R.drawable.badge_idle);
        }
    }

    /** Re-evaluates the connection badge against the clock, e.g. to flip green -> orange as 5 minutes pass. */
    private void refreshConnectionStatus() {
        if (phoneNumberInput == null) return;
        updateStatusUI(phoneNumberInput.getText().toString().trim());
    }

    private void setupLists() {
        commandList.clear();

        commandList.add(CommandItem.createHeader(getString(R.string.header_main_commands), "header_main"));
        commandList.add(new CommandItem("📡", getString(R.string.cmd_status_label), getString(R.string.cmd_status_desc), "Status", "status", false, false));
        commandList.add(new CommandItem("🚪", getString(R.string.cmd_sensors_label), getString(R.string.cmd_sensors_desc), "Sensors", "sensors", true, false));
        commandList.add(new CommandItem("🕒", getString(R.string.cmd_rtc_label), getString(R.string.cmd_rtc_desc), "Rtc", "rtc", false, false));

        commandList.add(CommandItem.createHeader(getString(R.string.header_scheduling), "header_scheduling"));
        commandList.add(new CommandItem("🛡️", getString(R.string.cmd_alarms_label), getString(R.string.cmd_alarms_desc), "Alarms", "alarms", true, false));
        commandList.add(new CommandItem("⏰", getString(R.string.cmd_alarm1_label), getString(R.string.cmd_alarm1_desc), "Alarm1", "alarm1", false, false));
        commandList.add(new CommandItem("⏰", getString(R.string.cmd_alarm2_label), getString(R.string.cmd_alarm2_desc), "Alarm2", "alarm2", false, false));
        commandList.add(new CommandItem("⏰", getString(R.string.cmd_alarm3_label), getString(R.string.cmd_alarm3_desc), "Alarm3", "alarm3", false, false));

        commandList.add(CommandItem.createHeader(getString(R.string.header_instant_actions), "header_instant"));
        commandList.add(new CommandItem("💡", getString(R.string.cmd_led1_label), getString(R.string.cmd_led1_desc), "Led1", "l1", true, false));
        commandList.add(new CommandItem("💡", getString(R.string.cmd_led2_label), getString(R.string.cmd_led2_desc), "Led2", "l2", true, false));
        commandList.add(new CommandItem("💧", getString(R.string.cmd_water_label), getString(R.string.cmd_water_desc), "Water", "water", true, false));

        commandList.add(CommandItem.createHeader(getString(R.string.header_additional_commands), "header_additional"));
        commandList.add(new CommandItem("💨", getString(R.string.cmd_fan_label), getString(R.string.cmd_fan_desc), "Fan", "fan", true, false));
        commandList.add(new CommandItem("🌡️", getString(R.string.cmd_temp_label), getString(R.string.cmd_temp_desc), "Temp", "temp", false, false));

        for (int i = 0; i < commandList.size(); i++) {
            commandList.get(i).setOriginalOrder(i);
        }

        reorderCommandList();

        commandAdapter = new CommandAdapter(commandList, item -> {
            if (item.isLoading() || item.isDisabled()) return;

            long now = SystemClock.elapsedRealtime();
            Long lastTap = lastCommandSentAtByKey.get(item.getCommandKey());
            if (lastTap != null && (now - lastTap) < COMMAND_DEBOUNCE_MS) {
                return; // ignore accidental double-tap
            }
            lastCommandSentAtByKey.put(item.getCommandKey(), now);

            int position = commandList.indexOf(item);

            if (item.getCommandKey().equals("sensors") && item.isAlert()) {
                setSensorAlertActive(false);
            }

            if (item.getCommandKey().equals("rtc")) {
                showRtcDialog(item);
            } else if (item.getCommandKey().startsWith("alarm") && !item.getCommandKey().equals("alarms")) {
                CommandItem alarmsCommand = findCommandByKey("alarms");
                if (alarmsCommand == null || !alarmsCommand.getCurrentState()) {
                    Toast.makeText(this, R.string.msg_alarms_first, Toast.LENGTH_SHORT).show();
                    return;
                }
                showAlarmDialog(item);
            } else if (item.isToggleable()) {
                boolean newState = !item.getCurrentState();
                String cmd = item.getCommandBase() + (newState ? " on" : " off");
                sendCommand(cmd, item, position);
            } else {
                sendCommand(item.getCommandBase(), item, position);
            }
        });

        commandAdapter.setOnLongClickListener((item, position) -> {
            showCommandOptionsDialog(item, position);
        });

        GridLayoutManager gridLayoutManager = new GridLayoutManager(this, 6);
        gridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position < 0 || position >= commandList.size()) return 2;
                CommandItem item = commandList.get(position);
                if (item.isHeader()) return 6; // section header: full row alone
                String key = item.getCommandKey();
                if (key == null) return 2;
                switch (key) {
                    case "alarms":
                        return 6; // full row alone
                    case "fan":
                    case "temp":
                        return 3; // two per row
                    case "status":
                    case "sensors":
                    case "rtc":
                    case "alarm1":
                    case "alarm2":
                    case "alarm3":
                    case "l1":
                    case "l2":
                    case "water":
                        return 2; // three per row
                    default:
                        return 2; // custom/user-added commands: three per row
                }
            }
        });
        commandsRecyclerView.setLayoutManager(gridLayoutManager);
        commandsRecyclerView.setAdapter(commandAdapter);

        messageAdapter = new MessageAdapter(messageList);
        messagesRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        messagesRecyclerView.setAdapter(messageAdapter);
    }


    /**
     * Keeps enabled commands in their normal order and sinks disabled ones to the bottom of the
     * list, so a disabled button doesn't just sit greyed-out in place — it moves out of the way,
     * and moves back to its original spot the moment it's re-enabled.
     */
    private void reorderCommandList() {
        Collections.sort(commandList, (a, b) -> {
            if (a.isDisabled() != b.isDisabled()) {
                return a.isDisabled() ? 1 : -1;
            }
            return Integer.compare(a.getOriginalOrder(), b.getOriginalOrder());
        });
    }

    /** Gives a newly created custom command an order value after every existing command. */
    private int nextOriginalOrder() {
        int max = -1;
        for (CommandItem item : commandList) {
            max = Math.max(max, item.getOriginalOrder());
        }
        return max + 1;
    }

    private CommandItem findCommandByKey(String key) {
        for (CommandItem item : commandList) {
            if (item.getCommandKey().equals(key)) {
                return item;
            }
        }
        return null;
    }

    private void showCommandOptionsDialog(CommandItem item, int position) {
        List<CharSequence> optionsList = new ArrayList<>();

        if (!item.isDisabled()) {
            optionsList.add("Disable");
        } else {
            optionsList.add("Enable");
        }

        if (item.getOriginalOrder() >= DEFAULT_COMMAND_COUNT) {
            optionsList.add("Edit");
            optionsList.add("Copy");
            optionsList.add("Delete");
        }

        CharSequence[] options = optionsList.toArray(new CharSequence[0]);

        new AlertDialog.Builder(this)
                .setTitle(item.getLabel())
                .setItems(options, (d, which) -> {
                    String selectedOption = (String) options[which];

                    if (selectedOption.equals("Disable")) {
                        item.setDisabled(true);
                        saveDisabledCommands();
                        reorderCommandList();
                        commandAdapter.notifyDataSetChanged();
                        Toast.makeText(this, getString(R.string.msg_command_disabled, item.getLabel()), Toast.LENGTH_SHORT).show();
                    } else if (selectedOption.equals("Enable")) {
                        item.setDisabled(false);
                        saveDisabledCommands();
                        reorderCommandList();
                        commandAdapter.notifyDataSetChanged();
                        Toast.makeText(this, getString(R.string.msg_command_enabled, item.getLabel()), Toast.LENGTH_SHORT).show();
                    } else if (selectedOption.equals("Edit")) {
                        showEditCommandDialog(item, commandList.indexOf(item));
                    } else if (selectedOption.equals("Copy")) {
                        CommandItem duplicate = new CommandItem(
                                item.getIcon(),
                                item.getLabel() + " Copy",
                                item.getDescription(),
                                item.getCommand(),
                                item.getCommandKey() + "_copy",
                                item.isToggleable(),
                                false
                        );
                        duplicate.setOriginalOrder(nextOriginalOrder());
                        commandList.add(duplicate);
                        reorderCommandList();
                        commandAdapter.notifyDataSetChanged();
                        saveCommandStates();
                    } else if (selectedOption.equals("Delete")) {
                        int currentIndex = commandList.indexOf(item);
                        if (currentIndex >= 0) {
                            commandList.remove(currentIndex);
                            commandAdapter.notifyItemRemoved(currentIndex);
                            saveCommandStates();
                        }
                    }
                })
                .show();
    }

    private void showEditCommandDialog(CommandItem item, int position) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_command, null);
        EditText iconInput = view.findViewById(R.id.iconInput);
        EditText labelInput = view.findViewById(R.id.labelInput);
        EditText descInput = view.findViewById(R.id.descInput);
        EditText commandInput = view.findViewById(R.id.commandInput);
        EditText keyInput = view.findViewById(R.id.keyInput);
        Switch toggleSwitch = view.findViewById(R.id.toggleSwitch);

        iconInput.setText(item.getOriginalIcon());
        labelInput.setText(item.getLabel());
        descInput.setText(item.getDescription());
        commandInput.setText(item.getCommand());
        keyInput.setText(item.getCommandKey());
        toggleSwitch.setChecked(item.isToggleable());

        new AlertDialog.Builder(this)
                .setTitle(R.string.edit_command_title)
                .setView(view)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    String icon = iconInput.getText().toString().trim();
                    String label = labelInput.getText().toString().trim();
                    String desc = descInput.getText().toString().trim();
                    String command = commandInput.getText().toString().trim();
                    String key = keyInput.getText().toString().trim();

                    if (label.isEmpty() || command.isEmpty()) {
                        Toast.makeText(this, R.string.msg_label_command_required, Toast.LENGTH_SHORT).show();
                        return;
                    }

                    item.setIcon(icon.isEmpty() ? "⚙️" : icon);
                    item.setLabel(label);
                    item.setDescription(desc);
                    item.setCommand(command);
                    if (!key.isEmpty()) item.setCommandKey(key);

                    commandAdapter.notifyItemChanged(position);
                    saveCommandStates();
                    Toast.makeText(this, R.string.msg_command_updated, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showAlarmDialog(CommandItem item) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_alarm, null);
        TimePicker timePicker = view.findViewById(R.id.timePicker);
        EditText durationInput = view.findViewById(R.id.durationInput);
        Button btnPlus = view.findViewById(R.id.btnPlus);
        Button btnMinus = view.findViewById(R.id.btnMinus);

        timePicker.setIs24HourView(true);
        durationInput.setText("10");

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable updater = new Runnable() {
            @Override
            public void run() {
                int current = Integer.parseInt(durationInput.getText().toString().isEmpty() ? "0" : durationInput.getText().toString());
                if (btnPlus.isPressed()) {
                    durationInput.setText(String.valueOf(current + 1));
                    handler.postDelayed(this, 100);
                } else if (btnMinus.isPressed() && current > 0) {
                    durationInput.setText(String.valueOf(current - 1));
                    handler.postDelayed(this, 100);
                }
            }
        };

        btnPlus.setOnClickListener(v -> {
            int val = Integer.parseInt(durationInput.getText().toString());
            durationInput.setText(String.valueOf(val + 1));
        });

        btnPlus.setOnLongClickListener(v -> {
            handler.post(updater);
            return true;
        });

        btnMinus.setOnClickListener(v -> {
            int val = Integer.parseInt(durationInput.getText().toString());
            if (val > 0) durationInput.setText(String.valueOf(val - 1));
        });

        btnMinus.setOnLongClickListener(v -> {
            handler.post(updater);
            return true;
        });

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.alarm_title_format, item.getLabel()))
                .setView(view)
                .setPositiveButton(R.string.btn_send, (d, w) -> {
                    int hour = getPickerHour(timePicker);
                    int minute = getPickerMinute(timePicker);

                    String time = String.format(Locale.getDefault(), "%02d:%02d", hour, minute);
                    String duration = durationInput.getText().toString().trim();

                    if (duration.isEmpty()) duration = "0";

                    String cmd = item.getCommandBase() + " " + time + "," + duration;
                    sendCommand(cmd, item, commandList.indexOf(item));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static final String[] JALALI_MONTH_NAMES = {
            "فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور",
            "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند"
    };

    private void showRtcDialog(CommandItem item) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_rtc, null);
        DatePicker datePicker = view.findViewById(R.id.rtcDatePicker);
        TimePicker timePicker = view.findViewById(R.id.rtcTimePicker);
        Button btnUseCurrentTime = view.findViewById(R.id.btnUseCurrentTime);
        Button calendarGregorianButton = view.findViewById(R.id.calendarGregorianButton);
        Button calendarJalaliButton = view.findViewById(R.id.calendarJalaliButton);
        View jalaliPickerContainer = view.findViewById(R.id.jalaliPickerContainer);
        NumberPicker jalaliDayPicker = view.findViewById(R.id.jalaliDayPicker);
        NumberPicker jalaliMonthPicker = view.findViewById(R.id.jalaliMonthPicker);
        NumberPicker jalaliYearPicker = view.findViewById(R.id.jalaliYearPicker);

        timePicker.setIs24HourView(true);

        Calendar now = Calendar.getInstance();
        datePicker.init(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH), null);
        setPickerTime(timePicker, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE));

        // Jalali picker setup
        jalaliMonthPicker.setMinValue(1);
        jalaliMonthPicker.setMaxValue(12);
        jalaliMonthPicker.setDisplayedValues(JALALI_MONTH_NAMES);
        jalaliDayPicker.setMinValue(1);
        jalaliDayPicker.setMaxValue(31);
        int[] nowJalali = gregorianToJalali(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH));
        jalaliYearPicker.setMinValue(nowJalali[0] - 5);
        jalaliYearPicker.setMaxValue(nowJalali[0] + 5);
        jalaliYearPicker.setValue(nowJalali[0]);
        jalaliMonthPicker.setValue(nowJalali[1]);
        jalaliDayPicker.setValue(nowJalali[2]);

        // Default to whichever calendar matches the app's current language
        boolean[] jalaliMode = {false};
        Runnable applyCalendarModeUi = () -> {
            datePicker.setVisibility(jalaliMode[0] ? View.GONE : View.VISIBLE);
            jalaliPickerContainer.setVisibility(jalaliMode[0] ? View.VISIBLE : View.GONE);
            tintSimButton(calendarGregorianButton, !jalaliMode[0]);
            tintSimButton(calendarJalaliButton, jalaliMode[0]);
        };
        applyCalendarModeUi.run();

        calendarGregorianButton.setOnClickListener(v -> {
            jalaliMode[0] = false;
            applyCalendarModeUi.run();
        });
        calendarJalaliButton.setOnClickListener(v -> {
            jalaliMode[0] = true;
            applyCalendarModeUi.run();
        });

        btnUseCurrentTime.setOnClickListener(v -> {
            Calendar current = Calendar.getInstance();
            datePicker.updateDate(current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH));
            setPickerTime(timePicker, current.get(Calendar.HOUR_OF_DAY), current.get(Calendar.MINUTE));
            int[] curJalali = gregorianToJalali(current.get(Calendar.YEAR), current.get(Calendar.MONTH) + 1, current.get(Calendar.DAY_OF_MONTH));
            jalaliYearPicker.setValue(curJalali[0]);
            jalaliMonthPicker.setValue(curJalali[1]);
            jalaliDayPicker.setValue(curJalali[2]);
        });

        new AlertDialog.Builder(this)
                .setTitle(R.string.rtc_title)
                .setView(view)
                .setPositiveButton(R.string.btn_send, (d, w) -> {
                    int year, month, day;
                    if (jalaliMode[0]) {
                        int[] g = jalaliToGregorian(jalaliYearPicker.getValue(), jalaliMonthPicker.getValue(), jalaliDayPicker.getValue());
                        year = g[0];
                        month = g[1];
                        day = g[2];
                    } else {
                        year = datePicker.getYear();
                        month = datePicker.getMonth() + 1; // DatePicker months are 0-indexed
                        day = datePicker.getDayOfMonth();
                    }
                    int hour = getPickerHour(timePicker);
                    int minute = getPickerMinute(timePicker);

                    // The board always expects the Gregorian date regardless of which calendar
                    // the user picked from -- only the *input UI* is Jalali, the wire format stays fixed.
                    String cmd = String.format(Locale.US, "Rtc, %d, %02d, %02d, %02d, %02d",
                            year, month, day, hour, minute);
                    sendCommand(cmd, item, commandList.indexOf(item));
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    /** Converts a Gregorian date to the Jalali (Solar Hijri / Shamsi) calendar: returns {year, month, day}. */
    private int[] gregorianToJalali(int gy, int gm, int gd) {
        int[] gDaysInMonth = {0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334};
        int gy2 = (gm > 2) ? (gy + 1) : gy;
        int days = 355666 + (365 * gy) + ((gy2 + 3) / 4) - ((gy2 + 99) / 100) + ((gy2 + 399) / 400) + gd + gDaysInMonth[gm - 1];
        int jy = -1595 + (33 * (days / 12053));
        days %= 12053;
        jy += 4 * (days / 1461);
        days %= 1461;
        if (days > 365) {
            jy += (days - 1) / 365;
            days = (days - 1) % 365;
        }
        int jm = (days < 186) ? 1 + (days / 31) : 7 + ((days - 186) / 30);
        int jd = 1 + ((days < 186) ? (days % 31) : ((days - 186) % 30));
        return new int[]{jy, jm, jd};
    }

    /** Converts a Jalali (Solar Hijri / Shamsi) date back to Gregorian: returns {year, month, day}. */
    private int[] jalaliToGregorian(int jy, int jm, int jd) {
        jy += 1595;
        int days = -355668 + (365 * jy) + ((jy / 33) * 8) + (((jy % 33) + 3) / 4) + jd
                + ((jm < 7) ? (jm - 1) * 31 : ((jm - 7) * 30) + 186);
        int gy = 400 * (days / 146097);
        days %= 146097;
        if (days > 36524) {
            days--;
            gy += 100 * (days / 36524);
            days %= 36524;
            if (days >= 365) days++;
        }
        gy += 4 * (days / 1461);
        days %= 1461;
        if (days > 365) {
            gy += (days - 1) / 365;
            days = (days - 1) % 365;
        }
        int gd = days + 1;
        boolean leap = (gy % 4 == 0 && gy % 100 != 0) || (gy % 400 == 0);
        int[] salA = {0, 31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        int gm = 0;
        for (gm = 1; gm <= 12; gm++) {
            if (gd <= salA[gm]) break;
            gd -= salA[gm];
        }
        return new int[]{gy, gm, gd};
    }

    private void setPickerTime(TimePicker timePicker, int hour, int minute) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            timePicker.setHour(hour);
            timePicker.setMinute(minute);
        } else {
            timePicker.setCurrentHour(hour);
            timePicker.setCurrentMinute(minute);
        }
    }

    private int getPickerHour(TimePicker timePicker) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? timePicker.getHour() : timePicker.getCurrentHour();
    }

    private int getPickerMinute(TimePicker timePicker) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? timePicker.getMinute() : timePicker.getCurrentMinute();
    }

    private void sendCommand(String cmdText, CommandItem item, int position) {
        String phone = phoneNumberInput.getText().toString().trim();
        if (phone.isEmpty()) {
            Toast.makeText(this, R.string.msg_configure_phone_first, Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            MessageItem sentMessage = addMessageToList("SENT", cmdText, MessageItem.STATUS_SENDING);

            int requestCode = smsRequestCodeCounter++;
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;

            Intent sentIntent = new Intent(ACTION_SMS_SENT).setPackage(getPackageName());
            sentIntent.putExtra("message_id", sentMessage.getId());
            PendingIntent sentPI = PendingIntent.getBroadcast(this, requestCode, sentIntent, piFlags);

            Intent deliveredIntent = new Intent(ACTION_SMS_DELIVERED).setPackage(getPackageName());
            deliveredIntent.putExtra("message_id", sentMessage.getId());
            PendingIntent deliveredPI = PendingIntent.getBroadcast(this, requestCode + 1_000_000, deliveredIntent, piFlags);

            getPreferredSmsManager().sendTextMessage(phone, null, cmdText, sentPI, deliveredPI);
            incrementSmsCounter();

            if (position >= 0 && position < commandList.size()) {
                item.setLoading(true);
                commandAdapter.notifyItemChanged(position);
                pendingCommand = item;
            }

            int timeout = prefs.getInt("timeout", 30) * 1000;
            timeoutHandler.postDelayed(() -> {
                if (item != null && item.isLoading()) {
                    item.setLoading(false);
                    if (position >= 0 && position < commandList.size()) {
                        commandAdapter.notifyItemChanged(position);
                    }
                    addMessageToList("RECEIVED", "No response received");
                    failedAttempts++;
                    updateStatusUI(phone);
                }
            }, timeout);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.msg_sms_error, e.getMessage()), Toast.LENGTH_SHORT).show();
            failedAttempts++;
        }
    }

    private void handleDeviceResponse(String response, long smsTimestampMillis) {
        lastResponseTime = System.currentTimeMillis();
        failedAttempts = 0;

        checkForSensorAlerts(response);

        if (prefs.getBoolean("vibrate", true)) {
            vibrate();
        }

        if (prefs.getBoolean("sound", false)) {
            playNotificationSound();
        }

        addMessageToList("RECEIVED", response);
        timeoutHandler.removeCallbacksAndMessages(null);
        updateStatusUI(phoneNumberInput.getText().toString().trim());

        if (pendingCommand != null) {
            pendingCommand.setLoading(false);
            pendingCommand = null;
        }

        parseAndUpdateDeviceStatus(response, smsTimestampMillis);
        checkTemperatureAutomation(response);
        commandAdapter.notifyDataSetChanged();
        updateStatusDisplay();
    }

    /**
     * Optional automation: if enabled in Settings, automatically turns the fan on when the
     * reported temperature rises above the configured threshold, and off again once it drops
     * a bit below it (a small hysteresis gap prevents rapid on/off flapping right at the line).
     */
    private void checkTemperatureAutomation(String response) {
        if (!prefs.getBoolean(PREF_AUTOMATION_ENABLED, false)) return;

        Float temperature = parseTemperatureFromResponse(response);
        if (temperature == null) return;

        float threshold = prefs.getFloat(PREF_AUTOMATION_THRESHOLD, 30f);
        CommandItem fan = findCommandByKey("fan");
        if (fan == null || fan.isDisabled() || !fan.isToggleable() || fan.isLoading()) return;

        boolean fanIsOn = fan.getCurrentState();
        boolean shouldTurnOn = temperature >= threshold;
        boolean shouldTurnOff = temperature <= (threshold - AUTOMATION_HYSTERESIS_C);

        if (shouldTurnOn && !fanIsOn) {
            int position = commandList.indexOf(fan);
            sendCommand(fan.getCommandBase() + " on", fan, position);
        } else if (shouldTurnOff && fanIsOn) {
            int position = commandList.indexOf(fan);
            sendCommand(fan.getCommandBase() + " off", fan, position);
        }
    }

    /** Extracts a numeric temperature value from a device response, e.g. "Temp: 28.5" or "Temperature 28C". */
    private Float parseTemperatureFromResponse(String response) {
        Matcher m = Pattern.compile("(?i)temp\\w*[:\\s]+(-?\\d+(?:\\.\\d+)?)").matcher(response);
        if (m.find()) {
            try {
                return Float.parseFloat(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private void checkForSensorAlerts(String response) {
        String resLower = response.toLowerCase();

        if (resLower.contains("door sensor enabled") || resLower.contains("door sensor")) {
            showSensorAlert("🚪 Door Sensor", "Door sensor is active");
        }

        if (resLower.contains("pir motion detected")) {
            String motionType = resLower.contains("long motion") ? "Long motion detected" :
                    (resLower.contains("double trigger") ? "Double trigger - Alert!" : "Motion detected");
            showSensorAlert("🏃 PIR Motion Sensor", motionType);
            turnOnScreenAndAlert();
            setSensorAlertActive(true);
        }

        if (resLower.contains("laser detects") || resLower.contains("laser detected")) {
            showSensorAlert("🔴 Laser Sensor", "Laser activated - Alert!");
            turnOnScreenAndAlert();
        }
    }

    /** Marks (or clears) the Sensors card's PIR motion alert state, persisting it so it survives the app being closed and reopened. */
    private void setSensorAlertActive(boolean active) {
        prefs.edit().putBoolean(PREF_SENSOR_ALERT_ACTIVE, active).apply();
        CommandItem sensors = findCommandByKey("sensors");
        if (sensors != null) {
            sensors.setAlert(active);
            if (active && sensors.isToggleable()) sensors.setCurrentState(true);
            if (commandAdapter != null) commandAdapter.notifyDataSetChanged();
        }
    }

    /** Applies whatever alert state is currently persisted -- covers the case where a PIR alert arrived while the app was fully closed (see SmsAlertReceiver). */
    private void applySensorAlertState() {
        boolean active = prefs.getBoolean(PREF_SENSOR_ALERT_ACTIVE, false);
        CommandItem sensors = findCommandByKey("sensors");
        if (sensors != null && sensors.isAlert() != active) {
            sensors.setAlert(active);
            if (active && sensors.isToggleable()) sensors.setCurrentState(true);
            if (commandAdapter != null) commandAdapter.notifyDataSetChanged();
        }
    }

    private void showSensorAlert(String title, String message) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setVibrate(new long[]{0, 500, 200, 500})
                .setCategory(NotificationCompat.CATEGORY_ALARM);

        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(this);
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notificationManager.notify((int) System.currentTimeMillis(), builder.build());
        }
    }

    private void turnOnScreenAndAlert() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON |
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);

        Vibrator vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 500, 200, 500, 200, 500}, -1));
            } else {
                vibrator.vibrate(new long[]{0, 500, 200, 500, 200, 500}, -1);
            }
        }

        try {
            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) {
                alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            }
            Ringtone ringtone = RingtoneManager.getRingtone(getApplicationContext(), alarmUri);
            ringtone.play();

            new Handler(Looper.getMainLooper()).postDelayed(ringtone::stop, 3000);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void parseAndUpdateDeviceStatus(String response, long smsTimestampMillis) {
        try {
            String responseLower = response.toLowerCase();

            // Always attempt this: board time and device-state parsing should run on every
            // response (Status, RTC confirmation, toggle replies, etc.), not just ones that
            // happen to contain specific keywords -- a plain "Status" reply may not match the
            // same keyword shape as a Sensors/Alarms toggle reply, but still carries the board
            // time and device states we want to pick up.
            parseStatusResponse(response, smsTimestampMillis);

            if (responseLower.contains("rtc set ok")) {
                parseRtcSetResponse(response, smsTimestampMillis);
            }

            if (responseLower.contains("turned on") || responseLower.contains("turned off")) {
                parseDeviceToggleResponse(response);
            }

            if (responseLower.contains("alarm") && (responseLower.contains("set") || responseLower.contains("is on") || responseLower.contains("is off"))) {
                parseAlarmResponse(response);
            }

            if (responseLower.contains("door sensor enabled")) {
                updateCommandState("sensors", "ON");
            } else if (responseLower.contains("door sensor disabled")) {
                updateCommandState("sensors", "OFF");
            }

            if (responseLower.contains("alarms enabled") || (responseLower.contains("alarms") && responseLower.contains("turned on"))) {
                updateCommandState("alarms", "ON");
            } else if (responseLower.contains("alarms disabled") || (responseLower.contains("alarms") && responseLower.contains("turned off"))) {
                updateCommandState("alarms", "OFF");
            }

            saveCommandStates();
            commandAdapter.notifyDataSetChanged();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void parseRtcSetResponse(String response, long smsTimestampMillis) {
        String[] lines = response.split("\n");
        if (lines.length > 1) {
            String boardTime = lines[1].trim();
            if (!boardTime.isEmpty()) {
                runOnUiThread(() -> setBoardTimeFromResponse(boardTime, smsTimestampMillis));
            }
        }
        runOnUiThread(() -> Toast.makeText(this, R.string.msg_rtc_success, Toast.LENGTH_SHORT).show());
    }

    private void parseStatusResponse(String response, long smsTimestampMillis) {
        String[] lines = response.split("\n");

        lastStatusResponseElapsedMs = smsTimestampMillis;
        prefs.edit().putLong("last_status_response_millis", lastStatusResponseElapsedMs).apply();
        runOnUiThread(this::refreshConnectionStatus);

        String rawBoardTime = null;
        for (String candidate : lines) {
            candidate = candidate.trim();
            if (parseBoardTimeString(candidate) != null) {
                rawBoardTime = candidate;
                break;
            }
        }
        if (rawBoardTime != null) {
            String finalRawBoardTime = rawBoardTime;
            runOnUiThread(() -> setBoardTimeFromResponse(finalRawBoardTime, smsTimestampMillis));
        }
        // If no line matched the expected "HH:mm <weekday> dd/MM/yy" format, we deliberately
        // leave the existing Board Time display untouched rather than showing an unrelated
        // line from the response as if it were a timestamp.

        for (String line : lines) {
            line = line.trim();

            if (line.contains(":")) {
                String[] parts = line.split(":");
                if (parts.length >= 2) {
                    String deviceName = parts[0].trim().replace(">", "");
                    String statusPart = parts[1].trim();
                    String[] statusTokens = statusPart.split(" ");
                    String status = statusTokens[0];

                    updateCommandState(deviceName, status);

                    Pattern timePattern = Pattern.compile("A(\\d{2}:\\d{2})");
                    Pattern durationPattern = Pattern.compile("D(\\d+)");

                    Matcher timeMatcher = timePattern.matcher(line);
                    Matcher durationMatcher = durationPattern.matcher(line);

                    if (timeMatcher.find() && durationMatcher.find()) {
                        String time = timeMatcher.group(1);
                        String duration = durationMatcher.group(1);
                        String key = normalizeDeviceKey(deviceName.toLowerCase());
                        alarmInfo.put(key, "at " + time + " for " + duration + "min");
                        updateCommandDescription(deviceName, "⏰ " + time + " • " + duration + "min");
                    }
                }
            }
        }
    }

    private void parseDeviceToggleResponse(String response) {
        String responseLower = response.toLowerCase();
        Pattern pattern = Pattern.compile("(led\\d+|water|fan)\\s+turned\\s+(on|off)", Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(responseLower);

        if (matcher.find()) {
            String device = matcher.group(1);
            String state = matcher.group(2);
            updateCommandState(device, state);
            updateCommandDescription(device, (state.equalsIgnoreCase("on") ? "Turned ON" : "Turned OFF") + " via SMS");
        }
    }

    private void parseAlarmResponse(String response) {
        String responseLower = response.toLowerCase();
        Pattern setPattern = Pattern.compile("alarm\\s+(water\\d+|led\\d+)\\s+set\\s+(\\d{2}:\\d{2}),\\s+dur\\s+(\\d+)\\s+mins", Pattern.CASE_INSENSITIVE);
        Matcher setMatcher = setPattern.matcher(responseLower);

        if (setMatcher.find()) {
            String device = setMatcher.group(1);
            String time = setMatcher.group(2);
            String duration = setMatcher.group(3);
            String commandKey = mapAlarmToCommand(device);
            if (commandKey != null) {
                alarmInfo.put(commandKey, "at " + time + " for " + duration + "min");
                updateCommandDescription(commandKey, "⏰ " + time + " • " + duration + "min");
            }
        }

        Pattern activeMatcherPattern = Pattern.compile("(water|led\\d+)\\s+is\\s+(on|off)", Pattern.CASE_INSENSITIVE);
        Matcher activeMatcher = activeMatcherPattern.matcher(responseLower);

        if (activeMatcher.find()) {
            String device = activeMatcher.group(1);
            String state = activeMatcher.group(2);
            updateCommandState(device, state);
            Pattern datePattern = Pattern.compile("(\\d{2}/\\d{2}/\\d{4})\\s+(\\w+)\\s+(\\d{2}:\\d{2})");
            Matcher dateMatcher = datePattern.matcher(response);
            if (dateMatcher.find()) {
                updateCommandDescription(device, (state.equalsIgnoreCase("on") ? "🟢 ON at " : "🔴 OFF at ") + dateMatcher.group(3));
            }
        }
    }

    private String mapAlarmToCommand(String alarmDevice) {
        String lower = alarmDevice.toLowerCase();
        if (lower.contains("water")) return "l1";
        if (lower.contains("led2")) return "l2";
        if (lower.contains("led3")) return "l3";
        return null;
    }

    /** Normalizes the board's various device abbreviations (e.g. "Wa", "L1", "led1") to the canonical commandKey used throughout the app. */
    private String normalizeDeviceKey(String rawKey) {
        switch (rawKey) {
            case "wa":
            case "water":
                return "water";
            case "l1":
            case "led1":
                return "l1";
            case "l2":
            case "led2":
                return "l2";
            case "l3":
            case "led3":
                return "l3";
            default:
                return rawKey;
        }
    }

    private void updateCommandState(String deviceName, String status) {
        boolean isOn = status.equalsIgnoreCase("ON");
        String deviceKey = normalizeDeviceKey(deviceName.toLowerCase());
        deviceStates.put(deviceKey, isOn);

        for (CommandItem item : commandList) {
            String itemKey = item.getCommandKey().toLowerCase();
            if (itemKey.equals(deviceKey)) {
                if (item.isToggleable()) item.setCurrentState(isOn);
                break;
            }
        }
    }

    private void updateCommandDescription(String deviceName, String description) {
        String deviceKey = deviceName.toLowerCase();
        for (CommandItem item : commandList) {
            if (item.getCommandKey().toLowerCase().contains(deviceKey)) {
                item.setDescription(description);
                break;
            }
        }
    }

    private void saveCommandStates() {
        Map<String, Boolean> states = new HashMap<>();
        for (CommandItem item : commandList) {
            if (item.isToggleable()) states.put(item.getCommandKey(), item.getCurrentState());
        }
        prefs.edit().putString("command_states", new Gson().toJson(states)).apply();
    }

    private void loadCommandStates() {
        String json = prefs.getString("command_states", null);
        if (json != null) {
            Type type = new TypeToken<HashMap<String, Boolean>>() {}.getType();
            Map<String, Boolean> states = new Gson().fromJson(json, type);
            if (states != null) {
                for (CommandItem item : commandList) {
                    if (states.containsKey(item.getCommandKey())) {
                        item.setCurrentState(states.get(item.getCommandKey()));
                        deviceStates.put(item.getCommandKey(), states.get(item.getCommandKey()));
                    }
                }
            }
        }
    }

    private void saveDisabledCommands() {
        List<String> disabledKeys = new ArrayList<>();
        for (CommandItem item : commandList) {
            if (item.isDisabled()) disabledKeys.add(item.getCommandKey());
        }
        prefs.edit().putString("disabled_commands", new Gson().toJson(disabledKeys)).apply();
    }

    private void loadDisabledCommands() {
        String json = prefs.getString("disabled_commands", null);
        if (json != null) {
            Type type = new TypeToken<ArrayList<String>>() {}.getType();
            List<String> disabledKeys = new Gson().fromJson(json, type);
            if (disabledKeys != null) {
                for (CommandItem item : commandList) {
                    if (disabledKeys.contains(item.getCommandKey())) item.setDisabled(true);
                }
            }
        }
    }

    private void vibrate() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED) {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(100);
                }
            }
        }
    }

    private Ringtone activeAlertRingtone;

    private void playNotificationSound() {
        try {
            Uri notificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            Ringtone ringtone = RingtoneManager.getRingtone(getApplicationContext(), notificationUri);
            if (ringtone == null) return;

            activeAlertRingtone = ringtone;
            long durationMs = 4000; // ~4 seconds, per request (was a single short chime before)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone.setLooping(true);
                ringtone.play();
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    if (ringtone.isPlaying()) ringtone.stop();
                }, durationMs);
            } else {
                // Ringtone#setLooping doesn't exist before API 28 -- re-trigger play()
                // repeatedly for the same total duration as a simple fallback.
                Handler handler = new Handler(Looper.getMainLooper());
                long start = System.currentTimeMillis();
                Runnable replay = new Runnable() {
                    @Override
                    public void run() {
                        if (System.currentTimeMillis() - start >= durationMs) return;
                        if (!ringtone.isPlaying()) ringtone.play();
                        handler.postDelayed(this, 700);
                    }
                };
                ringtone.play();
                handler.postDelayed(replay, 700);
            }
        } catch (Exception ignored) {
        }
    }

    private MessageItem addMessageToList(String type, String content) {
        return addMessageToList(type, content, MessageItem.STATUS_NONE);
    }

    private MessageItem addMessageToList(String type, String content, String deliveryStatus) {
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        MessageItem newItem = new MessageItem(type, content, time, deliveryStatus);
        messageList.add(0, newItem);
        if (messageList.size() > 100) messageList.remove(messageList.size() - 1);
        messageAdapter.notifyItemInserted(0);
        messagesRecyclerView.scrollToPosition(0);
        saveChatHistory();
        return newItem;
    }

    private void updateMessageDeliveryStatus(long messageId, String status) {
        if (messageId == -1) return;
        for (int i = 0; i < messageList.size(); i++) {
            MessageItem m = messageList.get(i);
            if (m.getId() == messageId) {
                // Don't let a late "sent" broadcast downgrade a message that's already
                // confirmed delivered.
                if (MessageItem.STATUS_SENT.equals(status) && MessageItem.STATUS_DELIVERED.equals(m.getDeliveryStatus())) {
                    return;
                }
                m.setDeliveryStatus(status);
                int index = i;
                runOnUiThread(() -> {
                    if (messageAdapter != null) messageAdapter.notifyItemChanged(index);
                });
                saveChatHistory();
                return;
            }
        }
    }

    private void saveChatHistory() {
        prefs.edit().putString("chat_history", new Gson().toJson(messageList)).apply();
    }

    private void loadChatHistory() {
        String json = prefs.getString("chat_history", null);
        if (json != null) {
            Type type = new TypeToken<ArrayList<MessageItem>>() {}.getType();
            List<MessageItem> saved = new Gson().fromJson(json, type);
            if (saved != null) messageList.addAll(saved);
        }
    }

    private void checkPermissions() {
        List<String> permissions = new ArrayList<>(Arrays.asList(
                Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS,
                Manifest.permission.VIBRATE, Manifest.permission.READ_PHONE_STATE));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        List<String> listPermissionsNeeded = new ArrayList<>();
        for (String p : permissions) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) listPermissionsNeeded.add(p);
        }
        if (!listPermissionsNeeded.isEmpty()) ActivityCompat.requestPermissions(this, listPermissionsNeeded.toArray(new String[0]), PERMISSION_REQUEST_CODE);
    }

    /** Read by SmsAlertReceiver (manifest-registered) to avoid double-notifying when the app is already open. */
    public static volatile boolean isAppInForeground = false;

    @Override
    protected void onResume() {
        super.onResume();
        isAppInForeground = true;
        liveClockHandler.post(liveClockRunnable);
        if (autoRefreshEnabled) {
            startAutoRefresh();
            scheduleBackgroundRefresh();
        }
        applySensorAlertState();
        updateStatusDisplay();
        showAppLockPromptIfNeeded();
    }

    @Override
    protected void onPause() {
        super.onPause();
        isAppInForeground = false;
        liveClockHandler.removeCallbacks(liveClockRunnable);
        stopAutoRefresh();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);

        // Safety net: persist whatever phone number is currently in the field, synchronously,
        // so it survives even if the app process is killed right after this returns (e.g. the
        // user swipes it away) and even if they never tapped the Save button.
        if (phoneNumberInput != null && prefs != null) {
            String currentNumber = phoneNumberInput.getText().toString().trim();
            boolean changed = !currentNumber.equals(prefs.getString("phoneNumber", ""));
            if (changed && (currentNumber.isEmpty() || isValidPhoneNumber(currentNumber))) {
                prefs.edit().putString("phoneNumber", currentNumber).commit();
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving the app entirely (not just a brief pause like a rotation) -- require
        // re-authentication next time it's opened, if app lock is enabled.
        unlockedThisSession = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(smsReceiver); } catch (Exception ignored) {}
        try { if (smsSentReceiver != null) unregisterReceiver(smsSentReceiver); } catch (Exception ignored) {}
        try { if (smsDeliveredReceiver != null) unregisterReceiver(smsDeliveredReceiver); } catch (Exception ignored) {}
        timeoutHandler.removeCallbacksAndMessages(null);
        stopAutoRefresh();
    }
}