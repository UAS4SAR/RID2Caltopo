
/*
 * Copyright (C) 2025 Ken Taylor
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 */

package org.ncssar.rid2caltopo.app;

import static android.content.Intent.FLAG_ACTIVITY_NEW_TASK;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTError;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.ForegroundServiceStartNotAllowedException;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import org.ncssar.rid2caltopo.R;
import org.ncssar.rid2caltopo.data.CaltopoClient;
import org.ncssar.rid2caltopo.data.CaltopoMap;
import org.ncssar.rid2caltopo.data.SimpleTimer;
import org.ncssar.rid2caltopo.data.WifiRidScanPrefs;
import org.opendroneid.android.bluetooth.BluetoothScanner;
import org.opendroneid.android.bluetooth.OpenDroneIdDataManager;
import org.opendroneid.android.bluetooth.WiFiScanner;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Locale;

/* This foreground Service required to receive Bluetooth and Wifi
   updates when the app is backgrounded/paused.
 */

public class ScanningService extends Service {
    private static final String TAG = "ScanningService";
    private static final String ACTION_STOP_SERVICE = "STOP_SERVICE";
    private static final String ACTION_REFRESH_WIFI_RID_SCANNING = "REFRESH_WIFI_RID_SCANNING";
    private static final String ACTION_REFRESH_BLUETOOTH_RID_TEST = "REFRESH_BLUETOOTH_RID_TEST";
    private static final String ACTION_DISPLAY_STATE = "DISPLAY_STATE";
    private static final String EXTRA_DISPLAY_ACTIVE = "display_active";
    private static final String EXTRA_EXTERNAL_DISPLAY_CONNECTED = "external_display_connected";
    private static final long INCIDENT_MAP_BACKGROUND_DISCONNECT_DELAY_MS = 5L * 60L * 1000L;
    private static final long INCIDENT_MAP_BACKGROUND_RECHECK_MS = 60L * 1000L;
    private static final long TRACKER_SILENCE_RECHECK_MS = 15L * 1000L;
    private static final String CHANNEL_ID = "OpenDroneIdScanner";
    private static final String CHANNEL_NAME = "OpenDroneId Scanner Service";
    private static final int NOTIFICATION_ID = 1;
    public static final SimpleTimer ScannerUptime = new SimpleTimer();;
    private BluetoothScanner btScanner;
    private WiFiScanner wiFiScanner;
    private boolean scanning = false;
    private boolean foregroundStarted = false;
    private boolean foregroundStartBlocked = false;
    /** Foreground service types last granted to startForeground (0 when not in the foreground). */
    private int foregroundTypes = 0;
    private final Handler lifecycleHandler = new Handler(Looper.getMainLooper());
    private boolean externalDisplayConnected = false;
    private final Runnable incidentMapBackgroundDisconnect = new Runnable() {
        @Override public void run() {
            if (externalDisplayConnected) return;
            boolean disconnected = CaltopoMap.DisconnectIncidentMapIfInactive("display inactive");
            CTDebug(TAG, disconnected
                    ? "Display remained inactive; incident map disconnected"
                    : "Display remained inactive; incident map retained because operational work is active");
            if (!disconnected && CaltopoMap.GetMapNode() != null) {
                lifecycleHandler.postDelayed(this, INCIDENT_MAP_BACKGROUND_RECHECK_MS);
            }
        }
    };
    private final Runnable trackerSilenceDisconnect = new Runnable() {
        @Override public void run() {
            boolean disconnected = CaltopoMap.DisconnectIncidentMapAfterTrackerSilenceIfInactive();
            if (disconnected) {
                CTWarn(TAG, "Tracker silent for 60 seconds; inactive incident map disconnected");
                return;
            }
            if (CaltopoMap.GetMapNode() != null) {
                lifecycleHandler.postDelayed(this, TRACKER_SILENCE_RECHECK_MS);
            }
        }
    };
    private static volatile boolean serviceRunning = false;
    /** The running service, for the swipe-away shutdown started from R2CActivity.onDestroy(). */
    private static volatile ScanningService RunningInstance;
    private static volatile TaskRemovalShutdown TaskRemoval = new TaskRemovalShutdown();
    private static Context AppContext = R2CApplication.getAppCtxt();
    private static OpenDroneIdDataManager DataManager = new OpenDroneIdDataManager(null);
    public static long GetStartTimeInMsec() {return ScannerUptime.getStartTimeInMsec();}
    public static boolean IsRunning() { return serviceRunning; }
    public static int GetRidIngestQueueDepth() {
        return (DataManager != null) ? DataManager.getRidIngestQueueDepth() : -1;
    }
    public static long GetDroppedRidIngestPacketCount() {
        return (DataManager != null) ? DataManager.getDroppedRidIngestPacketCount() : -1L;
    }
    public void startScanning() {
        if (scanning) {
            // A previous permission/radio failure can be retried without rebuilding service state.
            if (btScanner != null) btScanner.startScan();
            return;
        }
        scanning = true;
        if (null == AppContext) AppContext = R2CApplication.getAppCtxt();
        CTDebug(TAG, String.format(Locale.US, "startScanning(): ScanningService 0x%x", this.hashCode()));
        btScanner = new BluetoothScanner(AppContext, DataManager);
        btScanner.startScan();
        applyWifiRidScanningPreference();
    }

    private void applyWifiRidScanningPreference() {
        boolean enabled = WifiRidScanPrefs.isEnabled(AppContext);
        if (enabled && wiFiScanner == null) {
            CTDebug(TAG, "Wi-Fi RID scanning enabled; starting Beacon and NAN discovery.");
            wiFiScanner = new WiFiScanner(AppContext, DataManager);
            wiFiScanner.startScan();
        } else if (!enabled && wiFiScanner != null) {
            CTDebug(TAG, "Wi-Fi RID scanning disabled; stopping Beacon and NAN discovery.");
            wiFiScanner.stopScan();
            wiFiScanner = null;
        } else {
            CTDebug(TAG, "Wi-Fi RID scanning remains " + (enabled ? "enabled." : "disabled."));
        }
        refreshForegroundTypes();
    }

    /**
     * The location service type is held only while a scan that needs it is on. Toggling Wi-Fi
     * RID scanning (always from the visible app) re-promotes the service with the new types.
     */
    private void refreshForegroundTypes() {
        if (!foregroundStarted) return;
        int wanted = desiredForegroundTypes();
        if (wanted == foregroundTypes) return;
        CTDebug(TAG, "Foreground service types " + ServiceLifecyclePolicy.describeForegroundTypes(foregroundTypes)
                + " -> " + ServiceLifecyclePolicy.describeForegroundTypes(wanted));
        int previous = foregroundTypes;
        if (!startForegroundSafely(buildForegroundNotification())) {
            // The rejected call leaves the service in the foreground with its previous types.
            foregroundStarted = true;
            foregroundTypes = previous;
            CTWarn(TAG, "Foreground service types could not be changed; keeping the running service.");
        }
    }

    private int desiredForegroundTypes() {
        boolean fineLocation = ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        return ServiceLifecyclePolicy.scanningForegroundTypes(WifiRidScanPrefs.isEnabled(this), fineLocation);
    }

    private void applyBluetoothRidTestPreference() {
        if (btScanner != null) btScanner.stopScan();
        btScanner = new BluetoothScanner(AppContext, DataManager);
        btScanner.startScan();
    }

    public void stopScanning() {
        if (!scanning) {
            CTError(TAG, "stopScanning(): Ignoring request to stop when idle");
            return;
        }
        CTDebug(TAG, String.format(Locale.US, "stopScanning(): ScanningService 0x%x", this.hashCode()));
        if (wiFiScanner != null) {
            wiFiScanner.stopScan();
            wiFiScanner = null;
        }
        if (btScanner != null) {
            btScanner.stopScan();
            btScanner = null;
        }
        scanning = false;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ScannerUptime.restartTimer();
        CTDebug(TAG, String.format(Locale.US,
                "onCreate(): Starting ScanningService:0x%x in pid:%d",
                this.hashCode(), Process.myPid()));

        if (null == AppContext) AppContext = R2CApplication.getAppCtxt();
        if (null == AppContext || null == DataManager) {
            CTError(TAG, "onCreate() missing required app context - stopping service.");
            stopSelf();
            return;
        }

        CTDebug(TAG, String.format(Locale.US, "onCreate(): Context:0x%x DataManager:0x%x",
                AppContext.hashCode(), DataManager.hashCode()));

        NotificationChannel serviceChannel = new NotificationChannel(CHANNEL_ID,
                CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT);
        NotificationManager notManager = getSystemService(NotificationManager.class);
        if (notManager != null) {
            notManager.createNotificationChannel(serviceChannel);
        }

        if (startForegroundSafely(buildForegroundNotification())) {
            serviceRunning = true;
            RunningInstance = this;
            TaskRemoval = new TaskRemovalShutdown();
            org.ncssar.rid2caltopo.btrx.BtrxManager.INSTANCE.beginSession();
        } else {
            foregroundStartBlocked = true;
            serviceRunning = false;
            stopSelf();
        }
    }
    @NonNull
    public static String UpTime() {
        return ScannerUptime.durationAsString();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        org.ncssar.rid2caltopo.btrx.BtrxManager.INSTANCE.onAppKilled();
        settingsServiceStopped = true;
        pendingSettingsCommands.clear();
        CTDebug(TAG, String.format(Locale.US,
                "onDestroy(): ScanningService 0x%x", this.hashCode()));
        stopForegroundSafely();
        lifecycleHandler.removeCallbacks(incidentMapBackgroundDisconnect);
        lifecycleHandler.removeCallbacks(trackerSilenceDisconnect);
        if (scanning) {
            stopScanning();
        }
        foregroundStarted = false;
        foregroundStartBlocked = false;
        serviceRunning = false;
        if (RunningInstance == this) RunningInstance = null;
        super.onDestroy();
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
    }

    @Override
    public
    void onRebind(Intent intent) {
        super.onRebind(intent);
    }

    private boolean settingsWaitRegistered;
    private boolean settingsServiceStopped;
    private final java.util.ArrayList<Runnable> pendingSettingsCommands = new java.util.ArrayList<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (foregroundStartBlocked) {
            CTError(TAG, "onStartCommand(): foreground start blocked by Android.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ServiceLifecyclePolicy.shouldStopUnrequestedStart(intent != null, R2CActivity.getR2CActivity() != null)) {
            // A system restart with no app UI: the session ended when the process died. Stay off
            // until the operator reopens the app (Ken, Nov 18 2026).
            CTWarn(TAG, "onStartCommand(): restart without a request and no app UI; staying stopped until the app is reopened.");
            settingsServiceStopped = true;
            pendingSettingsCommands.clear();
            stopForegroundSafely();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP_SERVICE.equals(intent.getAction())) {
            settingsServiceStopped = true;
            pendingSettingsCommands.clear();
            CTDebug(TAG, "ScanningService shutting down.");
            stopForegroundSafely();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!SettingsStartup.isReady()) {
            final Intent savedIntent = intent == null ? null : new Intent(intent);
            pendingSettingsCommands.add(() -> onStartCommand(savedIntent, flags, startId));
            if (!settingsWaitRegistered) {
                settingsWaitRegistered = true;
                SettingsStartup.whenReady(() -> {
                    if (settingsServiceStopped) return;
                    java.util.ArrayList<Runnable> commands = new java.util.ArrayList<>(pendingSettingsCommands);
                    pendingSettingsCommands.clear();
                    for (Runnable command : commands) command.run();
                }, error -> {
                    pendingSettingsCommands.clear();
                    CTError(TAG, "Saved settings unavailable; stopping scanner.");
                    stopSelf();
                });
            }
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_REFRESH_WIFI_RID_SCANNING.equals(intent.getAction())) {
            if (scanning) applyWifiRidScanningPreference();
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_REFRESH_BLUETOOTH_RID_TEST.equals(intent.getAction())) {
            if (scanning) applyBluetoothRidTestPreference();
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_DISPLAY_STATE.equals(intent.getAction())) {
            boolean displayActive = intent.getBooleanExtra(EXTRA_DISPLAY_ACTIVE, true);
            externalDisplayConnected = intent.getBooleanExtra(
                    EXTRA_EXTERNAL_DISPLAY_CONNECTED, false);
            lifecycleHandler.removeCallbacks(incidentMapBackgroundDisconnect);
            lifecycleHandler.removeCallbacks(trackerSilenceDisconnect);
            if (displayActive) {
                CaltopoMap.EndIncidentDisplayInactive();
            } else {
                CaltopoMap.BeginIncidentDisplayInactive();
                lifecycleHandler.postDelayed(
                        trackerSilenceDisconnect,
                        TRACKER_SILENCE_RECHECK_MS);
                if (!externalDisplayConnected) {
                    lifecycleHandler.postDelayed(
                            incidentMapBackgroundDisconnect,
                            INCIDENT_MAP_BACKGROUND_DISCONNECT_DELAY_MS);
                }
            }
            return START_NOT_STICKY;
        }

        if (null == AppContext) {
            AppContext = R2CApplication.getAppCtxt();
            if (null == AppContext) {
                CTError(TAG, "onStartCommand(): no application context; stopping. The app restarts scanning when reopened.");
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        CTDebug(TAG, String.format(Locale.US, "onStartCommand(): AppContext:0x%x", AppContext.hashCode()));
        if (!foregroundStarted && !startForegroundSafely(buildForegroundNotification())) {
            foregroundStartBlocked = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        startScanning();
        return START_NOT_STICKY;
    }

    /**
     * Recents swipe (stopWithTask=false): keep this foreground service, and so the process,
     * alive until the clean shutdown has run (bounded by TaskRemovalShutdown.CAP_MSEC).
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        org.ncssar.rid2caltopo.btrx.BtrxManager.INSTANCE.onAppKilled();
        CTDebug(TAG, "onTaskRemoved(): running the clean shutdown before stopping.");
        startTaskRemovalShutdown("task removed from Recents");
        super.onTaskRemoved(rootIntent);
    }

    /**
     * Starts the swipe-away shutdown on the running service. Returns false when the service is
     * not running (the caller then shuts down the old way).
     */
    public static boolean BeginTaskRemovalShutdown(@NonNull String reason) {
        ScanningService service = RunningInstance;
        if (service == null || !serviceRunning) return false;
        service.startTaskRemovalShutdown(reason);
        return true;
    }

    /** True while the swipe-away shutdown is running; stop requests wait for it. */
    public static boolean IsHandlingTaskRemoval() {
        return TaskRemoval.isActive();
    }

    private void startTaskRemovalShutdown(@NonNull String reason) {
        final Context appContext = getApplicationContext();
        TaskRemoval.begin(reason, new TaskRemovalShutdown.Steps() {
            @Override public void shutdown() { CaltopoClient.ShutdownAndWait(); }
            @Override public void stopMediaServer() { MediaMTXService.requestStop(appContext); }
            @Override public void release() {
                lifecycleHandler.post(() -> {
                    stopForegroundSafely();
                    stopSelf();
                });
            }
            @Override public void log(@NonNull String message) {
                // Logcat as well: the session log is already closed at the end.
                android.util.Log.i(TAG, message);
                CTDebug(TAG, message);
            }
        }, TaskRemovalShutdown.CAP_MSEC);
    }

    public static void requestStart(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        Intent startIntent = new Intent(appContext, ScanningService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(appContext, startIntent);
        } else {
            appContext.startService(startIntent);
        }
    }

    public static void requestStop(@NonNull Context context) {
        if (!IsRunning()) {
            CTDebug(TAG, "requestStop(): ScanningService already stopped; ignoring stop request.");
            return;
        }
        if (IsHandlingTaskRemoval()) {
            CTDebug(TAG, "requestStop(): swipe-away shutdown in progress; the service stops when it ends.");
            return;
        }
        Intent stopIntent = new Intent(context, ScanningService.class);
        context.getApplicationContext().stopService(stopIntent);
    }

    public static void setDisplayActive(
            @NonNull Context context,
            boolean active,
            boolean externalDisplayConnected
    ) {
        if (!IsRunning()) return;
        Intent intent = new Intent(context.getApplicationContext(), ScanningService.class);
        intent.setAction(ACTION_DISPLAY_STATE);
        intent.putExtra(EXTRA_DISPLAY_ACTIVE, active);
        intent.putExtra(EXTRA_EXTERNAL_DISPLAY_CONNECTED, externalDisplayConnected);
        context.getApplicationContext().startService(intent);
    }

    public static void requestWifiRidScanningRefresh(@NonNull Context context) {
        if (!IsRunning()) return;
        Context appContext = context.getApplicationContext();
        Intent refreshIntent = new Intent(appContext, ScanningService.class);
        refreshIntent.setAction(ACTION_REFRESH_WIFI_RID_SCANNING);
        appContext.startService(refreshIntent);
    }

    public static void requestBluetoothRidTestRefresh(@NonNull Context context) {
        if (!IsRunning()) return;
        Context appContext = context.getApplicationContext();
        Intent refreshIntent = new Intent(appContext, ScanningService.class);
        refreshIntent.setAction(ACTION_REFRESH_BLUETOOTH_RID_TEST);
        appContext.startService(refreshIntent);
    }
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        return super.onUnbind(intent);
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        super.dump(fd, writer, args);
    }

    private Notification buildForegroundNotification() {
        Intent launchIntent = new Intent(AppContext, R2CActivity.class);
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | FLAG_ACTIVITY_NEW_TASK |
                Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(AppContext, 0, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(AppContext, CHANNEL_ID)
                .setContentTitle("OpenDroneID Scanning Service")
                .setContentText("Scanning for remoteID broadcasts on Bluetooth and Wireless interfaces")
                .setSmallIcon(R.drawable.ic_notification_drone)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pendingIntent)
                .setAutoCancel(false)
                .build();
    }

    private boolean startForegroundSafely(Notification notification) {
        try {
            // Wi-Fi beacon/NAN results, and Bluetooth results while BLUETOOTH_SCAN lacks
            // neverForLocation, need location access with the display off. See
            // ServiceLifecyclePolicy.scanningForegroundTypes.
            int serviceTypes = desiredForegroundTypes();
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                    serviceTypes);
            foregroundStarted = true;
            foregroundTypes = serviceTypes;
            CTDebug(TAG, "Foreground service types: " + ServiceLifecyclePolicy.describeForegroundTypes(serviceTypes));
            return true;
        } catch (ForegroundServiceStartNotAllowedException e) {
            CTError(TAG, "Android blocked ScanningService foreground start", e);
        } catch (IllegalStateException e) {
            CTError(TAG, "ScanningService foreground start failed", e);
        } catch (RuntimeException e) {
            CTError(TAG, "Unexpected ScanningService foreground start failure", e);
        }
        foregroundStarted = false;
        return false;
    }

    private void stopForegroundSafely() {
        if (!foregroundStarted) return;
        try {
            stopForeground(true);
        } catch (Exception e) {
            CTDebug(TAG, "stopForeground() ignored: " + e.getMessage());
        } finally {
            foregroundStarted = false;
            foregroundTypes = 0;
        }
    }
}
