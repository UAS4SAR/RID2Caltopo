package org.ncssar.rid2caltopo.app;

import static android.system.OsConstants.SIGRTMAX;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTError;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo;

import static java.lang.Thread.sleep;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.ForegroundServiceStartNotAllowedException;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;

import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import org.ncssar.rid2caltopo.R;
import org.ncssar.rid2caltopo.data.MediaMTXBootstrap;
import org.ncssar.rid2caltopo.data.MediaMTXConfig;
import org.ncssar.rid2caltopo.data.MediaMTXEvent;
import org.ncssar.rid2caltopo.data.MediaMTXNative;
import org.ncssar.rid2caltopo.data.MediaMTXRecordingSync;
import org.ncssar.rid2caltopo.data.MediaMTXStatus;
import org.ncssar.rid2caltopo.data.MediaMTXStructuredDispatcher;
import org.ncssar.rid2caltopo.data.CaltopoClient;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import kotlin.Unit;


public class MediaMTXService extends Service {
    private static final String TAG = "MediaMTXService";
    private static final String ACTION_STOP_SERVICE = "STOP_SERVICE";
    private static final String ACTION_RESTART_SERVICE = "RESTART_SERVICE";
    private static final String CHANNEL_ID = "streaming";
    private static final int MEDIA_MTX_NOTIFICATION_ID = 2;
    static final ExecutorService recordingSyncExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mediamtx-recording-sync");
                thread.setDaemon(true);
                return thread;
            });
    /**
     * Recorder-root preparation. Separate from [recordingSyncExecutor] so a leftover remux
     * (minutes, on the sync thread, holding MediaMTXRecordingSync's monitor) cannot delay
     * turning recording on. Preparation calls recordingStagingDirOrTemporary, which does not
     * enter that monitor; OperationalStorage.recorderPrepare is only held while preparing
     * recorder state, not during the remux/copy.
     */
    static final ExecutorService recorderPrepExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mediamtx-recorder-prep");
                thread.setDaemon(true);
                return thread;
            });
    /**
     * Background storage work must never take the app down: an uncaught exception on an executor
     * thread kills the whole process (and with it live video). Log it and carry on.
     */
    static Runnable guardedStorageJob(String what, Runnable job) {
        return org.ncssar.rid2caltopo.storage.StorageJobGuard.guard(TAG, what, () -> {
            try {
                job.run();
            } catch (RuntimeException error) {
                CaltopoClient.CTError(TAG, what + " failed; continuing without it", error);
            }
        });
    }

    private static final ExecutorService recordingControlExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mediamtx-recording-control");
                thread.setDaemon(true);
                return thread;
            });
    // Storage, capture and recorder readiness toggle recording through the MediaMTX API,
    // never by restarting the server. A restart is only the fallback for turning it off.
    private final org.ncssar.rid2caltopo.data.MediaMTXRecordingReconciler recordingReconciler =
            new org.ncssar.rid2caltopo.data.MediaMTXRecordingReconciler(
                    new org.ncssar.rid2caltopo.data.MediaMTXHttpRecordingApi(),
                    recordingControlExecutor,
                    () -> enqueueNativeControl(NativeControlAction.RESTART),
                    inputs -> org.ncssar.rid2caltopo.video.RecordingStatus.INSTANCE.updateInputs(current ->
                            new org.ncssar.rid2caltopo.video.RecordingInputs(
                                    inputs.getServerRunning(), inputs.getCaptureEnabled(),
                                    inputs.getStorageBlocked(), inputs.getRecorderReady(),
                                    current.getArchiveWritable(),
                                    inputs.getServerRunning() && current.getRecorderPreparing())));
    private static boolean listenersRegistered = false;
    private static boolean recordingListenerRegistered = false;
    private static int processPid = 0;
    private static volatile boolean serviceRunning = false;
    private static volatile int expectedRestartExitPid = 0;
    private boolean foregroundStarted = false;
    private boolean foregroundStartBlocked = false;
    private final Object nativeControlLock = new Object();
    private final ExecutorService nativeControlExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mediamtx-native-control");
        thread.setDaemon(false);
        return thread;
    });
    private NativeControlAction activeNativeControlAction;
    private NativeControlAction pendingNativeControlAction;
    private boolean preparingFreshStart;
    private boolean nativeControlWorkerScheduled = false;
    private boolean serviceDestroying = false;

    private enum NativeControlAction {
        START,
        RESTART
    }

    public static boolean IsRunning() { return serviceRunning; }

    /** The live service, so Quit can finish recordings while it is still in the foreground. */
    private static volatile MediaMTXService activeInstance;
    /** Set once Quit asked for recordings to be finished: the server must not start again. */
    private boolean finishingForQuit = false;
    private static final long QUIT_FINALIZATION_POLL_MS = 250L;

    /**
     * Quit must wait while a recording can still be finishing: the native server holds an open
     * segment (only closed when it stops) or a completed segment is being remuxed and copied.
     * Field 2026-11-23: quitting 11 s into a 1.1 GB copy let Android freeze the app mid-copy.
     */
    public static boolean NeedsToFinishRecordingsBeforeQuit() {
        return RecordingQuitPolicy.mustFinishBeforeQuit(
                activeInstance != null,
                CaltopoClient.GetCaptureVideoStreamsFlag(),
                org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.shared.isAnyActive());
    }

    /**
     * Stops the media server (closing the open segment) and waits for every recording to be
     * remuxed and copied while this service is still in the foreground and the activity is
     * still on screen, then runs [onDone] on the main thread. Quit itself happens afterwards.
     */
    public static void FinishRecordingsBeforeQuit(Context context, Runnable onDone) {
        final Context appContext = context.getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable finished = () -> main.post(onDone);
        MediaMTXService service = activeInstance;
        if (service == null || !service.finishRecordingsForQuit(appContext, finished)) {
            new Thread(() -> {
                awaitRecordingFinalization();
                finished.run();
            }, "recording-quit-wait").start();
        }
    }

    private boolean finishRecordingsForQuit(Context appContext, Runnable finished) {
        synchronized (nativeControlLock) {
            if (serviceDestroying || nativeControlExecutor.isShutdown()) return false;
            finishingForQuit = true;
            pendingNativeControlAction = null;
        }
        CTInfo(TAG, "Quit requested: finishing recordings before stopping");
        updateForegroundText("Saving video\u2026");
        org.ncssar.rid2caltopo.video.StreamRegistry.onServerStopped();
        recordingReconciler.onServerStopped();
        nativeControlExecutor.execute(() -> {
            try (org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.Lease ignored =
                         org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.shared.begin("quit")) {
                int pid = MediaMTXNative.currentPid();
                org.ncssar.rid2caltopo.data.RecordingSaveProgress.update(
                        org.ncssar.rid2caltopo.data.RecordingSaveProgress.Step.STOPPING_SERVER);
                MediaMTXNative.stop();
                waitForNativeServerStop(pid);
                guardedStorageJob("Recording sync before quit", () -> MediaMTXRecordingSync.syncAll(appContext, null)).run();
            } finally {
                awaitRecordingFinalization();
                CTInfo(TAG, "Recordings finished; quitting");
                finished.run();
            }
        });
        return true;
    }

    /** True from server start until the preparation job finishes (success or failure). */
    private static void setRecorderPreparing(boolean preparing) {
        org.ncssar.rid2caltopo.video.RecordingStatus.INSTANCE.updateInputs(current ->
                new org.ncssar.rid2caltopo.video.RecordingInputs(
                        current.getServerRunning(), current.getCaptureEnabled(),
                        current.getStorageBlocked(), current.getRecorderReady(),
                        current.getArchiveWritable(), preparing));
    }

    /** Waits for queued and running recording syncs and recorder preparation. Never call on either of those threads. */
    static void awaitRecordingFinalization() {
        // A completion reported while draining queues another sync, so drain until idle.
        for (int round = 0; round < 10_000; round++) {
            try {
                recordingSyncExecutor.submit(() -> { }).get();
                recorderPrepExecutor.submit(() -> { }).get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.RejectedExecutionException e) {
                return;
            }
            if (!org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.shared.isAnyActive()) return;
            try {
                sleep(QUIT_FINALIZATION_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Every app start (not only a media server start) finishes recordings an earlier run left
     * behind: staged segments are remuxed and copied again, and a shorter (cut-off) archive copy
     * is replaced. Segments modified within the last 30 s may still be recording and are left.
     */
    public static void RecoverLeftoverRecordingsAtAppStart(Context context) {
        final Context appContext = context.getApplicationContext();
        final org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.Lease recovering =
                org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.shared.begin("startup-recovery");
        try {
            recordingSyncExecutor.execute(guardedStorageJob("Leftover recording recovery at app start", () -> {
                try {
                    MediaMTXRecordingSync.syncSettledStagedRecordings(appContext);
                } finally {
                    recovering.close();
                    // The startup lease blocks partial deletion; run it only after that lease is gone.
                    MediaMTXRecordingSync.deleteStalePartialCopies(appContext);
                }
            }));
        } catch (RuntimeException error) {
            recovering.close();
            CaltopoClient.CTError(TAG, "Unable to queue leftover recording recovery", error);
        }
    }

    private void updateForegroundText(String text) {
        if (!foregroundStarted) return;
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager == null) return;
            manager.notify(MEDIA_MTX_NOTIFICATION_ID, buildNotification(text));
        } catch (RuntimeException e) {
            CTDebug(TAG, "Notification update ignored: " + e.getMessage());
        }
    }

    public static int findNativeServerPid() {
        if (android.os.Looper.getMainLooper() != null
                && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("Native process discovery must run on a worker");
        }
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return 0;
        final int myPid = Process.myPid();
        final int myUid = Process.myUid();
        for (File entry : entries) {
            String name = entry.getName();
            if (name == null || name.isEmpty()) continue;
            boolean numeric = true;
            for (int i = 0; i < name.length(); i++) {
                if (!Character.isDigit(name.charAt(i))) {
                    numeric = false;
                    break;
                }
            }
            if (!numeric) continue;
            int pid;
            try {
                pid = Integer.parseInt(name);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pid <= 0 || pid == myPid) continue;
            try {
                File statusFile = new File(entry, "status");
                String status = new String(
                        java.nio.file.Files.readAllBytes(statusFile.toPath()),
                        StandardCharsets.UTF_8
                );
                if (!status.contains("Uid:\t" + myUid) && !status.contains("Uid:\t" + myUid + "\t")) {
                    continue;
                }
                File cmdlineFile = new File(entry, "cmdline");
                byte[] raw = java.nio.file.Files.readAllBytes(cmdlineFile.toPath());
                if (raw.length == 0) continue;
                String cmdline = new String(raw, StandardCharsets.UTF_8).replace('\u0000', ' ').trim();
                if (cmdline.contains("mediamtx")) {
                    return pid;
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    public static void onNativeProcessExit(int pid, int status, int signaled) {
        CTDebug(TAG, "MediaMTX exited pid=" + pid +
                " status=" + status +
                " signaled=" + signaled);
        if (pid > 0 && pid == expectedRestartExitPid) {
            expectedRestartExitPid = 0;
            CTDebug(TAG, "Ignoring expected MediaMTX exit during app-requested restart.");
            return;
        }
        org.ncssar.rid2caltopo.video.StreamRegistry.onServerStopped();
        processPid = 0;
        serviceRunning = false;
        String description;
        if (0 != signaled) {
            if (signaled == SIGRTMAX) {
                description = "terminated by Android";
            } else {
                description = "terminated by signal " + signaled;
            }
        } else {
            description = "exited with status " + status;
        }
        MediaMTXStatus.onServerExited(description);
    }

    private volatile boolean storageCaptureBlocked = false;

    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        SettingsStartup.whenReady(() -> {
            if (!isServiceDestroying() && !settingsStopRequested) observeStorageAfterSettings();
        }, error -> { if (!isServiceDestroying()) stopSelf(); });
        Intent launchIntent = new Intent(this, R2CActivity.class);
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                1,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        contentIntent = pendingIntent;
        Notification notification = buildNotification("Streaming active");

        if (startForegroundSafely(notification)) {
            serviceRunning = true;
            activeInstance = this;
        } else {
            serviceRunning = false;
            foregroundStartBlocked = true;
            MediaMTXStatus.onServerExited("foreground start blocked by Android");
            stopSelf();
        }
    }

    private PendingIntent contentIntent;

    private Notification buildNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Drone Video Relay")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notification_drone)
                .setContentIntent(contentIntent)
                .setAutoCancel(false)
                .setOngoing(true)
                .build();
    }

    private boolean settingsStopRequested;
    private boolean settingsWaitRegistered;
    private final java.util.ArrayList<Runnable> pendingSettingsCommands = new java.util.ArrayList<>();
    /** Capture Streams changes switch recording through the API; live video never restarts. */
    private final Runnable captureStreamsListener = () -> {
        if (isServiceDestroying()) return;
        boolean enabled = CaltopoClient.GetCaptureVideoStreamsFlag();
        CTDebug(TAG, "Capture Streams " + (enabled ? "ON" : "OFF") + "; updating recording via API (no restart)");
        recordingReconciler.updateCaptureEnabled(enabled);
    };
    private boolean captureStreamsListenerRegistered;

    private void observeStorageAfterSettings() {
        if (!captureStreamsListenerRegistered) {
            captureStreamsListenerRegistered = true;
            CaltopoClient.AddCaptureStreamsListener(captureStreamsListener);
        }
        FlightStorage.observe(getApplicationContext(), () -> {
            if (isServiceDestroying()) return;
            boolean blocked = FlightStorage.INSTANCE.getCaptureBlocked();
            if (storageCaptureBlocked != blocked) {
                CTDebug(TAG, "Storage capture " + (blocked ? "blocked" : "allowed") + "; updating recording via API");
            }
            storageCaptureBlocked = blocked;
            recordingReconciler.updateStorageBlocked(blocked);
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (foregroundStartBlocked) {
            CTInfo(TAG, "Ignoring start request because foreground launch was blocked.");
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP_SERVICE.equals(action)) {
            settingsStopRequested = true;
            pendingSettingsCommands.clear();
            CTDebug(TAG, "MediaMTXService shutting down.");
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
                    if (isServiceDestroying() || settingsStopRequested) return;
                    java.util.ArrayList<Runnable> commands = new java.util.ArrayList<>(pendingSettingsCommands);
                    pendingSettingsCommands.clear();
                    for (Runnable command : commands) command.run();
                }, error -> { pendingSettingsCommands.clear(); if (!isServiceDestroying()) stopSelf(); });
            }
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART_SERVICE.equals(action)) {
            CTDebug(TAG, "MediaMTXService queueing native server restart.");
            ensureListenersRegistered();
            processPid = Process.myPid();
            enqueueNativeControl(NativeControlAction.RESTART);
            return START_NOT_STICKY;
        }

        CTDebug(TAG, "MediaMTXService.onStartCommand()");

        if (processPid != 0 && processPid != Process.myPid()) {
            CTInfo(TAG, "MediaMTX already running in pid " + processPid);
            return START_NOT_STICKY;
        }
        ensureListenersRegistered();

        processPid = Process.myPid();
        CTDebug(TAG, "MediaMTX service started in pid " + processPid);

        enqueueNativeControl(NativeControlAction.START);

        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        settingsStopRequested = true;
        pendingSettingsCommands.clear();
        org.ncssar.rid2caltopo.video.StreamRegistry.onServerStopped();
        FlightStorage.stopObserving();
        CaltopoClient.RemoveCaptureStreamsListener(captureStreamsListener);
        captureStreamsListenerRegistered = false;
        synchronized (nativeControlLock) {
            serviceDestroying = true;
            pendingNativeControlAction = null;
        }
        serviceRunning = false;
        if (activeInstance == this) activeInstance = null;
        foregroundStartBlocked = false;
        processPid = 0;
        stopForegroundSafely();
        final Context appContext = getApplicationContext();
        recordingReconciler.onServerStopped();
        nativeControlExecutor.execute(() -> {
            MediaMTXNative.stop();
            // Android 14+ enforces a short foreground-service shutdown timeout. Keep the
            // potentially slow recording copy off the main thread and serialized after stop.
            guardedStorageJob("Recording sync at service stop", () -> MediaMTXRecordingSync.syncAll(appContext, null)).run();
        });
        nativeControlExecutor.shutdown();
        super.onDestroy();
    }

    private void enqueueNativeControl(NativeControlAction requestedAction) {
        synchronized (nativeControlLock) {
            if (serviceDestroying || finishingForQuit || nativeControlExecutor.isShutdown()) {
                CTInfo(TAG, "Ignoring " + requestedAction + " request while service is stopping.");
                return;
            }

            if (requestedAction == NativeControlAction.RESTART) {
                if (preparingFreshStart && activeNativeControlAction == NativeControlAction.START) {
                    CTDebug(TAG, "Coalescing restart with the fresh MediaMTX startup already in progress.");
                    return;
                }
                if (activeNativeControlAction == NativeControlAction.RESTART
                        || pendingNativeControlAction == NativeControlAction.RESTART) {
                    CTDebug(TAG, "Coalescing duplicate MediaMTX restart request.");
                    return;
                }
                // A restart includes startup, so it supersedes a start that has not begun.
                pendingNativeControlAction = NativeControlAction.RESTART;
            } else {
                if (activeNativeControlAction != null || pendingNativeControlAction != null) {
                    CTDebug(TAG, "Coalescing duplicate MediaMTX start request.");
                    return;
                }
                pendingNativeControlAction = NativeControlAction.START;
            }

            if (!nativeControlWorkerScheduled) {
                nativeControlWorkerScheduled = true;
                nativeControlExecutor.execute(this::drainNativeControlRequests);
            }
        }
    }

    private void drainNativeControlRequests() {
        while (true) {
            final NativeControlAction action;
            synchronized (nativeControlLock) {
                if (serviceDestroying || finishingForQuit || pendingNativeControlAction == null) {
                    activeNativeControlAction = null;
                    nativeControlWorkerScheduled = false;
                    return;
                }
                action = pendingNativeControlAction;
                pendingNativeControlAction = null;
                activeNativeControlAction = action;
            }

            try {
                CTDebug(TAG, "Running MediaMTX " + action + " on " + Thread.currentThread().getName());
                if (action == NativeControlAction.RESTART) {
                    restartNativeServer();
                } else if (MediaMTXNative.currentPid() > 0) {
                    CTDebug(TAG, "MediaMTX native server is already running; coalescing start request.");
                } else {
                    startNativeServer();
                }
            } catch (RuntimeException e) {
                CTError(TAG, "MediaMTX " + action + " worker failed", e);
                processPid = 0;
                serviceRunning = false;
                MediaMTXStatus.onServerExited(action.name().toLowerCase(Locale.US) + " exception");
                stopSelf();
            } finally {
                synchronized (nativeControlLock) {
                    activeNativeControlAction = null;
                }
            }
        }
    }

    private boolean isServiceDestroying() {
        synchronized (nativeControlLock) {
            return serviceDestroying;
        }
    }

    private void ensureListenersRegistered() {
        if (!listenersRegistered) {
            MediaMTXBootstrap.init();
            listenersRegistered = true;
        }
        if (!recordingListenerRegistered) {
            final Context appContext = getApplicationContext();
            MediaMTXStructuredDispatcher.addListener(event -> {
                // A finished file is saved whatever Capture Streams says now: it may have been
                // turned off while the segment was still open (Nov 25 2026 field review).
                if (event instanceof MediaMTXEvent.RecordFileCompleted) {
                    MediaMTXEvent.RecordFileCompleted completed =
                            (MediaMTXEvent.RecordFileCompleted) event;
                    CTDebug(TAG, "Recording file complete path=" + completed.getFilePath());
                    // Mark queued work before dispatch, including time waiting behind another sync.
                    org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.Lease finalizing =
                            org.ncssar.rid2caltopo.data.RecordingFinalizationActivity.shared.begin(completed.getPath());
                    try {
                        recordingSyncExecutor.execute(guardedStorageJob("Completed recording sync", () -> {
                            try {
                                MediaMTXRecordingSync.syncAll(appContext, completed.getPath(), completed.getFilePath());
                            } finally {
                                finalizing.close();
                            }
                        }));
                    } catch (RuntimeException error) {
                        finalizing.close();
                        throw error;
                    }
                }
                return Unit.INSTANCE;
            });
            recordingListenerRegistered = true;
        }
    }

    private void restartNativeServer() {
        if (isServiceDestroying()) return;

        int restartingPid = MediaMTXNative.currentPid();
        if (restartingPid > 0) {
            expectedRestartExitPid = restartingPid;
        }
        org.ncssar.rid2caltopo.video.StreamRegistry.onServerStopped();
        recordingReconciler.onServerStopped();
        MediaMTXNative.stop();
        if (!waitForNativeServerStop(restartingPid)) {
            expectedRestartExitPid = 0;
            if (isServiceDestroying()) return;
            CTError(TAG, "Timed out waiting for MediaMTX to stop before restart; keeping existing server state.");
            MediaMTXStatus.INSTANCE.onServerStarted("existing");
            serviceRunning = true;
            return;
        }
        if (isServiceDestroying()) return;
        startNativeServer();
    }

    private boolean waitForNativeServerStop(int pid) {
        if (pid <= 0) {
            return true;
        }
        for (int i = 0; i < 60; i++) {
            int currentPid = MediaMTXNative.currentPid();
            if (currentPid <= 0 || currentPid != pid) {
                return true;
            }
            try {
                sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private void startNativeServer() {
        synchronized (nativeControlLock) {
            preparingFreshStart = true;
            if (activeNativeControlAction == NativeControlAction.START
                    && pendingNativeControlAction == NativeControlAction.RESTART) {
                pendingNativeControlAction = null;
                CTDebug(TAG, "Fresh MediaMTX startup satisfies the pending restart request.");
            }
        }
        try {
            // Leftover fragments from an earlier run (e.g. killed by an app update) are
            // normalized after the server is up: remuxing them can take minutes and must
            // not keep the RTMP listener closed.
            final Context appContext = getApplicationContext();
            final java.util.List<MediaMTXRecordingSync.OrphanedRecording> orphans =
                    MediaMTXRecordingSync.snapshotOrphanedRecordings(appContext);
            if (isServiceDestroying()) return;

            File bin = extractAsset("mediamtx");
            // Nothing below scans Archive Dir or prepares recorder state: the listener opens
            // first, and recording is switched on through the API once both are confirmed.
            FlightStorage.Snapshot storage = FlightStorage.recordingStartEstimate(appContext);
            storageCaptureBlocked = storage.getBlocked();
            final boolean captureEnabled = CaltopoClient.GetCaptureVideoStreamsFlag();
            final boolean recorderReady =
                    org.ncssar.rid2caltopo.storage.OperationalStorage.INSTANCE.recorderReadyWithoutWaiting();
            final File recordingRoot = MediaMTXRecordingSync.recordingStagingDirWithoutPreparing(appContext);
            final boolean recordNow = captureEnabled && !storage.getBlocked() && recorderReady;
            if (storage.getBlocked() && captureEnabled) {
                CaltopoClient.ShowToast(storage.getMessage());
            }
            File cfg = buildConfigAsset("mediamtx.yml", recordingRoot, captureEnabled, recordNow);
            if (isServiceDestroying()) return;

            // Logged at every start so a missed flight can be traced to the setting in force.
            if (captureEnabled) {
                CTInfo(TAG, "Capture Streams setting at media server start: ON");
            } else {
                CaltopoClient.CTWarn(TAG, "Capture Streams setting at media server start: OFF (streams are not recorded)");
            }
            CTDebug(TAG, "Starting MediaMTX Server... record=" + recordNow
                    + " storageBlocked=" + storage.getBlocked() + " recorderReady=" + recorderReady);

            // Shutdown cleanup is queued on this same executor, so it cannot call stop until
            // this start returns. Avoid holding nativeControlLock across the JNI call: onDestroy
            // must always be able to mark the service as stopping without blocking the main thread.
            int rc = MediaMTXNative.start(bin.getAbsolutePath(), cfg.getAbsolutePath());
            if (rc != 0) {
                CTError(TAG, "MediaMTX failed to start");
                processPid = 0;
                serviceRunning = false;
                MediaMTXStatus.onServerExited("failed to start");
                stopSelf();
                return;
            }
            if (!recorderReady) setRecorderPreparing(true);
            recordingReconciler.onServerStarted(
                    new org.ncssar.rid2caltopo.data.MediaMTXRecordingState(recordNow, recordingRoot),
                    captureEnabled, storageCaptureBlocked, recorderReady ? recordingRoot : null);
            // Housekeeping after the listener is open: confirm storage, prepare the recorder
            // (then recording can go on), and normalize leftovers. Preparation is its own
            // thread so it does not wait behind leftover recovery or orphan remux.
            FlightStorage.requestRecordingStartCheck(appContext);
            if (!recorderReady) {
                // Retained state on a missing or failing card must not crash start-up: fall back to
                // temporary staging (recordingStagingDirOrTemporary never throws).
                try {
                    recorderPrepExecutor.execute(guardedStorageJob("Recorder preparation", () ->
                            prepareRecorderRoot(appContext)));
                } catch (RuntimeException error) {
                    setRecorderPreparing(false);
                    CaltopoClient.CTError(TAG, "Unable to queue recorder preparation", error);
                }
            }
            if (!orphans.isEmpty()) {
                CTDebug(TAG, "Syncing " + orphans.size() + " orphaned recording path(s) after server start");
                recordingSyncExecutor.execute(guardedStorageJob("Orphaned recording sync", () -> {
                    MediaMTXRecordingSync.syncOrphanedRecordings(appContext, orphans);
                    MediaMTXRecordingSync.deleteStalePartialCopies(appContext);
                }));
            }
        } catch (InterruptedIOException e) {
            if (!isServiceDestroying()) {
                CTError(TAG, "MediaMTX asset extraction interrupted", e);
            }
        } catch (Exception e) {
            CTError(TAG, "MediaMTX_Start() raised", e);
            processPid = 0;
            serviceRunning = false;
            MediaMTXStatus.onServerExited("start exception: " + e.getClass().getSimpleName());
            stopSelf();
        } finally {
            synchronized (nativeControlLock) {
                preparingFreshStart = false;
            }
        }
    }

    /** Runs on mediamtx-recorder-prep. Never takes the remux monitor. */
    private void prepareRecorderRoot(Context appContext) {
        CTDebug(TAG, "MediaMTXService Recorder preparation started");
        long started = android.os.SystemClock.elapsedRealtime();
        File root = null;
        try {
            root = MediaMTXRecordingSync.recordingStagingDirOrTemporary(appContext);
            recordingReconciler.updateRecorderRoot(root);
        } finally {
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            CTDebug(TAG, "MediaMTXService Recorder preparation finished elapsedMs=" + elapsed
                    + " root=" + (root == null ? "null" : root.getAbsolutePath()));
            setRecorderPreparing(false);
        }
    }

    public static void requestRestart(Context context) {
        Context appContext = context.getApplicationContext();
        Intent restartIntent = new Intent(context, MediaMTXService.class);
        restartIntent.setAction(ACTION_RESTART_SERVICE);
        if (IsRunning()) {
            appContext.startService(restartIntent);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(appContext, restartIntent);
        } else {
            appContext.startService(restartIntent);
        }
    }

    public static void requestStart(Context context) {
        Context appContext = context.getApplicationContext();
        Intent startIntent = new Intent(appContext, MediaMTXService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(appContext, startIntent);
        } else {
            appContext.startService(startIntent);
        }
    }

    public static void requestStop(Context context) {
        Intent stopIntent = new Intent(context, MediaMTXService.class);
        context.getApplicationContext().stopService(stopIntent);
    }

    @Nullable
    @Override
    public android.os.IBinder onBind(Intent intent) {
        return null;
    }

    /**
     * Android 15+: dataSync foreground services get 6 hours in the background per 24 hours.
     * At the limit the service must stop within seconds. Stopping runs onDestroy(), which stops
     * recording through the reconciler, stops the native server (closing the fMP4 segment) and
     * syncs staged recordings off the main thread. Reopening the app starts the relay again.
     */
    @Override
    public void onTimeout(int startId, int fgsType) {
        CTError(TAG, "onTimeout(type=" + fgsType + "): " + ServiceLifecyclePolicy.MEDIA_TIME_LIMIT_REASON);
        stoppedByTimeLimit = true;
        MediaMTXStatus.onServerExited(ServiceLifecyclePolicy.MEDIA_TIME_LIMIT_REASON);
        stopForegroundSafely();
        stopSelf();
    }

    /** Set when Android's background time limit stopped the relay; cleared by the next start. */
    private static volatile boolean stoppedByTimeLimit = false;

    /** The visible app restarts a relay that Android stopped at its background time limit. */
    public static void restartAfterTimeLimitIfNeeded(Context context) {
        if (!stoppedByTimeLimit || serviceRunning) return;
        CTInfo(TAG, "Restarting the video relay stopped at Android's background time limit.");
        stoppedByTimeLimit = false;
        requestStart(context);
    }

    // No onTaskRemoved(): this service is stopWithTask="true", so Android stops it on a Recents
    // swipe without calling onTaskRemoved(). ScanningService (stopWithTask="false") owns the
    // swipe-away shutdown and stops this service when that shutdown ends.

    private boolean startForegroundSafely(Notification notification) {
        try {
            startForeground(MEDIA_MTX_NOTIFICATION_ID, notification);
            foregroundStarted = true;
            return true;
        } catch (ForegroundServiceStartNotAllowedException e) {
            CTError(TAG, "Android blocked MediaMTX foreground start", e);
        } catch (IllegalStateException e) {
            CTError(TAG, "MediaMTX foreground start failed", e);
        } catch (RuntimeException e) {
            CTError(TAG, "Unexpected MediaMTX foreground start failure", e);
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
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Streaming",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void checkFile(File f) {
        CTDebug(TAG, f
                + " exists=" + f.exists()
                + " r=" + f.canRead()
                + " w=" + f.canWrite()
                + " x=" + f.canExecute());
    }

    private File extractAsset(String assetName) throws IOException {

        File etcDir = new File(getFilesDir(), "etc");
        checkFile(etcDir);
        if (!etcDir.exists() && !etcDir.mkdirs()) {
            throw new IOException("Unable to create " + etcDir);
        }
        File outFile = new File(etcDir, assetName);
        File versionFile = new File(etcDir, assetName + ".app-update");
        String appUpdateToken = getAppUpdateToken();

        if (outFile.isFile()
                && outFile.length() > 0
                && outFile.canExecute()
                && versionFile.isFile()
                && appUpdateToken.equals(readSmallTextFile(versionFile))) {
            CTDebug(TAG, "extractAsset(): using cached " + outFile);
            return outFile;
        }

        long bytesWritten = 0;
        File tempFile = new File(etcDir, assetName + ".tmp");
        CTDebug(TAG, "extractAsset(): building " + outFile);
        try (InputStream in = getAssets().open(assetName);
             OutputStream out = new FileOutputStream(tempFile)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted() || isServiceDestroying()) {
                    throw new InterruptedIOException("MediaMTX asset extraction interrupted");
                }
                bytesWritten += read;
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            if (tempFile.exists() && !tempFile.delete()) {
                CTDebug(TAG, "Unable to remove incomplete MediaMTX asset " + tempFile);
            }
            throw e;
        }

        Files.move(
                tempFile.toPath(),
                outFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
        );
        outFile.setExecutable(true, false);
        outFile.setReadable(true, false);
        outFile.setWritable(true, true);
        try (OutputStream out = new FileOutputStream(versionFile)) {
            out.write(appUpdateToken.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            CTError(TAG, "Unable to record MediaMTX asset cache version; next start will re-extract", e);
        }
        CTDebug(TAG, String.format(Locale.US, "Wrote %.3f KB into %s", bytesWritten / 1024F, outFile));
        checkFile(outFile);
        return outFile;
    }

    private String getAppUpdateToken() {
        try {
            PackageInfo packageInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            return packageInfo.lastUpdateTime + ":" + packageInfo.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            File sourceApk = new File(getApplicationInfo().sourceDir);
            return Long.toString(sourceApk.lastModified());
        }
    }

    private String readSmallTextFile(File file) {
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (bytes.length > 128) return "";
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private File buildConfigAsset(String assetName, File recordingRoot, boolean captureEnabled, boolean recordNow)
            throws IOException {
        File etcDir = new File(getFilesDir(), "etc");
        checkFile(etcDir);
        etcDir.mkdirs();
        File outFile = new File(etcDir, assetName);
        String baseConfig = loadAssetText(assetName);
        if (!recordingRoot.exists() && !recordingRoot.mkdirs()) {
            CTError(TAG, "Unable to create MediaMTX recording staging dir " + recordingRoot);
        }
        String runtimeConfig = MediaMTXConfig.buildRuntimeConfig(
                baseConfig,
                captureEnabled,
                recordingRoot,
                org.ncssar.rid2caltopo.data.MediaServerAccessPrefs.isRestricted(getApplicationContext()),
                recordNow
        );
        try (OutputStream out = new FileOutputStream(outFile)) {
            out.write(runtimeConfig.getBytes(StandardCharsets.UTF_8));
        }
        outFile.setReadable(true, false);
        outFile.setWritable(true, true);
        checkFile(outFile);
        return outFile;
    }

    private String loadAssetText(String assetName) throws IOException {
        try (InputStream in = getAssets().open(assetName);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
