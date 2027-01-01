
/*
 * Copyright (C) 2025 Ken Taylor
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 */


package org.ncssar.rid2caltopo.data;

import static org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTError;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo;
import static org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn;
import static org.ncssar.rid2caltopo.data.CaltopoClient.GetTodaysTrackDir;
import static java.lang.Math.round;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static java.lang.Thread.sleep;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.ncssar.rid2caltopo.BuildConfig;
import org.ncssar.rid2caltopo.app.R2CApplication;
import org.ncssar.rid2caltopo.util.LogThrottle;
import org.opendroneid.android.data.Util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Dns;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import java.util.UUID;


/* Based on www.github.com/ncssar/caltopo_python (Tom Grundy).  The same 
 * caveats apply here.
 *
 *  Developed for search-and-rescue operations
 *  Copyright (c) 2025 Ken Taylor 1SAR7
 *
 *   Caltopo currently does not have a publicly available API;
 *    this code calls the non-publicized API that could change at any time.
 *
 *   This module is intended to provide a simple, API-version-agnostic caltopo
 *    interface to other applications.
 *
 *   This code is in no way supported or maintained by caltopo LLC or the
 *   authors of caltopo.com, but it does make use of the Caltopo Team API:
 *       https://training.caltopo.com/all_users/team-accounts/teamapi
 *
 *  Eventual home:
 *     www.github.com/ncssar/caltopo_java
 *
 *
 *  Contact the author at kjt@uas4sar.com
 *   Attribution, feedback, bug reports and feature requests are appreciated
 *
 *
 * A session instance attempts to maintain a secure connection with a caltopo 
 * server if connectivity is available.  Any operation that involves
 * communication with the caltopo server occurs asynchronously in a
 * background thread and immediately returns a CaltopoOp that can be polled
 * or blocked upon for a return value.  You can use CaltopoOp.syncOpId() to
 * block until the operation completes, but this will cause your app to
 * freeze if network connectivity is unavailable or very poor.
 * Any basic consistency checking of arguments is performed locally on this
 * side of that communication and will raise a RuntimeException on error
 * instead of returning a CaltopoOp.  If the caller to this module receives
 * a CaltopoOp instead of an exception, the message has been queued for
 * transmission.
 *
 * The session user is free to balance latency and overhead by monitoring
 * message execution status.  Consider that the Caltopo server can get busy
 * at times and that network connectivity can be spotty.  Before sending a 
 * new message, check to see if the previous message completed first.  For
 * example, if you're adding segments to a line and the message containing
 * the previous segments hasn't completed yet, hold off on sending the next 
 * message and continue to accumulate points for it until the preceding 
 * message completes.  Reducing the number of messages the server has to
 * process should speed up overall throughput for everyone.
 * 
 *
 * Without connectivity, all updates are queued locally until connectivity
 * is established and any specified map is found.  If mapId is not found 
 * after getting connectivity, permit user to change mapId or wait until
 * the mapId shows up.  Temporary loss of connectivity results in queued 
 * messages that are flushed upon return of connectivity.
 *
 * Examples:
 *    CaltopoConfig config = CaltopoConfig.fromFile("team.ct");
 *    String mapId = "H61AVOG";
 *    CaltopoSession cts = new CaltopoSession(config);
 *    JSONObject rj = cts.openSyncMap(mapId).syncOp()
 *                       .syncOpJSONObject();
 *    logger.info("Connected to caltopo map '" + mapId + "'.");
 *    defaultFolderId = cts.addFolder("DroneTracks")
 *                         .syncOpId();
 *  ...
 *    void newDroneWaypoint(double lng, double lat) {
 *        if (null == pointList) {
 *           pointList = new ArrayList(1000);
 *        }
 *        ArrayList l = new ArrayList(2);
 *        l.add(lng.toString());
 *        l.add(lat.toString());
 *        pointlist.add(l);
 *        if (lastOp && !lastOp.isDone()) return;
 *        if (null == lineId && lastOp && lastOp.isDone()) {
 *          lineId = lastOp.syncOpId();
 *        }
 *        lastOp = cts.AddLine(pointList.clone(), trackName, trackDescription,
 *                             lineId, defaultFolderId, lineProp);
 *        pointList.clear();
 *     } 
 *
 */


public class CaltopoSession {
	private static final double FEET_PER_METER = 3.280839895013123;
	private static final double INVALID_RID_ALTITUDE_METERS = -1000.0;
	public enum CtsMethod_t {
		GET,
		POST,
		DELETE
	}

    private static final String TAG = "CaltopoSession";
    /** HMAC expires window; per-call OkHttp bounds are tighter (see MyOkHttpClient). */
    private static final int DEFAULT_TIMEOUT_MS = 2 * 60 * 1000;
    /** Bound archive/clue/LiveTrack attempts so a dead link cannot stall for minutes. */
    public static final int HTTP_CONNECT_TIMEOUT_SECONDS = 10;
    public static final int HTTP_READ_TIMEOUT_SECONDS = 15;
    public static final int HTTP_CALL_TIMEOUT_SECONDS = 15;
    private static final int MAX_RETRY_ATTEMPTS = 4;
    private static final long BASE_RETRY_DELAY_MS = 1000;
    private static final long MAX_RETRY_DELAY_MS = 8000;
    private static final long RETRY_JITTER_MAX_MS = 500;
    private static ExecutorService MainExecutorPool = null;
    private static ExecutorService PhotoWaypointExecutorPool = null;
    private static ExecutorService FullMapReadExecutorPool = null;
    private static final ExecutorService StartupMapExecutorPool = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "caltopo-map-snapshots"));
    // Accessed only on StartupMapExecutorPool, so no UI caller waits on a cache lock.
    private static final CaltopoMapSnapshots StartupMapSnapshots = new CaltopoMapSnapshots();
	private static final CtLineProperty CtLinePropertyDefault = new CtLineProperty();
    private static final String CALTOPO_MAP_API_V1 = "/api/v1/map/";
    private static final String CALTOPO_MEDIA_API_V1 = "/api/v1/media/";

	private static final CtLineProperty LiveTrackLineProp =
			new CtLineProperty(2, 1F, "#0000ff", "solid");
    private static CaltopoCredentials Cred;
    private static String DomainAndPort;
	// instance variables:
	private static String MapId;

    /** Drops the open map after personal login mode changes. Teams credentials are left stored. */
    static void clearOpenMap() {
        MapId = null;
    }

    public static final OkHttpClient MyOkHttpClient = new OkHttpClient.Builder()
            .connectTimeout(HTTP_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(HTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(HTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(HTTP_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .dns(Dns.SYSTEM) // This uses OkHttp's more robust DNS logic
            .build();

    /**
     * Connectivity restored: drop stale sockets and cancel calls started while the
     * path was dead so pending archive/clue/LiveTrack work can retry immediately.
     * Derived personal-session clients share this dispatcher and connection pool.
     */
    public static void cancelInFlightRequestsForConnectivityRestore() {
        try {
            MyOkHttpClient.dispatcher().cancelAll();
            MyOkHttpClient.connectionPool().evictAll();
            CTDebug(TAG, "cancelInFlightRequestsForConnectivityRestore(): cancelled OkHttp calls and evicted pool");
        } catch (Exception error) {
            CTWarn(TAG, "cancelInFlightRequestsForConnectivityRestore() raised", error);
        }
    }

    public static void Init(@NonNull CaltopoCredentials cred, @NonNull String domainAndPort) {
        Cred = cred;
        DomainAndPort = domainAndPort;
    }
    /*** Initiializes and returns a session with information used for all subsequent interactions.
     *   Caller must specify onComplete procedure to receive the team
     */
    public CaltopoSession()  {
        throw new RuntimeException("CaltopoSession(): No instances permitted.");
    }

    public static CaltopoOp VerifyAccount(@Nullable Consumer<CaltopoOp> onComplete) {
        CaltopoOp op = new CaltopoOp(onComplete);
        String urlEnd = "/api/v1/acct/" + Cred.teamId + "/since/0";
        return SendRequest(op, CtsMethod_t.GET, urlEnd, null, false);
    }

	public static void Shutdown() {
		if (MainExecutorPool != null) {
			MainExecutorPool.shutdown();
            MainExecutorPool = null;
        }
        if (null != PhotoWaypointExecutorPool) {
            PhotoWaypointExecutorPool.shutdown();
            PhotoWaypointExecutorPool = null;
        }
    }

    @NonNull
    private static synchronized ExecutorService GetMainExecutorPool() {
        if (MainExecutorPool == null || MainExecutorPool.isShutdown() || MainExecutorPool.isTerminated()) {
            MainExecutorPool = Executors.newFixedThreadPool(1);
        }
        return MainExecutorPool;
    }

    @NonNull
    private static synchronized ExecutorService GetFullMapReadExecutorPool() {
        if (FullMapReadExecutorPool == null || FullMapReadExecutorPool.isShutdown()) {
            FullMapReadExecutorPool = Executors.newSingleThreadExecutor();
        }
        return FullMapReadExecutorPool;
    }

    @NonNull
    private static synchronized ExecutorService GetPhotoWaypointExecutorPool() {
        if (PhotoWaypointExecutorPool == null || PhotoWaypointExecutorPool.isShutdown() || PhotoWaypointExecutorPool.isTerminated()) {
            // Bounded parallelism so one stalled photo/clue upload cannot serialize all others.
            PhotoWaypointExecutorPool = Executors.newFixedThreadPool(3);
        }
        return PhotoWaypointExecutorPool;
    }

    private static boolean IsTransientResponseCode(int responseCode) {
        return responseCode == 408 || responseCode == 429 || responseCode >= 500;
    }

    private static boolean isAcceptedErrorCode(CaltopoOp op) {
        if (op.acceptedErrorCodes == null) return false;
        for (int code : op.acceptedErrorCodes) {
            if (code == op.responseCode) return true;
        }
        return false;
    }

    private static boolean isQuietErrorCode(CaltopoOp op) {
        if (op.quietErrorCodes == null) return false;
        for (int code : op.quietErrorCodes) {
            if (code == op.responseCode) return true;
        }
        return false;
    }

    private static long RetryDelayMsecForAttempt(int attemptNum) {
        long expDelay = BASE_RETRY_DELAY_MS << Math.max(0, attemptNum - 1);
        expDelay = Math.min(expDelay, MAX_RETRY_DELAY_MS);
        long jitter = ThreadLocalRandom.current().nextLong(RETRY_JITTER_MAX_MS + 1);
        return expDelay + jitter;
    }

    private static boolean RetryAfterDelay(@NonNull String reason, int attemptNum) {
        if (attemptNum >= MAX_RETRY_ATTEMPTS) return false;
        long retryDelay = RetryDelayMsecForAttempt(attemptNum);
        CTInfo(TAG, String.format(Locale.US,
                "BgSendRequest(): transient %s (attempt %d/%d), retrying in %.3f seconds",
                reason, attemptNum, MAX_RETRY_ATTEMPTS, retryDelay / 1000.0));
        try {
            Thread.sleep(retryDelay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CTInfo(TAG, "BgSendRequest(): retry sleep interrupted");
            return false;
        }
    }

    /** Truncated, secret-scrubbed body for diagnosis. Never logs activation codes or signing keys. */
    private static String SafeResponseText(@Nullable String response) {
        if (response == null || response.isEmpty()) return "";
        String text = response.replaceAll("\\s+", " ").trim();
        text = text.replaceAll("(?i)(signature=)[^&\\s\"]+", "$1[redacted]");
        text = text.replaceAll("(?i)(\"(?:signature|secret|activation(?:Code)?|credentialSecret)\"\\s*:\\s*\")[^\"]*", "$1[redacted]\"");
        text = text.replaceAll("(?i)(activation(?:Code)?=)[^&\\s\"]+", "$1[redacted]");
        text = text.replaceAll("(?i)(session=)[^;\\s\"]+", "$1[redacted]");
        if (text.length() > 300) text = text.substring(0, 300) + "…";
        return text;
    }

    private static String ExceptionMessage(@NonNull Exception e) {
        String msg = e.getMessage();
        return msg == null ? e.getClass().getSimpleName() : msg;
    }

    private static final java.util.concurrent.ScheduledExecutorService PositionTimer =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private static final LatestPositionReports<CaltopoOp> PositionReports = new LatestPositionReports<>(
            task -> GetMainExecutorPool().execute(task),
            (task, delay) -> PositionTimer.schedule(task, delay, java.util.concurrent.TimeUnit.MILLISECONDS),
            () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()),
            CaltopoSession::BgSendRequest, CaltopoOp::discardPositionReport,
            () -> VideoThumbnailRefreshPolicy.INSTANCE.milliseconds(
                    VideoThumbnailRefreshPrefs.getSeconds(R2CApplication.getAppCtxt())));

    private static String positionReportKey(String deviceId) {
        return DomainAndPort + ":" + CaltopoClient.GetConnectKey().trim() + ":" + deviceId;
    }

    public static void CancelLiveTrackPoints(String deviceId) {
        PositionReports.cancel(positionReportKey(deviceId));
    }

    private static void SubmitRequest(@NonNull CaltopoOp op) {
        if (CaltopoFullMapReads.isFullMapRead(op.method.toString(), op.url)) {
            // Captured authorization is validated after waiting. Do not replay a
            // queued Team request against a newly selected server or credentials.
            final CaltopoCredentials credentials = Cred;
            final String domain = DomainAndPort;
            op.asyncFuture = GetFullMapReadExecutorPool().submit(() -> {
                if (op.personalAuthorization == null && (credentials != Cred || !java.util.Objects.equals(domain, DomainAndPort))) {
                    op.response = "Full map reload cancelled because the connection changed.";
                    op.setOperationIsDone(false);
                    return op;
                }
                return BgSendRequest(op);
            });
            return;
        }
        try {
            op.asyncFuture = GetMainExecutorPool().submit(() -> BgSendRequest(op));
        } catch (RejectedExecutionException e) {
            CTError(TAG, "SendRequest(): main executor rejected task, rebuilding pool" + " (" + e.getClass().getSimpleName() + ")");
            synchronized (CaltopoSession.class) {
                MainExecutorPool = null;
            }
            op.asyncFuture = GetMainExecutorPool().submit(() -> BgSendRequest(op));
        }
    }

    private static void SubmitPhotoRequest(@NonNull CaltopoOp op,
                                           @NonNull Callable<CaltopoOp> task) {
        try {
            op.asyncFuture = GetPhotoWaypointExecutorPool().submit(task);
        } catch (RejectedExecutionException e) {
            CTError(TAG, "AddPhotoMarker(): photo executor rejected task, rebuilding pool" + " (" + e.getClass().getSimpleName() + ")");
            synchronized (CaltopoSession.class) {
                PhotoWaypointExecutorPool = null;
            }
            op.asyncFuture = GetPhotoWaypointExecutorPool().submit(task);
        }
    }

    private static String Sign(CtsMethod_t method, String url, long expiresMsec,
                               String payload, CaltopoCredentials credentials) {
        try {
            // Construct the message
            String message = method + " " + url + "\n" + expiresMsec + "\n";
            if (payload != null && !payload.isEmpty()) {
                message += payload;
            }

            // Use android.util.Base64 for maximum compatibility across all Android versions
            // and to avoid Java 8 compatibility issues on older tablets.
            byte[] secretKey = android.util.Base64.decode(credentials.credentialSecret, android.util.Base64.DEFAULT);

            // Create a Mac instance with the HMAC-SHA256 algorithm
            Mac hmac = Mac.getInstance("HmacSHA256");
            SecretKeySpec keySpec = new SecretKeySpec(secretKey, "HmacSHA256");
            hmac.init(keySpec);

            // Generate the signature
            byte[] signatureBytes = hmac.doFinal(message.getBytes(StandardCharsets.UTF_8));

            // IMPORTANT: Use NO_WRAP to prevent the encoder from adding newlines
            // (which java.util.Base64 sometimes does for long strings)
            return android.util.Base64.encodeToString(signatureBytes, android.util.Base64.NO_WRAP);

        } catch (Exception e) {
            throw new RuntimeException("Error while generating HMAC signature", e);
        }
    }

	@NonNull
	private static String EncodeParm(@NonNull String key, @NonNull String val) {
        return key + "=" + Uri.encode(val);
	}

	@NonNull
    private static String EncodeParams(@NonNull Map<String,String> params) {
		StringBuilder paramString = new StringBuilder();
		for (Map.Entry<String,String> entry : params.entrySet()) {
            paramString
                    .append(entry.getKey())
					.append("=")
                    .append(Uri.encode(entry.getValue()))
					.append("&");
		}
		return paramString.substring(0, paramString.length()-1);
    }

	/** Path only. Query, signature, and secrets stay out of this line. Team position reports are omitted. */
	private static void logTransport(CaltopoOp op, int status, @NonNull String credential) {
		if (op.positionReport && "team".equals(credential)) return;
		CaltopoPersonalAccountConnection.logRequest(
				op.method == null ? "GET" : op.method.toString(),
				op.url == null ? "/" : op.url,
				status,
				credential);
	}

	static boolean personalCookieRequired(@NonNull CaltopoOp op) {
		if (op.personalAuthorization == null) return false;
		if (op.goNaked && CaltopoPersonalAccountConnection.usesSignedCredential(op.personalAuthorization.getToken())) {
			return false;
		}
		return true;
	}

	@NonNull
	private static String transportCredential(CaltopoOp op, @Nullable CaltopoCredentials personalSigned) {
		if (op.goNaked) {
			if (op.personalAuthorization != null
					&& CaltopoPersonalAccountConnection.usesSignedCredential(op.personalAuthorization.getToken())) {
				return "personal";
			}
			if (op.personalAuthorization != null) return "session";
			return "unsigned";
		}
		if (personalSigned != null) return "personal";
		if (op.personalAuthorization != null
				&& CaltopoPersonalAccountConnection.usesSignedCredential(op.personalAuthorization.getToken()))
			return "personal";
		if (op.personalAuthorization != null) return "session";
		return "team";
	}

	// this needs to be run in background thread to prevent blocking the app thread.
	private static CaltopoOp BgSendRequest(CaltopoOp op) {
        boolean goodResponse = false;
        final boolean fullMapRead = CaltopoFullMapReads.isFullMapRead(op.method.toString(), op.url);
        final CaltopoCredentials fullReadCredentials = Cred;
        final String fullReadDomain = DomainAndPort;
        if (!op.goNaked && op.personalAuthorization == null) {
            // Team-signed requests wait for this process's Tracker check-in (worker thread).
            String teamBlocked = TrackerStartupGate.awaitTeamAccess();
            if (teamBlocked != null) {
                op.response = teamBlocked;
                CTWarn(TAG, "BgSendRequest(): team CalTopo request held: " + teamBlocked);
                op.goodResponse = false;
                op.setOperationIsDone(false);
                return op;
            }
        }
        for (int attemptNum = 1; attemptNum <= (op.positionReport ? 1 : MAX_RETRY_ATTEMPTS); attemptNum++) {
            boolean loggedTransport = false;
            final boolean signedFullRead = op.personalAuthorization != null
                    && CaltopoPersonalAccountConnection.usesSignedCredential(op.personalAuthorization.getToken());
            try (FullMapReadLease fullRead = fullMapRead ? CaltopoFullMapReads.acquire(R2CApplication.getAppCtxt(), CaltopoFullMapReads.mapKey(op.personalAuthorization != null ? "https://caltopo.com" : "https://" + fullReadDomain, op.url), () -> op.asyncFuture != null && op.asyncFuture.isCancelled(), signedFullRead) : null) {
                if (Thread.currentThread().isInterrupted() || (op.asyncFuture != null && op.asyncFuture.isCancelled())) throw new InterruptedException();
                if (fullMapRead && op.personalAuthorization == null &&
                        (fullReadCredentials != Cred || !java.util.Objects.equals(fullReadDomain, DomainAndPort))) {
                    op.response = "Full map reload cancelled because the connection changed.";
                    break;
                }
                if (op.cleanupAuthorizationBound && (!java.util.Objects.equals(op.cleanupDomain, DomainAndPort) ||
                        (op.personalAuthorization == null && op.cleanupCredentials != Cred))) {
                    op.response = "Marker cleanup retained because the connection changed.";
                    break;
                }
                final CaltopoCredentials requestCredentials = op.cleanupAuthorizationBound ? op.cleanupCredentials : Cred;
                final String requestDomain = op.cleanupAuthorizationBound ? op.cleanupDomain : DomainAndPort;
                op.sentTimestampMsec = System.currentTimeMillis();
                long expires = op.sentTimestampMsec + DEFAULT_TIMEOUT_MS;
                String payloadString = (null == op.payload) ? "" : op.payload.toString();
                // Personal signed credentials are opt-in. A null decision keeps the cookie
                // path. A signed-account grant never falls through to that path or to Teams Cred.
                final PersonalSigningDecision personalDecision = (!op.goNaked && op.personalAuthorization != null)
                        ? CaltopoPersonalAccountConnection.signingForMap(
                                op.personalAuthorization.getAccountID(), op.personalAuthorization.getToken())
                        : null;
                if (personalDecision != null && personalDecision.failure != null) {
                    op.response = personalDecision.failure;
                    logTransport(op, 0, transportCredential(op, null));
                    break;
                }
                final CaltopoCredentials personalSigned = personalDecision == null ? null : personalDecision.credentials;

                // 1. Prepare Base Parameters
                Map<String, String> params = new HashMap<>();
                if (!op.goNaked && op.personalAuthorization == null) {
                    String signature = Sign(op.method, op.url, expires, payloadString, requestCredentials);
                    params.put("id", requestCredentials.credentialId);
                    params.put("expires", String.valueOf(expires));
                    params.put("signature", signature);
                } else if (personalSigned != null) {
                    String signature = CaltopoPersonalAccountConnection.sign(
                            op.method.toString(), op.url, expires, payloadString, personalSigned.credentialSecret);
                    params.put("id", personalSigned.credentialId);
                    params.put("expires", String.valueOf(expires));
                    params.put("signature", signature);
                }

                // 2. Build the URL and Request Body
                HttpUrl.Builder urlBuilder;
                if (op.goNaked) {
                    urlBuilder = HttpUrl.parse(op.url).newBuilder();
                } else {
                    urlBuilder = new HttpUrl.Builder()
                            .scheme("https")
                            .host(op.personalAuthorization != null ? "caltopo.com" : requestDomain.split(":")[0]) // Handle domain vs domain:port
                            .addPathSegments(op.url.startsWith("/") ? op.url.substring(1) : op.url);

                    // Port handling if present in DomainAndPort
                    if (op.personalAuthorization == null && requestDomain.contains(":")) {
                        urlBuilder.port(Integer.parseInt(requestDomain.split(":")[1]));
                    }
                }

                RequestBody requestBody = null;

                if (op.method == CtsMethod_t.POST && op.payload != null) {
                    // For Caltopo POSTs, the 'json' param contains the payload
                    params.put("json", payloadString);

                    FormBody.Builder formBuilder = new FormBody.Builder();
                    for (Map.Entry<String, String> entry : params.entrySet()) {
                        formBuilder.add(entry.getKey(), entry.getValue());
                    }
                    requestBody = formBuilder.build();
                } else {
                    // For GET/other, params go into the Query String
                    for (Map.Entry<String, String> entry : params.entrySet()) {
                        urlBuilder.addQueryParameter(entry.getKey(), entry.getValue());
                    }
                }

                HttpUrl finalUrl = urlBuilder.build();
                if (CaltopoClient.DebugLevel >= CaltopoClient.DebugLevelInfo) {
                    CTInfo(TAG, "Sending " + op);
                }

                // 3. Build and Execute Request
                Request.Builder requestBuilder = new Request.Builder()
                        .url(finalUrl)
                        .header("User-Agent", "RID2Caltopo/0.2")
                        .method(op.method.toString(), requestBody);

                OkHttpClient.Builder clientBuilder = MyOkHttpClient.newBuilder();
                if (op.callTimeoutSeconds > 0) {
                    int seconds = op.callTimeoutSeconds;
                    clientBuilder
                            .readTimeout(seconds, TimeUnit.SECONDS)
                            .writeTimeout(seconds, TimeUnit.SECONDS)
                            .callTimeout(seconds, TimeUnit.SECONDS);
                }
                OkHttpClient requestClient = clientBuilder.build();
                // Position reports authenticate with the connect key in the path. A signed
                // personal map has no browser cookie; asking the cookie probe throws before
                // the GET is sent and the live track never receives points.
                if (op.personalAuthorization != null && personalSigned == null && personalCookieRequired(op)) {
                    String cookie = CaltopoPersonalSession.cookie(op.personalAuthorization, op.goNaked
                            ? "/api/v1/map/" + op.personalAuthorization.getMapID() + "/since/0" : op.url);
                    if (!finalUrl.host().equals("caltopo.com") || !finalUrl.isHttps() || finalUrl.port() != 443)
                        throw new IllegalStateException("Personal session cannot be sent to another server");
                    if (!op.goNaked && !finalUrl.encodedPath().startsWith("/api/v1/map/" + op.personalAuthorization.getMapID() + "/") && CaltopoPersonalSession.mediaID(finalUrl.encodedPath()) == null
                            && !org.ncssar.rid2caltopo.coverage.MapCoveragePublisher.isCoveragePublishPath(finalUrl.encodedPath()))
                        throw new IllegalStateException("Personal request left the selected map");
                    if (!op.goNaked) requestBuilder.header("Cookie", cookie)
                            .header("Origin", "https://caltopo.com")
                            .header("Referer", "https://caltopo.com/m/" + op.personalAuthorization.getMapID());
                    requestClient = clientBuilder.followRedirects(false).followSslRedirects(false)
                            .addNetworkInterceptor(new PersonalSessionDispatchInterceptor(() -> {
                                CaltopoPersonalSession.requireValid(op.personalAuthorization, op.goNaked
                                        ? "/api/v1/map/" + op.personalAuthorization.getMapID() + "/since/0" : op.url);
                                return kotlin.Unit.INSTANCE;
                            })).build();
                } else if (personalSigned != null) {
                    if (!finalUrl.host().equals("caltopo.com") || !finalUrl.isHttps() || finalUrl.port() != 443)
                        throw new IllegalStateException("Personal account credential cannot be sent to another server");
                    if (!op.goNaked && !finalUrl.encodedPath().startsWith("/api/v1/map/" + op.personalAuthorization.getMapID() + "/")
                            && CaltopoPersonalSession.mediaID(finalUrl.encodedPath()) == null
                            && !org.ncssar.rid2caltopo.coverage.MapCoveragePublisher.isCoveragePublishPath(finalUrl.encodedPath()))
                        throw new IllegalStateException("Personal request left the selected map");
                    requestClient = clientBuilder.followRedirects(false).followSslRedirects(false).build();
                }
                if (Thread.currentThread().isInterrupted() || (op.asyncFuture != null && op.asyncFuture.isCancelled())) throw new InterruptedException();
                try (Response response = requestClient.newCall(requestBuilder.build()).execute()) {
                    op.responseCode = response.code();
                    loggedTransport = true;
                    logTransport(op, op.responseCode, transportCredential(op, personalSigned));
                    op.receivedTimestampMsec = System.currentTimeMillis();

                    // Response.body().string() handles the stream reading and closing automatically
                    op.response = (response.body() != null) ? response.body().string() : "";
                    op.serverResponseBody = op.response;

                    if (response.isSuccessful()) {
                        goodResponse = true;
                        if (fullRead != null) fullRead.succeeded();
                        if (!op.response.isEmpty()) {
                            try {
                                JSONObject responseJson = new JSONObject(op.response);
                                op.responseJson = responseJson.getJSONObject("result");
                                if (CaltopoClient.DebugLevel >= CaltopoClient.DebugLevelInfo) {
                                    CTInfo(TAG, "Completed " + op);
                                }
                            } catch (JSONException e) {
                                op.response = "CalTopo response could not be decoded.";
                                CTError(TAG, op.response);
                            }
                        }
                    } else if (isAcceptedErrorCode(op)) {
                        goodResponse = true;
                        op.response = "CalTopo object is already absent.";
                        CTInfo(TAG, "BgSendRequest() treating code " + op.responseCode + " as 'already gone'");
                    } else if (isQuietErrorCode(op)) {
                        // Expected probe miss (e.g. media not created yet). Leave goodResponse
                        // false so callers can POST-create; only suppress CaltopoOpFailed noise.
                        boolean personal = op.personalAuthorization != null;
                        op.response = CaltopoServerAvailability.message(op.responseCode, personal, false);
                        CTDebug(TAG, "BgSendRequest() expected probe code " + op.responseCode);
                    } else {
                        boolean personal = op.personalAuthorization != null;
                        boolean unavailable = CaltopoServerAvailability.isUnavailable(op.responseCode, false);
                        op.response = CaltopoServerAvailability.message(op.responseCode, personal, false);
                        CTError(TAG, "BgSendRequest() failed w/code " + op.responseCode + ":\n" + op.response);
                        Bundle eventParams = new Bundle();
                        eventParams.putInt("r2c_responseCode", op.responseCode);
                        eventParams.putString("r2c_response", op.response);
                        eventParams.putString("r2c_operation", op.toString());
                        eventParams.putString("r2c_method", op.method.toString());
                        CaltopoClient.CTEvent(TAG, "CaltopoOpFailed", eventParams);
                        // A failed full read must return to the UI. The 90s gate is not a retry timer.
                        if (fullMapRead && unavailable) break;
                        if (!op.positionReport && IsTransientResponseCode(op.responseCode)
                                && RetryAfterDelay("HTTP " + op.responseCode, attemptNum)) {
                            continue;
                        }
                    }
                    if (CaltopoClient.DebugLevel >= CaltopoClient.DebugLevelInfo) {
                        CTInfo(TAG, "BgSendRequest(): Normal Completion:\n  " + op);
                    }
                    break;
                }

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                op.response = "Full map reload cancelled.";
                break;
            } catch (UnknownHostException e) {
                if (!loggedTransport) logTransport(op, 0, transportCredential(op, null));
                op.response = "CalTopo hostname could not be resolved.";
                if (op.positionReport || !RetryAfterDelay("DNS lookup failure", attemptNum)) {
                    break;
                }
            } catch (IOException e) {
                if (!loggedTransport) logTransport(op, 0, transportCredential(op, null));
                boolean timedOut = e instanceof SocketTimeoutException;
                if (timedOut || fullMapRead) {
                    op.response = CaltopoServerAvailability.message(timedOut ? 0 : op.responseCode, op.personalAuthorization != null, true);
                    op.responseCode = timedOut ? 0 : op.responseCode;
                    CTError(TAG, op.response);
                    break;
                }
                op.response = "CalTopo request could not complete.";
                CTError(TAG, op.response);
                if (op.positionReport || !RetryAfterDelay("I/O exception", attemptNum)) {
                    break;
                }
            } catch (Exception e) {
                if (!loggedTransport) logTransport(op, 0, transportCredential(op, null));
                op.response = "CalTopo request authorization or processing failed.";
                CTError(TAG, op.response);
                break;
            }
        }

        op.goodResponse = goodResponse;
        // setOperationIsDone always marks the Future complete; the boolean is success,
        // not "done". Quiet probe misses (media GET 400/404) stay fail() so
        // PublishStoredPhoto can POST-create.
        op.setOperationIsDone(goodResponse);
        if (!goodResponse && op.responseCode > 0 && op.response.isEmpty()) {
            op.response = SafeResponseText(op.response);
        }
        return op;
    }

	// CaltopoSession Instance methods:

	/** posts message to the background executor pool and returns immediately.
	 *
	 * @param op This is the data structure used to keep track of each asynchronous
	 *   communication with caltopo.
	 *
	 * @param method This enum specifies the http operation see <CtsMethod_t></CtsMethod_t>
	 *
	 * @param url url suffix if goNaked false, otherwise the complete url to send to.
	 *
	 * @param payload The JSON structure to be sent as the payload.
	 *
	 * @param goNaked If true, then just perform simple http transfer.  If false, then
	 *                build a credentialed message based on the Caltopo API.
     */
    @NonNull
    private static CaltopoOp SendRequest(CaltopoOp op, CtsMethod_t method,
								  String url, JSONObject payload, boolean goNaked) {
        op.personalAuthorization = CaltopoPersonalSession.capture(url);
        op.goNaked = goNaked;
		op.method = method;
		op.url = url;
		op.payload = payload;
        // NOTE: only one bg thread to communicate w/caltopo - we are one of many users...
        SubmitRequest(op);
		return op;
    }

    /*** BgOp()
     *  Send BgSendRequest() directly (blocking):
     * @param method
     * @param urlEnd
     * @param payload
     * @param goNaked
     * @return Returns CaltopoOp.
     */
    @NonNull
    private static CaltopoOp BgOp(CtsMethod_t method, @NonNull String urlEnd, @Nullable JSONObject payload, boolean goNaked) {
        CaltopoOp op = new CaltopoOp(null);
        op.personalAuthorization = CaltopoPersonalSession.capture(urlEnd);
        op.goNaked = goNaked;
        op.method = method;
        op.url = urlEnd;
        op.payload = payload;
        BgSendRequest(op);
        return op;
    }

    /**
     * Blocking signed request for coverage GeoTIFF publishing (Map Sheet upload). Uses the same
     * credential selection and HMAC-SHA256 signing as every other request. Call off the UI thread.
     */
    @NonNull
    public static CaltopoOp BgCoverageRequest(@NonNull CtsMethod_t method, @NonNull String path,
                                              @Nullable JSONObject payload) {
        return BgOp(method, path, payload, false);
    }

    /**
     * Open/sync with the specified map.   If mapId is new, then a full
     * dump of the specified map is requested, otherwise only the changes
     * since the previous open/synch.
     *
     * @param mapNode contains the identifier for the map we want to interact with.
	 *
     * @param lastSyncTimestamp set to zero to bring in entire map.
	 *
     *
     * @return CaltopoOp responseJson on success will contain all the map info.
     *  User will likely check it to see if it needs anything.
     */
    static public CaltopoOp OpenMap(@NonNull CaltopoNode.MapNode mapNode, long lastSyncTimestamp, @Nullable Consumer<CaltopoOp> onComplete)
            throws RuntimeException {

        String mapIdIn = mapNode.getId();
        if (MapId != null && !mapIdIn.equals(MapId)) {
            CTDebug(TAG, "openMap(): changing mapId from " + MapId + " to " + mapIdIn);
        } else {
            String mapMsg = "openMap(): Setting mapid to " + mapIdIn;
            String mapOut = LogThrottle.emit("caltopo.openMap.mapid", mapMsg, 0L, true);
            if (mapOut != null) CTDebug(TAG, mapOut);
        }
        MapId = mapIdIn;

        // remove any update key delimiter:
        String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/since/" +
                Math.max(0, lastSyncTimestamp - 500);

        CaltopoOp op = new CaltopoOp(onComplete);
        return SendRequest(op, CtsMethod_t.GET, urlEnd, null, false);
    }

    /** Connection navigation may reuse a recent snapshot; explicit reloads still call OpenMap(..., 0). */
    @NonNull
    static public CaltopoOp OpenMapForConnection(@NonNull CaltopoNode.MapNode mapNode, @Nullable Consumer<CaltopoOp> onComplete) {
        MapId = mapNode.getId();
        final String path = CALTOPO_MAP_API_V1 + mapNode.getId() + "/since/0";
        final CaltopoCredentials credentials = Cred;
        final String domain = DomainAndPort;
        final CaltopoOp outer = new CaltopoOp(onComplete);
        outer.method = CtsMethod_t.GET;
        outer.url = path;
        outer.personalAuthorization = CaltopoPersonalSession.capture(path);
        final boolean personal = outer.personalAuthorization != null;
        final String openCredential = personal
                ? (CaltopoPersonalAccountConnection.usesSignedCredential(outer.personalAuthorization.getToken()) ? "personal" : "session")
                : "team";
        final String openAccount = "team".equals(openCredential)
                ? (credentials == null || credentials.teamId == null ? "" : credentials.teamId)
                : CaltopoPersonalSession.INSTANCE.getAccountID();
        CaltopoPersonalAccountConnection.logState("map open worker queued map=" + mapNode.getId()
                + " account=" + openAccount + " credential=" + openCredential
                + " grant=" + CaltopoPersonalAccountConnection.grantKind(personal ? outer.personalAuthorization.getToken() : null));
        final CaltopoMapSnapshots.Scope scope = new CaltopoMapSnapshots.Scope(
                personal ? "https://caltopo.com" : "https://" + domain, mapNode.getId(),
                personal || credentials == null ? null : credentials.teamId,
                personal || credentials == null ? null : credentials.credentialId,
                personal || credentials == null ? null : credentials.credentialSecret,
                personal ? outer.personalAuthorization.getToken() : null,
                personal ? CaltopoPersonalSession.INSTANCE.getGeneration() : 0L);
        final java.util.concurrent.atomic.AtomicBoolean openStarted = new java.util.concurrent.atomic.AtomicBoolean();
        outer.asyncFuture = StartupMapExecutorPool.submit(() -> {
            if (!openStarted.compareAndSet(false, true)) return outer;
            CaltopoPersonalAccountConnection.logState("map open worker started map=" + mapNode.getId()
                    + " credential=" + openCredential);
            Runnable validate = () -> {
                if (Thread.currentThread().isInterrupted() || outer.isCancelled()) throw new java.util.concurrent.CancellationException();
                // signed-account is an HMAC grant. The cookie probe only knows browser
                // sessions, and asking it rejects the open before any map request.
                if (personal && CaltopoPersonalAccountConnection.requiresCookieValidation(outer.personalAuthorization.getToken()))
                    CaltopoPersonalSession.requireValid(outer.personalAuthorization, path);
                else if (!personal && (credentials != Cred || !java.util.Objects.equals(domain, DomainAndPort)))
                    throw new IllegalStateException("Map connection changed.");
            };
            try {
                outer.responseJson = StartupMapSnapshots.read(scope, validate, cursor -> {
                    CaltopoOp read = new CaltopoOp(null);
                    read.method = CtsMethod_t.GET;
                    read.url = CALTOPO_MAP_API_V1 + mapNode.getId() + "/since/" + Math.max(0L, cursor - 500L);
                    read.personalAuthorization = outer.personalAuthorization;
                    read.asyncFuture = outer.asyncFuture;
                    if (!personal) {
                        // Bind the actual transport too: a server/profile switch
                        // between validation and dispatch cannot change its authority.
                        read.cleanupAuthorizationBound = true;
                        read.cleanupCredentials = credentials;
                        read.cleanupDomain = domain;
                    }
                    BgSendRequest(read);
                    outer.responseCode = read.responseCode;
                    outer.response = read.response;
                    outer.sentTimestampMsec = read.sentTimestampMsec;
                    outer.receivedTimestampMsec = read.receivedTimestampMsec;
                    if (!read.success() || read.responseJson == null) throw new IllegalStateException("Map request failed.");
                    return read.responseJson;
                });
                validate.run();
                outer.receivedTimestampMsec = System.currentTimeMillis();
                CaltopoPersonalAccountConnection.logState("map open finished map=" + mapNode.getId()
                        + " credential=" + openCredential + " code=" + outer.responseCode);
                outer.setOperationIsDone(true);
            } catch (Exception error) {
                CaltopoPersonalAccountConnection.logState("map open failed map=" + mapNode.getId()
                        + " credential=" + openCredential + " code=" + outer.responseCode
                        + " error=" + error.getClass().getSimpleName());
                if (outer.response == null || !outer.response.startsWith("CalTopo server unavailable")) {
                    outer.response = outer.responseCode == 401 || outer.responseCode == 403
                            ? CaltopoServerAvailability.message(outer.responseCode, personal, false)
                            : "Map could not load. Check your connection and map permissions, then retry.";
                }
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        Thread openWatch = new Thread(() -> {
            try {
                Thread.sleep(20_000L);
            } catch (InterruptedException ignored) {
                return;
            }
            if (openStarted.compareAndSet(false, true)) {
                CaltopoPersonalAccountConnection.logState("map open timed out before a request map=" + mapNode.getId()
                        + " credential=" + openCredential);
                outer.response = "Map open timed out before a request was sent.";
                outer.responseCode = 0;
                if (outer.asyncFuture != null) outer.asyncFuture.cancel(false);
                outer.setOperationIsDone(false);
            }
        }, "caltopo-map-open-watch");
        openWatch.setDaemon(true);
        openWatch.start();
        return outer;
    }

    /** Add a folder.
     * @param folderName - Label for the folder.
     * @param contentsVisible - determines if new objects added to folder will be visible.
     * @param contentLabelsVisible - determines if labels of new objects added to folder will be visible.
     * @return CaltopoOp on success and null if parsing/configuring args
     */
	@Nullable
    public static CaltopoOp AddFolder(@NonNull String folderName, boolean contentsVisible,
			boolean contentLabelsVisible, @Nullable Consumer<CaltopoOp> onComplete){
        if (null == MapId)
            throw new RuntimeException("AddFolder(): Map not specified - call OpenMap() first");

        if (folderName.isEmpty()) {
			CTError(TAG, "Folder name must be specified.");
			return null;
		}
		JSONObject prop = new JSONObject();
		JSONObject top = new JSONObject();
		String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/Folder";
		try {
			prop.put("class", "Folder");
			prop.put("title", folderName);
			prop.put("visible", contentsVisible);
			prop.put("labelVisible", contentLabelsVisible);
			top.put("type", "Feature");
			top.put("properties", prop);
            if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
                String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueFolderJson(
                        folderName, contentsVisible, contentLabelsVisible);
                if (rust != null) top = new JSONObject(rust);
            }
		} catch (Exception e) {
			CTError(TAG, "addFolder() raised." + " (" + e.getClass().getSimpleName() + ")");
			return null;
		}

		CaltopoOp op = new CaltopoOp(onComplete);
		return SendRequest(op, CtsMethod_t.POST, urlEnd, top, false);
    }


    /** AddLine() - add line to the session's selected map.
	 *
	 * @param pointArray - array of {lng,lat] arrays.
     * @param lineLabel - text label for line.
     * @param existingLineId - line ID - if already existing.
     * @param folderId - ID of the folder this line s/b created in.
     * @param description - Description text for line.
     * @return CaltopoOp on success and null if configuring/sending msg failed.
     */
    @NonNull
	public static CaltopoOp AddLine(@NonNull JSONArray pointArray, @NonNull String lineLabel, @Nullable String description,
                                    @Nullable String existingLineId, @Nullable String folderId,
                                    @Nullable CtLineProperty lineProp, @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("AddLine(): Map not specified - call OpenMap() first");

        if (0 == pointArray.length()) {
			CTError(TAG, "Can't add a line without any points");
			return null;
		}

		JSONObject prop = new JSONObject();
		JSONObject geometry = new JSONObject();
		JSONObject top = new JSONObject();
		String objid = "";
		if (lineProp == null) lineProp = CtLinePropertyDefault;
		try {
			prop.put("class", "Shape");
			prop.put("updated", System.currentTimeMillis());
			prop.put("title", lineLabel);
			prop.put("description", description);
			if (folderId != null && !folderId.isEmpty()) prop.put("folderId", folderId);
			prop.put("stroke-width", lineProp.width);
			prop.put("stroke-opacity", lineProp.opacity);
			prop.put("stroke", lineProp.color);
			prop.put("pattern", lineProp.pattern);

			geometry.put("type", "LineString");
			geometry.put("coordinates", pointArray);
			geometry.put("size", pointArray.length());

			if (existingLineId != null && !existingLineId.isEmpty()) {
				top.put("id", existingLineId);
				objid = "/" + existingLineId;
				geometry.put("incremental", "true");
			}
			top.put("type", "Feature");
			top.put("properties", prop);
			top.put("geometry", geometry);
		} catch (Exception e){
			CTError(TAG, "addLine() .put raised - for no apparent reason" + " (" + e.getClass().getSimpleName() + ")");
			return null;
		}
		String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/Shape" + objid;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.POST, urlEnd, top, false);
		return op;
    }

	@Nullable
	public static CaltopoOp AddMarker(double lat, double lng, @NonNull String markerTitle,
                                      @Nullable String symbol, @Nullable String folderId,
                                      @Nullable String existingMarkerId, @Nullable JSONObject extraProperties,
                                      @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("AddMarker(): Map not specified - call OpenMap() first");

        JSONObject prop = new JSONObject();
		JSONObject geometry = new JSONObject();
		JSONObject top = new JSONObject();
		String objid = "";
		try {
			prop.put("class", "Marker");
			prop.put("updated", System.currentTimeMillis());
			prop.put("title", markerTitle);
			prop.put("marker-color", "#FF0000");
			if (null == symbol || symbol.isEmpty()) symbol = "point";
			prop.put("marker-symbol", symbol);
			prop.put("marker-size", "1");
			prop.put("marker-visibility", "visible");
			if (folderId != null && !folderId.isEmpty()) {
				prop.put("folderId", folderId);
			}
			if (null != extraProperties) try {
                for (Iterator<String> it = extraProperties.keys(); it.hasNext(); ) {
                    String key = it.next();
                    prop.put(key, extraProperties.get(key));
                }
			} catch (Exception e) {
				CTError(TAG, "exception processing extraProperties." + " (" + e.getClass().getSimpleName() + ")");
			}
			JSONArray point = new JSONArray(String.format(Locale.US, "[%.7f,%.7f]", lng, lat));
			geometry.put("coordinates", point);
			geometry.put("type", "Point");

			top.put("type", "Feature");
			top.put("properties", prop);
			top.put("geometry", geometry);
			if (existingMarkerId != null && !existingMarkerId.isEmpty()) {
				top.put("id", existingMarkerId);
				objid = "/" + existingMarkerId;
			}
		} catch (Exception e) {
			CTError(TAG, "AddMarker() raised." + " (" + e.getClass().getSimpleName() + ")");
			return null;
		}
		String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/Marker" + objid;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.POST, urlEnd, top, false);
		return op;
	}

	@NonNull
	public static CaltopoOp DeleteShapeWithId(@NonNull String objId, @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("DeleteShapeWithId(): Map not specified - call OpenMap() first");

        String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/Shape/" + objId;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.DELETE, urlEnd, null, false);
		return op;
	}

	@NonNull
	public static CaltopoOp DeleteMarkerWithId(@NonNull String objId, @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("DeleteMarkerWithId(): Map not specified - call OpenMap() first");

        String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/Marker/" + objId;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.DELETE, urlEnd, null, false);
		return op;
	}

	@NonNull
	public static CaltopoOp DeleteLiveTrackWithId(@NonNull String objId, @Nullable Consumer<CaltopoOp> onComplete) {
        return DeleteLiveTrackWithId(objId, onComplete, (int[]) null);
    }

    public static CaltopoOp DeleteLiveTrackWithId(@NonNull String objId, @Nullable Consumer<CaltopoOp> onComplete,
                                                   int... acceptedErrorCodes) {
        if (null == MapId)
            throw new RuntimeException("DeleteLiveTrackWithId(): Map not specified - call OpenMap() first");

        String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/LiveTrack/" + objId;
		CaltopoOp op  = new CaltopoOp(onComplete);
        op.acceptedErrorCodes = acceptedErrorCodes;
		SendRequest(op, CtsMethod_t.DELETE, urlEnd, null, false);
		return op;
	}

	@NonNull
	public static CaltopoOp EditObjectWithId(@NonNull String objectType, @NonNull String objId,
                                             @NonNull JSONObject featureSet, @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("EditObjectWithId(): Map not specified - call OpenMap() first");

        String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/" + objectType + "/" + objId;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.POST, urlEnd, featureSet, false);
		return op;
	}

    public static CaltopoOp EditObjectOnMap(String mapId, String type, String id, JSONObject feature, Consumer<CaltopoOp> done) {
        CaltopoOp op = new CaltopoOp(done);
        SendRequest(op, CtsMethod_t.POST, CALTOPO_MAP_API_V1 + mapId + "/" + type + "/" + id, feature, false);
        return op;
    }

    public static java.util.function.BiFunction<String, Consumer<CaltopoOp>, CaltopoOp> PrepareMarkerCleanup(String mapId) {
        final String domain = DomainAndPort;
        final CaltopoCredentials credentials = Cred;
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture(CALTOPO_MAP_API_V1 + mapId + "/");
        return (id, done) -> DeleteMarkerOnMap(mapId, id, done, domain, credentials, personal);
    }

    /** Capture the archive destination and its authorization before deferred work begins. */
    public static java.util.function.BiFunction<JSONObject, Consumer<CaltopoOp>, CaltopoOp> PrepareArchivedTrackUpdate(String mapId, String trackId) {
        final String path = CALTOPO_MAP_API_V1 + mapId + "/Shape/" + trackId;
        final String domain = DomainAndPort;
        final CaltopoCredentials credentials = Cred;
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture(path);
        return (feature, done) -> {
            CaltopoOp op = new CaltopoOp(done);
            op.payload = feature;
            SendCleanupRequest(op, CtsMethod_t.POST, path, domain, credentials, personal);
            return op;
        };
    }

    public static CaltopoOp DeleteMarkerOnMap(String mapId, String id, Consumer<CaltopoOp> done) {
        return PrepareMarkerCleanup(mapId).apply(id, done);
    }

    private static void SendCleanupRequest(CaltopoOp op, CtsMethod_t method, String path,
            String domain, CaltopoCredentials credentials, CaltopoPersonalSession.Authorization personal) {
        op.cleanupAuthorizationBound = true; op.cleanupDomain = domain; op.cleanupCredentials = credentials;
        op.personalAuthorization = personal; op.method = method; op.url = path;
        SubmitRequest(op);
    }

    private static CaltopoOp DeleteMarkerOnMap(String mapId, String id, Consumer<CaltopoOp> done,
            String domain, CaltopoCredentials credentials, CaltopoPersonalSession.Authorization personal) {
        DeviceMarkerDeletePlan.Target target = DeviceMarkerDeletePlan.parseWire(id);
        String featureClass = target.getFeatureClass();
        String featureId = target.getId();
        if(!mapId.matches("[A-Za-z0-9_-]+") || !featureId.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException("Invalid marker cleanup target");
        if(!"Marker".equals(featureClass) && !"Shape".equals(featureClass)) featureClass = "Marker";
        final long beforeDelete = System.currentTimeMillis();
        if (beforeDelete <= 500L) throw new IllegalStateException("Clock unavailable; marker cleanup retained");
        CaltopoOp op=new CaltopoOp(deleted -> {
            int deleteCode = deleted.responseCode;
            deleted.markerCleanupDeleteCode = deleteCode;
            CaltopoMarkerCleanupPolicy.AfterDelete plan =
                    CaltopoMarkerCleanupPolicy.afterDelete(deleteCode, deleted.success());
            if (plan.getTerminal()) {
                deleted.goodResponse = plan.getSuccess();
                if (done != null) done.accept(deleted);
                return;
            }
            if (!plan.getNeedsVerify()) {
                if (done != null) done.accept(deleted);
                return;
            }
            // Require explicit absence evidence after DELETE 200 or inconclusive 400.
            final String absentId = featureId;
            CaltopoOp verification = new CaltopoOp(snapshot -> {
                boolean absent = snapshot.success()
                        && CaltopoMarkerVerification.confirmsAbsent(snapshot.responseJson, absentId);
                snapshot.markerCleanupDeleteCode = deleteCode;
                snapshot.goodResponse = CaltopoMarkerCleanupPolicy.afterVerify(absent);
                if (done != null) done.accept(snapshot);
            });
            SendCleanupRequest(verification,CtsMethod_t.GET,CALTOPO_MAP_API_V1+mapId+"/since/"+(beforeDelete-500L),domain,credentials,personal);
        });
        // 400 stays accepted so the HTTP layer does not fire CaltopoOpFailed; success still
        // requires absence verification above. 404 is treated as already-absent.
        op.acceptedErrorCodes=new int[]{400,404};
        SendCleanupRequest(op,CtsMethod_t.DELETE,CALTOPO_MAP_API_V1+mapId+"/"+featureClass+"/"+featureId,domain,credentials,personal);
        return op;
    }

    public static CaltopoOp DeleteLiveTrackOnMap(String mapId, String id, Consumer<CaltopoOp> done) {
        // End-of-flight archive and interrupted-track recovery both stop the same
        // LiveTrack. The second DELETE is the 400 that follows a successful 200.
        if (!CaltopoLiveTrackDeletes.claim(mapId, id)) {
            CaltopoPersonalAccountConnection.logState(
                    "live track delete already sent map=" + mapId + " id=" + id);
            CaltopoOp skipped = new CaltopoOp(done);
            skipped.method = CtsMethod_t.DELETE;
            skipped.url = CALTOPO_MAP_API_V1 + mapId + "/LiveTrack/" + id;
            skipped.responseCode = 200;
            skipped.response = "";
            long now = System.currentTimeMillis();
            skipped.sentTimestampMsec = now;
            skipped.receivedTimestampMsec = now;
            skipped.setOperationIsDone(true);
            return skipped;
        }
        CaltopoOp op = new CaltopoOp(result -> {
            if (!(result.success() || result.responseCode == 400 || result.responseCode == 404)) {
                CaltopoLiveTrackDeletes.release(mapId, id);
            }
            if (done != null) done.accept(result);
        });
        // CalTopo returns 400 for an absent LiveTrack after standalone upload.
        // Match Apple stopLiveTrack; this is limited to this DELETE operation.
        op.acceptedErrorCodes = new int[] {400, 404};
        SendRequest(op, CtsMethod_t.DELETE, CALTOPO_MAP_API_V1 + mapId + "/LiveTrack/" + id, null, false);
        return op;
    }

	@NonNull
	public static CaltopoOp StartLiveTrack(@NonNull String liveTrackId, @NonNull String deviceId, @NonNull String label,
                                           @Nullable String folderId, @Nullable String description,
                                           @Nullable CtLineProperty lineProp, @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("StartLiveTrack(): Map not specified - call OpenMap() first");
        JSONObject prop = new JSONObject();

		if (lineProp == null) lineProp = LiveTrackLineProp;
		JSONObject top = new JSONObject();
		try {
			prop.put("title", label);
			prop.put("stroke-width", lineProp.width);
			prop.put("stroke-opacity", lineProp.opacity);
			prop.put("stroke", lineProp.color);
			prop.put("pattern", lineProp.pattern);
            prop.put("marker-symbol", "icon-8T781R60-12-0.5-0.5-tf");
            prop.put("marker-size", 2);
			if (null != description && !description.isEmpty()) prop.put("descripion", description);
			prop.put("class", "LiveTrack");
			if (folderId != null && !folderId.isEmpty()) {
				prop.put("folderId", folderId);
			}
			prop.put("deviceId", liveTrackDeviceId(deviceId, CaltopoClient.GetConnectKey()));
            String zoneId = R2cRuntimeRegistry.getDefaultRuntime().getPeerCoordinator().localZoneId();
            if (zoneId != null && !zoneId.isEmpty()) {
                prop.put("r2cZoneId", zoneId);
            }

			top.put("id", liveTrackId);
			top.put("type", "Feature");
			top.put("properties", prop);
            if (org.ncssar.rid2caltopo.core.CoreFlags.clues && lineProp == LiveTrackLineProp) {
                String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueLiveTrackJson(
                        liveTrackId, label, folderId, description,
                        liveTrackDeviceId(deviceId, CaltopoClient.GetConnectKey()), zoneId);
                if (rust != null) top = new JSONObject(rust);
            }
		} catch (Exception e) {
			CTError(TAG, "startLiveTrack(): raised." + " (" + e.getClass().getSimpleName() + ")");
			return null;
		}

		String urlEnd = CALTOPO_MAP_API_V1 + MapId + "/LiveTrack/" + liveTrackId;
		CaltopoOp op = new CaltopoOp(onComplete);
		SendRequest(op, CtsMethod_t.POST, urlEnd, top, false);
		return op;
	}

    /***
     * FIXME: As of 6Feb, Caltopo now supports the following additional parameters:
     *      * aircraft:altitude (height above MSL in feet, if both elevation and altitude are specified, altitude wins)
     *      * aircraft:altitude_rate (rate of climb in ft/min)
     *      * aircraft:pitch (in degrees, positive is nose up)
     *      * aircraft:roll (posiitive is left wing up)
     *      * aircraft:gs (speed over the ground in knots)
     *      * aircraft:heading (direction the nose is pointing)
     *      * aircraft:track (direction of travel over the ground)
     *      * camera:azimuth (angle the camera is facing, degrees true north)
     *      * camera:tilt (up/down angle relative to horizon, -90 is straight down)
     *      * camera:fov_width (horizontal field of view in degrees)
     *      * camera:fov_height (vertical field of view in degrees)
     *      * camera:external_url (link to an external website showing the camera livestream)
     *      * camera:thumbnail_url (direct link to camera thumbnail image)
     * @param deviceId
     * @param lat
     * @param lng
     * @param eleMeters
     * @param onComplete
     * @return
     */

	@NonNull
	public static CaltopoOp AddLiveTrackPoint(@NonNull String deviceId,
									   double lat, double lng, double eleMeters,
                                       @Nullable CtDroneSpec.PositionTelemetry telemetry,
                                       @Nullable CaltopoCameraMetadata cameraMetadata,
                                       @Nullable Consumer<CaltopoOp> onComplete) {
        if (null == MapId)
            throw new RuntimeException("AddLiveTrackPoint(): Map not specified - call OpenMap() first");

		String latStr = String.format(Locale.US, "%.7f", lat);
		String lngStr = String.format(Locale.US, "%.7f", lng);
		Long ele = (long)eleMeters;
		String connectKey = CaltopoClient.GetConnectKey().trim();
		StringBuilder urlBuilder = new StringBuilder("https://" + (CaltopoPersonalSession.capture("") != null ? "caltopo.com" : DomainAndPort) +
				positionReportPath(connectKey) + "?" +
				EncodeParm("id", deviceId) + "&" +
				EncodeParm("lat", latStr) + "&" +
				EncodeParm("lng", lngStr) + "&" +
				EncodeParm("elevation", ele.toString()));
        JSONObject queryParameters = buildPositionQueryParameters(eleMeters, telemetry, cameraMetadata);
        appendPositionQueryParameters(urlBuilder, queryParameters);
        String url = urlBuilder.toString();

		CaltopoOp op = new CaltopoOp(onComplete);
		op.positionReport = true;
        op.personalAuthorization = CaltopoPersonalSession.capture(url);
        // The connect key in the path authorizes this GET. Query id is the device id,
        // so it must not be replaced with an HMAC credential id. A signed personal
        // grant is recorded for logging and must not be sent through the cookie probe.
        op.goNaked = true;
        op.method = positionReportMethod();
        op.url = url;
        PositionReports.submit(positionReportKey(deviceId), op);
		return op;
	}

    @NonNull
    static String positionReportPath(@Nullable String configuredConnectKey) {
        String connectKey = effectiveConnectKey(configuredConnectKey);
        try {
            String encoded = URLEncoder.encode(connectKey, StandardCharsets.UTF_8.name())
                    .replace("+", "%20");
            return "/api/v1/position/report/" + encoded;
        } catch (Exception error) {
            throw new IllegalArgumentException("Unable to encode CalTopo Connect Key", error);
        }
    }

    @NonNull
    static String effectiveConnectKey(@Nullable String configuredConnectKey) {
        String connectKey = configuredConnectKey == null ? "" : configuredConnectKey.trim();
        return connectKey.isEmpty() ? "DRONE" : connectKey;
    }

    @NonNull
    static String liveTrackDeviceId(@NonNull String deviceId,
                                    @Nullable String configuredConnectKey) {
        return String.format(Locale.US, "FLEET:%s-%s",
                effectiveConnectKey(configuredConnectKey), deviceId);
    }

    @NonNull
    static CtsMethod_t positionReportMethod() {
		return CtsMethod_t.GET;
    }

    @NonNull
    static JSONObject buildPositionQueryParameters(
            double aircraftAltitudeMeters,
            @Nullable CtDroneSpec.PositionTelemetry telemetry,
            @Nullable CaltopoCameraMetadata cameraMetadata) {
        JSONObject parameters = new JSONObject();
        try {
            if (Double.isFinite(aircraftAltitudeMeters)
                    && Double.compare(aircraftAltitudeMeters, INVALID_RID_ALTITUDE_METERS) != 0) {
                parameters.put("aircraft:altitude", Math.round(aircraftAltitudeMeters * FEET_PER_METER));
            }
            if (telemetry != null) {
                putFinite(parameters, "aircraft:altitude_rate", telemetry.aircraftAltitudeRateFpm);
                putFinite(parameters, "aircraft:gs", telemetry.aircraftGsKnots);
                putFinite(parameters, "aircraft:track", telemetry.aircraftTrackDeg);
            }
            if (cameraMetadata != null) {
                putString(parameters, "camera:external_url", cameraMetadata.externalUrl);
                putString(parameters, "camera:thumbnail_url", cameraMetadata.thumbnailUrl);
                putFinite(parameters, "camera:azimuth", cameraMetadata.azimuthDegrees);
                putFinite(parameters, "camera:tilt", cameraMetadata.tiltDegrees);
                putFinite(parameters, "camera:fov_width", cameraMetadata.horizontalFovDegrees);
                putFinite(parameters, "camera:fov_height", cameraMetadata.verticalFovDegrees);
            }
        } catch (Exception e) {
			CTError(TAG, "buildPositionQueryParameters() JSON put raised" + " (" + e.getClass().getSimpleName() + ")");
            return parameters;
        }
        return parameters;
    }

    @NonNull
    static String positionReportDiagnosticSummary(@NonNull JSONObject parameters) {
        String[] numericNames = {
                "aircraft:altitude",
                "aircraft:altitude_rate",
                "aircraft:gs",
                "aircraft:track",
                "camera:azimuth",
                "camera:tilt",
                "camera:fov_width",
                "camera:fov_height"
        };
        StringBuilder summary = new StringBuilder("positionReport(GET) fields:");
        for (String name : numericNames) {
            summary.append(' ').append(name).append('=');
            summary.append(parameters.has(name) ? parameters.opt(name) : "absent");
        }
        appendRedactedUrlSummary(summary, parameters, "camera:external_url");
        appendRedactedUrlSummary(summary, parameters, "camera:thumbnail_url");
        return summary.toString();
    }

    private static void appendRedactedUrlSummary(@NonNull StringBuilder summary,
                                                 @NonNull JSONObject parameters,
                                                 @NonNull String name) {
        String rawUrl = parameters.optString(name, "");
        summary.append(' ').append(name).append('=');
        if (rawUrl.isEmpty()) {
            summary.append("absent");
            return;
        }
        try {
            URI parsed = URI.create(rawUrl);
            summary.append("present(scheme=")
                    .append(parsed.getScheme() == null ? "missing" : parsed.getScheme())
                    .append(",host=")
                    .append(parsed.getHost() == null ? "missing" : parsed.getHost());
            if ("camera:thumbnail_url".equals(name)) {
                String rawQuery = parsed.getRawQuery();
                if (rawQuery != null && rawQuery.startsWith("timestamp=")) {
                    summary.append(",cacheBust=").append(rawQuery);
                } else {
                    summary.append(",cacheBust=missing");
                }
            }
            summary.append(')');
        } catch (IllegalArgumentException error) {
            summary.append("present(invalid-url)");
        }
    }

    private static void appendPositionQueryParameters(@NonNull StringBuilder urlBuilder,
                                                      @NonNull JSONObject parameters) {
        Iterator<String> keys = parameters.keys();
        while (keys.hasNext()) {
            String name = keys.next();
            Object value = parameters.opt(name);
            if (value != null) {
                urlBuilder.append("&").append(EncodeParm(name, value.toString()));
            }
        }
    }

    private static void putFinite(@NonNull JSONObject jo, @NonNull String key,
                                  @Nullable Double value) throws JSONException {
        if (value != null && Double.isFinite(value)) {
            jo.put(key, value);
        }
    }

    private static void putString(@NonNull JSONObject jo, @NonNull String key,
                                  @Nullable String value) throws JSONException {
        if (value != null && !value.isEmpty()) {
            jo.put(key, value);
        }
    }

    /*** CompressScaledBitmapAsJpeg()
     * Build a compressed copy of the input, optionally scaled down first.  The
     * result is rendered into a byte array in jpeg format.  N.B. this procedure can
     * block for seconds on a big image, so don't run it in the main app thread.
     *
     * @param bitmap      Required source bitmap is not molested.
     * @param quality     0-100, where 0 is max compression and 100 is max quality.
     * @param rdxPercent  Preserve aspect ratio, but scale down the source image by
     *                    specified percent.  Use <= 0.0 or >= 1.0 to preserve the
     *                    original image size. (i.e. 0.2 == 20% of original image).
     * @param pixWidth    Preserve aspect ratio, but make the resulting image this
     *                    many pixels wide.  Ignored if valid rdxPercent specified.
     */
    @Nullable
    private static byte[] CompressScaledBitmapAsJpeg(@NonNull Bitmap bitmap,
                                              int quality, double rdxPercent, int pixWidth) {
        int inWidth = bitmap.getWidth();
        int inHeight = bitmap.getHeight();
        int dstWidth, dstHeight;
        Bitmap sourceBitmap = bitmap;

        if (rdxPercent > .05 && rdxPercent < 1.0) {
            dstHeight = (int)round(rdxPercent * inHeight);
            dstWidth = (int)round(rdxPercent * inWidth);
        } else if (pixWidth <= 0) {
            dstWidth = inWidth;
            dstHeight = inHeight;
        } else {
            dstWidth = pixWidth;
            dstHeight = (int)round((float)inHeight/(float)inWidth * (float)pixWidth);
        }
        if (inWidth != dstWidth) {
            sourceBitmap = Bitmap.createScaledBitmap(sourceBitmap, dstWidth, dstHeight, true);
        }
        if (quality < 0) quality = 0;
        if (quality > 100) quality = 100;
        ByteArrayOutputStream oStream = new ByteArrayOutputStream();
        // Compress the bitmap to JPEG format with a specific quality
        sourceBitmap.compress(Bitmap.CompressFormat.JPEG, quality, oStream);
        byte[] byteArray = oStream.toByteArray();
        try {
            oStream.close();
        } catch (IOException e) {
            CTDebug(TAG, "bitmapAsCompressedJpeg(): compress raised.");
            return null;
        }
        return byteArray;
    }

    /***
     * Returns the response for the MapMediaObject on success, otherwise returns
     * the failed op response.
     *
     * FIXME: add support for the new Caltopo parameters in extraParameters:
     * starting with heading
     * aircraft:altitude (height above MSL in feet, if both elevation and altitude are specified, altitude wins)
     * aircraft:altitude_rate (rate of climb in ft/min)
     * aircraft:pitch (in degrees, positive is nose up)
     * aircraft:roll (posiitive is left wing up)
     * aircraft:gs (speed over the ground in knots)
     * aircraft:heading (direction the nose is pointing)
     * aircraft:track (direction of travel over the ground)

     * camera:azimuth (angle the camera is facing, degrees true north)
     * camera:tilt (up/down angle relative to horizon, -90 is straight down)
     * camera:fov_width (horizontal field of view in degrees)
     * camera:fov_height (vertical field of view in degrees)
     * camera:external_url (link to an external website showing the camera livestream)
     * camera:thumbnail_url (direct link to camera thumbnail image)
     *
     */
    static private CaltopoOp BgAttachPhotoToMarker(@NonNull String base64ImageRep,
                                                   double lat, double lng,
                                                   @NonNull String parentMarkerId,
                                                   @NonNull String title,
                                                   @Nullable String description,
                                                   @Nullable JSONObject extraParameters ) {
        CaltopoOp apOp = new CaltopoOp(null);
        String mediaId = UUID.randomUUID().toString();
                CTDebug(TAG, "BgAttachPhotoToMarker() parent: " + parentMarkerId);
        try {
            // create the backend media object:
            Util.SafeJSONObject creator = new Util.SafeJSONObject();
            creator.put("creator", Cred.teamId);
            Util.SafeJSONObject mediaPayload = new Util.SafeJSONObject();
            mediaPayload.put("properties", creator);
            String moUrl = CALTOPO_MEDIA_API_V1 + mediaId;
            CTDebug(TAG, "BgAttachPhotoToMarker() Step 1: Create backend media object: " + moUrl);
            CaltopoOp mediaOp = BgOp(CtsMethod_t.POST, moUrl, mediaPayload, false);
            if (mediaOp.fail())  return mediaOp;
            CTDebug(TAG, "BgAttachPhotoToMarker() backend media object created.");

            // upload the media data:
            JSONObject dataPayload = new JSONObject();
            dataPayload.put("creator", Cred.teamId);
            dataPayload.put("data", base64ImageRep);
            String dataUrl = moUrl + "/data";
            CTDebug(TAG, "BgAttachPhotoToMarker() Step 2: Upload media: " + dataUrl);
            CaltopoOp dataOp = BgOp(CtsMethod_t.POST, dataUrl, dataPayload, false);
            if (dataOp.fail()) return dataOp;
            CTDebug(TAG, "BgAttachPhotoToMarker() media uploaded w/o error.");

            // Attach the data to the parent marker:
            JSONObject prop = new JSONObject();
            prop.put("title", title);
            prop.put("parentId", "Marker:" + parentMarkerId);
            prop.put("backendMediaId", mediaId);
            prop.put("heading", JSONObject.NULL);
            prop.put("class", "MapMediaObject");
            if (null != description) prop.put("description", description);
            prop.put("marker-symbol", "aperture");
            prop.put("marker-color", "#FF00FF");
            prop.put("marker-size", 1);
            prop.put("created", System.currentTimeMillis());
            JSONObject geo = new JSONObject();
            geo.put("type", "Point");
            JSONArray pts = new JSONArray();
            pts.put(lng); pts.put(lat);
            geo.put("coordinates", pts);
            JSONObject moPayload = new JSONObject();
            moPayload.put("type", "Feature");
            moPayload.put("geometry", geo);
            moPayload.put("properties", prop);
            String linkUrl = CALTOPO_MAP_API_V1 + MapId + "/MapMediaObject";
            CTDebug(TAG, "BgAttachPhotoToMarker() Step 3: Attach to parent: " + moUrl);
            CaltopoOp moOp = BgOp(CtsMethod_t.POST, linkUrl, moPayload, false);
            if (moOp.fail()) return moOp;
            CTDebug(TAG, "BgAttachPhotoToMarker() All operations completed w/o error.");
            return moOp;

        } catch (JSONException e) {
            String resp = "BgAttachPhotoToMarker(): error sending message(s)";
            CTError(TAG, "CalTopo photo request could not complete.");
            apOp.response = resp;
            apOp.setOperationIsDone(false);
            return apOp;
        }
    }

    private static void ArchiveJpeg(byte[] bytes, @NonNull String markerTitle) {
        Context ctxt = R2CApplication.getAppCtxt();
        DocumentFile todaysArchiveDir = GetTodaysTrackDir();
        if (null == ctxt || null == todaysArchiveDir) {
            CTError(TAG, "ArchiveJpeg(): missing required context.");
            return;
        }
        String JPEG_MIME_TYPE = "image/jpeg";
        SimpleDateFormat sdf = new SimpleDateFormat("ddMMMyyyy-HHmmss", Locale.US);
        String timeStr = sdf.format(new Date());
// FIXME: The .replaceAll() hangs on android 10
//        String capitalized = String.valueOf(Pattern.compile("\\b(\\w)")
//                .matcher(markerTitle)
//                .replaceAll(m -> m.group().toUpperCase()));
//        String filename = capitalized.replaceAll("[^a-zA-Z0-9-]+", "") + "_" + timeStr +".jpeg";
        String filename = markerTitle.replaceAll("[^a-zA-Z0-9-]+", "") + "_" + timeStr +".jpeg";
        try {
            DocumentFile jpegFile = todaysArchiveDir.createFile(JPEG_MIME_TYPE, filename);
            ContentResolver resolver = ctxt.getContentResolver();
            OutputStream outputStream = resolver.openOutputStream(jpegFile.getUri());
            outputStream.write(bytes);
            outputStream.flush();
            outputStream.close();
            CTDebug(TAG, "ArchiveJpeg() Wrote:" + filename);
        } catch (Exception e) {
            CTError(TAG, "ArchiveJpeg() Not able to write jpeg file: " + filename);
        }
    }

    // Each stage uses the authorization captured for this clue, never the current account by accident.
    private static CaltopoOp PhotoOp(CaltopoPersonalSession.Authorization personal, String credentialKey,
            CtsMethod_t method, String path, JSONObject payload, boolean naked) {
        return PhotoOp(personal, credentialKey, method, path, payload, naked, null,
                CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, null);
    }

    private static CaltopoOp PhotoOp(CaltopoPersonalSession.Authorization personal, String credentialKey,
            CtsMethod_t method, String path, JSONObject payload, boolean naked, int[] quietErrorCodes) {
        return PhotoOp(personal, credentialKey, method, path, payload, naked, quietErrorCodes,
                CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, null);
    }

    private static CaltopoOp PhotoOp(CaltopoPersonalSession.Authorization personal, String credentialKey,
            CtsMethod_t method, String path, JSONObject payload, boolean naked, int[] quietErrorCodes,
            int callTimeoutSeconds) {
        return PhotoOp(personal, credentialKey, method, path, payload, naked, quietErrorCodes,
                callTimeoutSeconds, null);
    }

    private static CaltopoOp PhotoOp(CaltopoPersonalSession.Authorization personal, String credentialKey,
            CtsMethod_t method, String path, JSONObject payload, boolean naked, int[] quietErrorCodes,
            int callTimeoutSeconds, @Nullable String stepName) {
        if (!java.util.Objects.equals(personal, CaltopoPersonalSession.capture("")) ||
            (personal == null && (Cred == null || !credentialKey.equals(Cred.teamId))))
            throw new IllegalStateException("Clue upload paused: original credentials are no longer selected");
        int timeoutSeconds = callTimeoutSeconds > 0
                ? callTimeoutSeconds : CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS;
        CaltopoOp op = new CaltopoOp(null);
        op.personalAuthorization = personal;
        op.goNaked = naked;
        op.method = method;
        op.url = path;
        op.payload = payload;
        op.quietErrorCodes = quietErrorCodes;
        op.callTimeoutSeconds = timeoutSeconds;
        long startedAt = System.currentTimeMillis();
        PhotoExchangeForTesting exchange = photoExchangeForTesting;
        if (exchange != null) {
            exchange.apply(op);
        } else {
            BgSendRequest(op);
        }
        long elapsedMs = System.currentTimeMillis() - startedAt;
        // Probe misses stay fail() with their HTTP code. Only acknowledged successes need an ok envelope.
        if (op.success()) {
            String body = op.response == null ? "" : op.response;
            try {
                JSONObject envelope = new JSONObject(body);
                if (!"ok".equals(envelope.optString("status")) || envelope.has("error")) throw new JSONException("Invalid response");
            } catch (JSONException error) {
                // Preserve the server body for diagnosis; callers may still recover when the
                // Marker already exists and only media/link remain.
                CTDebug(TAG, "PhotoOp() unexpected envelope method=" + method + " path=" + path +
                        " http=" + op.responseCode + " body=" + SafeResponseText(body));
                op.responseCode = 502;
                op.response = body.isEmpty()
                        ? "Photo upload was not acknowledged; retained for retry."
                        : body;
                op.setOperationIsDone(false);
            }
        }
        if (!op.success()) {
            boolean quiet = false;
            if (quietErrorCodes != null) {
                for (int code : quietErrorCodes) {
                    if (code == op.responseCode) { quiet = true; break; }
                }
            }
            if (!quiet) {
                String step = stepName != null ? stepName : "clue-request";
                CluePhotoUploadPolicy.recordClueStepFailure(
                        step, method.name(), path, elapsedMs, timeoutSeconds);
            }
        }
        return op;
    }

    /** Path with map id retained; UUID feature/media ids and query keys/signatures scrubbed. */
    static String pathTemplateForLog(@Nullable String path) {
        return CluePhotoUploadPolicy.cluePathForLog(path);
    }

    /** Unit tests observe the call without sending the photo. */
    public interface StoredPhotoProbe {
        void onPublish(String mapId, String teamId, String markerId);
    }
    @androidx.annotation.Nullable private static volatile StoredPhotoProbe storedPhotoProbeForTesting;

    public static void setStoredPhotoProbeForTesting(@androidx.annotation.Nullable StoredPhotoProbe probe) {
        storedPhotoProbeForTesting = probe;
    }

    /** Unit tests script each PhotoOp HTTP exchange without contacting CalTopo. */
    public interface PhotoExchangeForTesting {
        void apply(@NonNull CaltopoOp op);
    }
    @androidx.annotation.Nullable private static volatile PhotoExchangeForTesting photoExchangeForTesting;

    public static void setPhotoExchangeForTesting(@androidx.annotation.Nullable PhotoExchangeForTesting exchange) {
        photoExchangeForTesting = exchange;
    }

    /**
     * Edit an existing photo-clue Marker position (same id). Does not re-upload media.
     * Used for marker-only repairs (lost photo / folder move). Geometry edits that must keep
     * the linked MapMediaObject aligned use {@link #UpdateStoredPhotoGeometry}.
     */
    public static CaltopoOp UpdateStoredPhotoMarker(String mapId, String teamId, String markerId,
            double lat, double lng, String title, String description, String folderId,
            long createdAt, Consumer<CaltopoOp> done) {
        CTDebug(TAG, "UpdateStoredPhotoMarker() start mapId='" + mapId + "' teamId='" + teamId +
                "' markerId='" + markerId + "' folderId='" + folderId + "'");
        CaltopoOp outer = new CaltopoOp(done);
        StoredPhotoProbe probe = storedPhotoProbeForTesting;
        if (probe != null) {
            probe.onPublish(mapId, teamId, markerId);
            outer.responseCode = 200;
            outer.response = "test-probe-update";
            outer.setOperationIsDone(true);
            return outer;
        }
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        SubmitPhotoRequest(outer, () -> {
            try {
                CaltopoOp result = postStoredPhotoMarker(personal, teamId, mapId, markerId, lat, lng,
                        title, description, folderId, createdAt);
                outer.responseCode = result.responseCode;
                outer.response = result.response;
                CTDebug(TAG, "UpdateStoredPhotoMarker() result markerId='" + markerId + "' success=" +
                        result.success() + " code=" + result.responseCode);
                outer.setOperationIsDone(result.success());
            } catch (Exception error) {
                outer.response = error.getMessage();
                CTDebug(TAG, "UpdateStoredPhotoMarker() result markerId='" + markerId +
                        "' success=false error=" + error.getMessage());
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        return outer;
    }

    /**
     * Edit Marker and MapMediaObject to the same Point. Does not re-upload media bytes.
     * Fails when the media link is missing so deferred refine can retry after publish.
     *
     * @param linkIdOverride blank uses {@link #defaultStoredPhotoLinkId}
     */
    public static CaltopoOp UpdateStoredPhotoGeometry(String mapId, String teamId, String markerId,
            @Nullable String linkIdOverride, double lat, double lng, String title, String description,
            String folderId, long createdAt, Consumer<CaltopoOp> done) {
        CTDebug(TAG, "UpdateStoredPhotoGeometry() start mapId='" + mapId + "' teamId='" + teamId +
                "' markerId='" + markerId + "'");
        CaltopoOp outer = new CaltopoOp(done);
        StoredPhotoProbe probe = storedPhotoProbeForTesting;
        if (probe != null) {
            probe.onPublish(mapId, teamId, markerId);
            outer.responseCode = 200;
            outer.response = "test-probe-geometry";
            outer.setOperationIsDone(true);
            return outer;
        }
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        SubmitPhotoRequest(outer, () -> {
            try {
                String linkId = (linkIdOverride != null && !linkIdOverride.isEmpty())
                        ? linkIdOverride : defaultStoredPhotoLinkId(markerId);
                CaltopoOp marker = postStoredPhotoMarker(personal, teamId, mapId, markerId, lat, lng,
                        title, description, folderId, createdAt);
                if (!marker.success()) {
                    outer.responseCode = marker.responseCode;
                    outer.response = marker.response;
                    outer.setOperationIsDone(false);
                    return outer;
                }
                CaltopoOp existingLink = PhotoOp(personal, teamId, CtsMethod_t.GET,
                        CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId, null, false,
                        new int[] {400, 404}, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-get");
                if (!existingLink.success()) {
                    outer.responseCode = existingLink.responseCode == 0 ? 404 : existingLink.responseCode;
                    outer.response = "link-missing";
                    CTDebug(TAG, "UpdateStoredPhotoGeometry() link missing markerId='" + markerId + "'");
                    outer.setOperationIsDone(false);
                    return outer;
                }
                JSONObject linkProps = CluePhotoGeometrySync.copyProperties(existingLink.responseJson);
                JSONObject geometry = CluePhotoGeometrySync.pointGeometry(lat, lng);
                JSONObject linkFeature = new JSONObject()
                        .put("id", linkId)
                        .put("type", "Feature")
                        .put("geometry", geometry)
                        .put("properties", linkProps);
                CaltopoOp link = PhotoOp(personal, teamId, CtsMethod_t.POST,
                        CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId, linkFeature, false,
                        null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-geometry");
                outer.responseCode = link.responseCode;
                outer.response = link.response;
                CTDebug(TAG, "UpdateStoredPhotoGeometry() result markerId='" + markerId +
                        "' success=" + link.success() + " code=" + link.responseCode);
                outer.setOperationIsDone(link.success());
            } catch (Exception error) {
                outer.response = error.getMessage();
                CTDebug(TAG, "UpdateStoredPhotoGeometry() result markerId='" + markerId +
                        "' success=false error=" + error.getMessage());
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        return outer;
    }

    /**
     * When Marker and MapMediaObject Points differ by more than ~1 m, POST the link with the
     * Marker's geometry (properties preserved). Never touches /media/data.
     * Response "repaired" or "aligned"; success when no further action is needed or repair POSTed.
     */
    public static CaltopoOp RepairDriftedStoredPhotoLink(String mapId, String teamId, String markerId,
            @Nullable String linkIdOverride, Consumer<CaltopoOp> done) {
        CTDebug(TAG, "RepairDriftedStoredPhotoLink() start mapId='" + mapId + "' teamId='" + teamId +
                "' markerId='" + markerId + "'");
        CaltopoOp outer = new CaltopoOp(done);
        StoredPhotoProbe probe = storedPhotoProbeForTesting;
        if (probe != null) {
            probe.onPublish(mapId, teamId, markerId);
            outer.responseCode = 200;
            outer.response = "aligned";
            outer.setOperationIsDone(true);
            return outer;
        }
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        SubmitPhotoRequest(outer, () -> {
            try {
                String linkId = (linkIdOverride != null && !linkIdOverride.isEmpty())
                        ? linkIdOverride : defaultStoredPhotoLinkId(markerId);
                CaltopoOp marker = PhotoOp(personal, teamId, CtsMethod_t.GET,
                        CALTOPO_MAP_API_V1 + mapId + "/Marker/" + markerId, null, false,
                        new int[] {400, 404}, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "marker-get");
                CaltopoOp link = PhotoOp(personal, teamId, CtsMethod_t.GET,
                        CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId, null, false,
                        new int[] {400, 404}, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-get");
                if (!marker.success() || !link.success()) {
                    outer.responseCode = 404;
                    outer.response = "parts-missing";
                    outer.setOperationIsDone(false);
                    return outer;
                }
                double[] markerLL = CluePhotoGeometrySync.pointLatLng(marker.responseJson);
                double[] linkLL = CluePhotoGeometrySync.pointLatLng(link.responseJson);
                if (markerLL == null || linkLL == null) {
                    outer.responseCode = 200;
                    outer.response = "aligned";
                    outer.setOperationIsDone(true);
                    return outer;
                }
                if (!CluePhotoGeometrySync.needsRepair(markerLL[0], markerLL[1], linkLL[0], linkLL[1])) {
                    outer.responseCode = 200;
                    outer.response = "aligned";
                    outer.setOperationIsDone(true);
                    return outer;
                }
                JSONObject linkProps = CluePhotoGeometrySync.copyProperties(link.responseJson);
                JSONObject geometry = CluePhotoGeometrySync.pointGeometry(markerLL[0], markerLL[1]);
                JSONObject linkFeature = new JSONObject()
                        .put("id", linkId)
                        .put("type", "Feature")
                        .put("geometry", geometry)
                        .put("properties", linkProps);
                CaltopoOp repaired = PhotoOp(personal, teamId, CtsMethod_t.POST,
                        CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId, linkFeature, false,
                        null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-geometry");
                outer.responseCode = repaired.responseCode;
                if (repaired.success()) {
                    outer.response = "repaired";
                    CTInfo(TAG, "Clue photo geometry repaired id=" + markerId);
                    outer.setOperationIsDone(true);
                } else {
                    outer.response = repaired.response;
                    outer.setOperationIsDone(false);
                }
            } catch (Exception error) {
                outer.response = error.getMessage();
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        return outer;
    }

    private static CaltopoOp postStoredPhotoMarker(
            CaltopoPersonalSession.Authorization personal, String teamId, String mapId, String markerId,
            double lat, double lng, String title, String description, String folderId, long createdAt)
            throws Exception {
        JSONObject geometry = CluePhotoGeometrySync.pointGeometry(lat, lng);
        JSONObject props = new JSONObject().put("class", "Marker").put("title", title)
            .put("description", description).put("created", createdAt).put("updated", System.currentTimeMillis())
            .put("marker-symbol", "Drone").put("marker-color", "#FF0000")
            .put("marker-size", "1").put("marker-visibility", "visible");
        if (folderId != null && !folderId.trim().isEmpty()) {
            props.put("folderId", folderId);
        }
        JSONObject marker = new JSONObject().put("id", markerId).put("type", "Feature")
                .put("geometry", geometry).put("properties", props);
        return PhotoOp(personal, teamId, CtsMethod_t.POST,
                CALTOPO_MAP_API_V1 + mapId + "/Marker/" + markerId, marker, false);
    }

    /**
     * One accuracy-ring Shape. Same signed POST as a stored photo marker
     * ({@link #PhotoOp}): personal or team credentials, blocking on the photo lane.
     * Path is {@code /api/v1/map/<mapId>/Shape/<ringId>}. The feature is not the clue marker.
     */
    public static CaltopoOp PostAccuracyRing(String mapId, String teamId, String ringId, JSONObject feature) {
        CTDebug(TAG, "PostAccuracyRing() start mapId='" + mapId + "' teamId='" + teamId + "' ringId='" + ringId + "'");
        StoredPhotoProbe probe = storedPhotoProbeForTesting;
        if (probe != null) {
            probe.onPublish(mapId, teamId, ringId);
            CaltopoOp outer = new CaltopoOp(null);
            outer.responseCode = 200;
            outer.response = "test-probe";
            outer.setOperationIsDone(true);
            return outer;
        }
        CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        return PhotoOp(personal, teamId, CtsMethod_t.POST,
                CALTOPO_MAP_API_V1 + mapId + "/Shape/" + ringId, feature, false,
                null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "ring-post");
    }

    /**
     * Probe Marker + media readiness + MapMediaObject. Success only when all three are present.
     * Marker-only or link-only must not clear pending — the caller completes missing parts.
     * Response body is "marker=ok|missing media=ok|missing link=ok|missing".
     */
    public static CaltopoOp ReconcileStoredPhoto(String mapId, String teamId, String markerId,
            String linkId, Consumer<CaltopoOp> done) {
        return ReconcileStoredPhoto(mapId, teamId, markerId, linkId, null, done);
    }

    public static CaltopoOp ReconcileStoredPhoto(String mapId, String teamId, String markerId,
            String linkId, @Nullable String mediaIdOverride, Consumer<CaltopoOp> done) {
        CTDebug(TAG, "ReconcileStoredPhoto() start mapId='" + mapId + "' teamId='" + teamId +
                "' markerId='" + markerId + "'");
        CaltopoOp outer = new CaltopoOp(done);
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        SubmitPhotoRequest(outer, () -> {
            try {
                String mediaId = (mediaIdOverride != null && !mediaIdOverride.isEmpty())
                        ? mediaIdOverride : defaultStoredPhotoMediaId(markerId);
                String mediaOwner = personal != null ? personal.getMediaOwnerID() : teamId;
                if ((mediaOwner == null || mediaOwner.isEmpty()) && teamId != null
                        && teamId.startsWith("personal:")) {
                    mediaOwner = teamId.substring("personal:".length()).trim();
                }
                CaltopoOp marker = PhotoOp(personal, teamId, CtsMethod_t.GET,
                        CALTOPO_MAP_API_V1 + mapId + "/Marker/" + markerId, null, false, new int[] {400, 404},
                        CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "marker-get");
                boolean markerOk = marker.success();
                boolean mediaOk = false;
                CaltopoOp media = PhotoOp(personal, teamId, CtsMethod_t.GET, CALTOPO_MEDIA_API_V1 + mediaId,
                        null, false, new int[] {400, 404},
                        CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "media-get");
                if (media.success()) {
                    mediaOk = CaltopoPhotoMediaState.isReady(media.responseJson, mediaId, mediaOwner);
                }
                boolean linkOk = false;
                if (linkId != null && !linkId.isEmpty()) {
                    CaltopoOp link = PhotoOp(personal, teamId, CtsMethod_t.GET,
                            CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId, null, false,
                            new int[] {400, 404}, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-get");
                    linkOk = link.success();
                }
                String parts = "marker=" + (markerOk ? "ok" : "missing")
                        + " media=" + (mediaOk ? "ok" : "missing")
                        + " link=" + (linkOk ? "ok" : "missing");
                outer.response = parts;
                if (markerOk && mediaOk && linkOk) {
                    outer.responseCode = 200;
                    CTInfo(TAG, "Clue reconcile parts " + parts);
                    CTInfo(TAG, "Clue upload reconciled id=" + markerId + " featureId=" + markerId);
                    outer.setOperationIsDone(true);
                } else if (markerOk || mediaOk || linkOk) {
                    // Partial presence: caller must complete missing parts before clearing pending.
                    outer.responseCode = 409;
                    CTInfo(TAG, "Clue reconcile parts " + parts);
                    outer.setOperationIsDone(false);
                } else {
                    outer.responseCode = marker.responseCode;
                    outer.setOperationIsDone(false);
                }
            } catch (Exception error) {
                outer.response = error.getMessage();
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        return outer;
    }

    private static JSONObject clueMediaPayload(String mediaOwner) throws Exception {
        if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
            String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueMediaJson(mediaOwner);
            if (rust != null) return new JSONObject(rust);
        }
        return new JSONObject().put("properties", new JSONObject().put("creator", mediaOwner));
    }

    private static JSONObject clueMediaDataPayload(String mediaOwner, byte[] jpeg) throws Exception {
        String encoded = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP);
        // Unit tests stub android.util.Base64 and get null. Keep the shared-core call non-null.
        if (encoded == null) encoded = java.util.Base64.getEncoder().encodeToString(jpeg);
        if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
            String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueMediaDataJson(mediaOwner, encoded);
            if (rust != null) return new JSONObject(rust);
        }
        return new JSONObject().put("creator", mediaOwner).put("data", encoded);
    }

    /** Deterministic media id for a clue marker (override stored on the record when regenerated). */
    public static String defaultStoredPhotoMediaId(String markerId) {
        if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
            String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueMediaId(markerId);
            if (rust != null) return rust;
        }
        return UUID.nameUUIDFromBytes((markerId + ":media").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** Deterministic MapMediaObject id for a clue marker. */
    public static String defaultStoredPhotoLinkId(String markerId) {
        if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
            String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueLinkId(markerId);
            if (rust != null) return rust;
        }
        return UUID.nameUUIDFromBytes((markerId + ":link").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    public static CaltopoOp PublishStoredPhoto(String mapId, String teamId, String markerId,
            double lat, double lng, String title, String description, String folderId,
            long createdAt, byte[] jpeg, Consumer<CaltopoOp> done) {
        return PublishStoredPhoto(mapId, teamId, markerId, lat, lng, title, description, folderId,
                createdAt, jpeg, null, null, done);
    }

    /**
     * @param mediaIdOverride optional; blank uses {@link #defaultStoredPhotoMediaId}
     * @param linkIdOverride optional; blank uses {@link #defaultStoredPhotoLinkId}
     */
    public static CaltopoOp PublishStoredPhoto(String mapId, String teamId, String markerId,
            double lat, double lng, String title, String description, String folderId,
            long createdAt, byte[] jpeg, @Nullable String mediaIdOverride, @Nullable String linkIdOverride,
            Consumer<CaltopoOp> done) {
        CTDebug(TAG, "PublishStoredPhoto() start mapId='" + mapId + "' teamId='" + teamId +
                "' markerId='" + markerId + "' folderId='" + folderId +
                "' bytes=" + (jpeg == null ? 0 : jpeg.length));
        CaltopoOp outer = new CaltopoOp(done);
        StoredPhotoProbe probe = storedPhotoProbeForTesting;
        if (probe != null) {
            probe.onPublish(mapId, teamId, markerId);
            outer.responseCode = 200;
            outer.response = "test-probe";
            outer.setOperationIsDone(true);
            CTDebug(TAG, "PublishStoredPhoto() result markerId='" + markerId + "' success=true code=200");
            return outer;
        }
        final CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        SubmitPhotoRequest(outer, () -> {
            CaltopoOp result;
            try {
                String mediaOwner = personal != null ? personal.getMediaOwnerID() : teamId;
                if ((mediaOwner == null || mediaOwner.isEmpty()) && teamId != null && teamId.startsWith("personal:")) {
                    mediaOwner = teamId.substring("personal:".length()).trim();
                }
                if (personal != null && (!mapId.equals(personal.getMapID())
                        || !CluePublicationIdentity.sameTeam(teamId, personal.getCredentialKey())
                        || mediaOwner.isEmpty()))
                    throw new IllegalStateException("Original personal account and map must be selected");
                String mediaId = (mediaIdOverride != null && !mediaIdOverride.isEmpty())
                        ? mediaIdOverride : defaultStoredPhotoMediaId(markerId);
                // Live track already uses the signed personal HMAC. Clues must use that same
                // grant; the cookie media probe only knows browser-session UUID tokens.
                if (CluePublicationAuth.requiresCookieMediaAuthorization(personal)) {
                    CaltopoPersonalSession.authorizeMedia(personal, mediaId);
                }
                String linkId = (linkIdOverride != null && !linkIdOverride.isEmpty())
                        ? linkIdOverride : defaultStoredPhotoLinkId(markerId);
                JSONObject geometry = new JSONObject().put("type", "Point").put("coordinates", new JSONArray().put(lng).put(lat));
                JSONObject props = new JSONObject().put("class", "Marker").put("title", title)
                    .put("description", description).put("created", createdAt)
                    .put("marker-symbol", "Drone").put("marker-color", "#FF0000")
                    .put("r2c-clue-id", markerId);
                // Omit folderId when folders are not cached yet; a later move never blocks the clue.
                if (folderId != null && !folderId.trim().isEmpty()) {
                    props.put("folderId", folderId);
                }
                JSONObject marker = new JSONObject().put("id", markerId).put("type", "Feature").put("geometry", geometry).put("properties", props);
                if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
                    String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueMarkerJson(
                            markerId, title, description, createdAt, lat, lng, folderId);
                    if (rust != null) marker = new JSONObject(rust);
                }
                result = PhotoOp(personal, teamId, CtsMethod_t.POST, CALTOPO_MAP_API_V1 + mapId + "/Marker/" + markerId,
                        marker, false, null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "marker-post");
                boolean markerPresent = result.success();
                if (!markerPresent) {
                    // A prior attempt may have created the Marker then failed media. Attach to it.
                    CaltopoOp existingMarker = PhotoOp(personal, teamId, CtsMethod_t.GET,
                            CALTOPO_MAP_API_V1 + mapId + "/Marker/" + markerId, null, false, new int[] {400, 404},
                            CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "marker-get");
                    CTDebug(TAG, "PublishStoredPhoto() marker POST failed code=" + result.responseCode +
                            " body=" + SafeResponseText(result.serverResponseBody != null ? result.serverResponseBody : result.response) +
                            "; existing GET code=" + existingMarker.responseCode);
                    if (existingMarker.success()) {
                        markerPresent = true;
                        result = existingMarker;
                    } else if (result.responseCode >= 400 && result.responseCode < 500) {
                        CTWarn(TAG, "PublishStoredPhoto() marker HTTP " + result.responseCode +
                                " body=" + SafeResponseText(result.serverResponseBody != null ? result.serverResponseBody : result.response));
                    }
                }
                boolean mediaReady = false;
                if (markerPresent) {
                    // Absent media is an expected 400/404 probe miss before create; quiet it.
                    CaltopoOp existing = PhotoOp(personal, teamId, CtsMethod_t.GET, CALTOPO_MEDIA_API_V1 + mediaId,
                            null, false, new int[] {400, 404},
                            CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "media-get");
                    if (existing.success()) {
                        mediaReady = CaltopoPhotoMediaState.isReady(existing.responseJson, mediaId, mediaOwner);
                        result = existing;
                    } else if (existing.responseCode == 400 || existing.responseCode == 404) {
                        result = PhotoOp(personal, teamId, CtsMethod_t.POST, CALTOPO_MEDIA_API_V1 + mediaId,
                            clueMediaPayload(mediaOwner), false,
                            null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "media-post");
                        if (!result.success() && isExistingBackendMediaConflict(result)) {
                            // Timed-out create may have landed, or CalTopo retained a bad id.
                            // Verify; if GET 404 / not ready, force a new media id (never loop on 400+404).
                            CaltopoOp recovered = PhotoOp(personal, teamId, CtsMethod_t.GET, CALTOPO_MEDIA_API_V1 + mediaId,
                                    null, false, new int[] {400, 404},
                                    CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "media-get");
                            if (recovered.success()
                                    && CaltopoPhotoMediaState.isReady(recovered.responseJson, mediaId, mediaOwner)) {
                                mediaReady = true;
                                result = recovered;
                                CTInfo(TAG, "PublishStoredPhoto() media create 400 treated as existing ready mediaId=" + mediaId);
                            } else {
                                outer.responseCode = 409;
                                outer.response = CluePhotoUploadPolicy.EXISTING_BACKEND_MEDIA_TOKEN
                                        + "; " + CluePhotoUploadPolicy.AMBIGUOUS_MEDIA_STATE_TOKEN;
                                CTWarn(TAG, "PublishStoredPhoto() media create 400 with unusable/missing GET mediaId="
                                        + mediaId + " getCode=" + recovered.responseCode);
                                outer.setOperationIsDone(false);
                                return outer;
                            }
                        }
                    } else result = existing;
                }
                if (result.success() && !mediaReady) {
                    int photoTimeout = CluePhotoUploadPolicy.photoUploadTimeoutSeconds(jpeg == null ? 0 : jpeg.length);
                    result = PhotoOp(personal, teamId, CtsMethod_t.POST, CALTOPO_MEDIA_API_V1 + mediaId + "/data",
                        clueMediaDataPayload(mediaOwner, jpeg),
                        false, null, photoTimeout, "data-post");
                    if (!result.success() && isExistingBackendMediaConflict(result)) {
                        CaltopoOp recovered = PhotoOp(personal, teamId, CtsMethod_t.GET, CALTOPO_MEDIA_API_V1 + mediaId,
                                null, false, new int[] {400, 404},
                                CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "media-get");
                        if (recovered.success()
                                && CaltopoPhotoMediaState.isReady(recovered.responseJson, mediaId, mediaOwner)) {
                            mediaReady = true;
                            result = recovered;
                            CTInfo(TAG, "PublishStoredPhoto() media /data 400 treated as existing ready mediaId=" + mediaId);
                        } else {
                            // Object missing or bytes unusable: caller regenerates media id on next attempt.
                            outer.responseCode = 409;
                            outer.response = CluePhotoUploadPolicy.EXISTING_BACKEND_MEDIA_TOKEN
                                    + "; " + CluePhotoUploadPolicy.AMBIGUOUS_MEDIA_STATE_TOKEN;
                            CTWarn(TAG, "PublishStoredPhoto() media /data 400 with unusable/missing GET mediaId="
                                    + mediaId + " getCode=" + recovered.responseCode);
                            outer.setOperationIsDone(false);
                            return outer;
                        }
                    } else if (result.success()) {
                        mediaReady = true;
                    }
                }
                if (result.success()) {
                    // Idempotent link: probe first so a prior success that timed out client-side does not 400.
                    CaltopoOp existingLink = PhotoOp(personal, teamId, CtsMethod_t.GET,
                            CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId,
                            null, false, new int[] {400, 404},
                            CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-get");
                    if (existingLink.success()) {
                        result = existingLink;
                    } else {
                        JSONObject linkProps = new JSONObject().put("class", "MapMediaObject").put("title", title)
                            .put("description", description).put("parentId", "Marker:" + markerId).put("backendMediaId", mediaId)
                            .put("created", createdAt).put("marker-symbol", "aperture");
                        JSONObject linkBody = new JSONObject().put("id", linkId).put("type", "Feature").put("geometry", geometry).put("properties", linkProps);
                        if (org.ncssar.rid2caltopo.core.CoreFlags.clues) {
                            String rust = org.ncssar.rid2caltopo.core.R2cNative.INSTANCE.clueLinkJson(
                                    linkId, markerId, mediaId, title, description, createdAt, lat, lng);
                            if (rust != null) linkBody = new JSONObject(rust);
                        }
                        result = PhotoOp(personal, teamId, CtsMethod_t.POST, CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId,
                            linkBody,
                            false, null, CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link");
                        if (!result.success()) {
                            CTWarn(TAG, "PublishStoredPhoto() MapMediaObject POST code=" + result.responseCode +
                                    " body=" + SafeResponseText(result.serverResponseBody != null ? result.serverResponseBody : result.response));
                            CaltopoOp recoveredLink = PhotoOp(personal, teamId, CtsMethod_t.GET,
                                    CALTOPO_MAP_API_V1 + mapId + "/MapMediaObject/" + linkId,
                                    null, false, new int[] {400, 404},
                                    CluePhotoUploadPolicy.JSON_TIMEOUT_SECONDS, "link-get");
                            if (recoveredLink.success()) result = recoveredLink;
                        }
                    }
                }
                outer.responseCode = result.responseCode;
                String loginExpired = CluePublicationAuth.loginExpiredMessage(result.responseCode);
                outer.response = loginExpired != null ? loginExpired
                        : (result.serverResponseBody != null && !result.serverResponseBody.isEmpty()
                            ? result.serverResponseBody : result.response);
                if (!result.success() && result.responseCode >= 400 && result.responseCode < 500) {
                    CTWarn(TAG, "PublishStoredPhoto() HTTP " + result.responseCode +
                            " body=" + SafeResponseText(outer.response));
                }
                CTDebug(TAG, "PublishStoredPhoto() result markerId='" + markerId + "' success=" +
                        result.success() + " code=" + result.responseCode);
                outer.setOperationIsDone(result.success());
            } catch (Exception error) {
                outer.response = error.getMessage();
                CTDebug(TAG, "PublishStoredPhoto() result markerId='" + markerId +
                        "' success=false error=" + error.getMessage());
                outer.setOperationIsDone(false);
            }
            return outer;
        });
        return outer;
    }

    private static boolean isExistingBackendMediaConflict(CaltopoOp op) {
        if (op == null) return false;
        String body = op.serverResponseBody != null ? op.serverResponseBody : op.response;
        return CluePhotoUploadPolicy.isExistingBackendMediaError(op.responseCode, body);
    }

    static CaltopoOp BgAddPhotoWaypoint(CaltopoOp apwOp,
                                      double lat, double lng, @NonNull String markerTitle, @Nullable String markerDesc,
                                   @NonNull String folderId, long createdTimestamp, @NonNull Bitmap photoBitmap

    ) {
        String markerId = UUID.randomUUID().toString();
        String mediaId = UUID.randomUUID().toString();

        CTDebug(TAG, "BgAddPhotoWaypoint() " + markerTitle);
        Util.SafeJSONObject jo = new Util.SafeJSONObject();
        jo.put("created", createdTimestamp);
        if (markerDesc != null) jo.put("description", markerDesc);
        CaltopoOp markerOp = AddMarker(lat, lng, markerTitle, "Drone", folderId, markerId, jo, null);
        if (null == markerOp) {
            String emsg = "BgAddPhotoWaypoint(): Need to use Util.SafeJSONObject() in AddMarker.";
            CTError(TAG, emsg );
            apwOp.response = emsg;
            apwOp.setOperationIsDone(false);
            return apwOp;
        }

       /* byte[] thumbNailBitmap = CompressScaledBitmapAsJpeg(photoBitmap, 80, 0, 1024);
        String thumbEnc = android.util.Base64.encodeToString(thumbNailBitmap, android.util.Base64.NO_WRAP);
        CaltopoOp op = BgAttachPhotoToMarker(thumbEnc, lat, lng, markerId, markerTitle + "_small", markerDesc, jo);
        if (op.fail()) return op;
        */
        byte[] fullSizedBitmap = CompressScaledBitmapAsJpeg(photoBitmap, 80, 100, 0);
        String fullEnc = android.util.Base64.encodeToString(fullSizedBitmap, android.util.Base64.NO_WRAP);
        ArchiveJpeg(fullSizedBitmap, markerTitle);
        // FIXME: Add metadata to image, i.e. lat,lng, description, drone designation,
        //    map name, incident, op_period timestamp when captured,

        // Attach Images:
        CTDebug(TAG, "BgAddPhotoWaypoint() " + markerTitle + " - Attaching full sized...");
        CaltopoOp op = BgAttachPhotoToMarker(fullEnc, lat, lng, markerId, markerTitle, markerDesc, jo);
        if (op.fail()) return op;

        apwOp.response = "Successfully attached two photos to marker.";
        apwOp.setOperationIsDone(true);
        return apwOp;
    }

    /*** AddPhotoMarker().
     * Add a Marker with an attached photo to the current map.
     * Note that this is a bit of a process, so we have a dedicated background thread that
     * just handles photo markers.   First we need to create a normal clue marker, with title
     * and description in our ArchiveFolder (n.b. not in active folder). While that effort is
     * under way, we need to resize and compress the supplied bitmap to create both a thumbnail
     * rep with same title as the marker, but '_small' suffix.  When that completes, we also
     * compress the full-sized
     *
     *   The CaltopOp that is returned (and callback if supplied), will be invoked once the
     * marker has been completed and the photos have been added to it.
     *
     *   Since this is such an involved process, we just sanity check args here and then
     * hand everything off to a dedicated photo processing background thread to implement.
     * The reason we use a separate thread is we don't want to significantly impact the
     * flow of the main caltopo interaction thread that is busy with waypoint updates.
     *
     * @param lat
     * @param lng
     * @param markerTitle
     * @param markerDesc
     * @param folderId
     * @param clueTimestamp
     * @param photoBitmap
     * @param onComplete   Ignored if you passed in non-null apmOp
     * @return
     */
    @Nullable
    public static CaltopoOp AddPhotoMarker(double lat, double lng, @NonNull String markerTitle, @NonNull String markerDesc,
                                           @NonNull String folderId, long clueTimestamp, @NonNull Bitmap photoBitmap,
                                           @Nullable Consumer<CaltopoOp> onComplete) {

        CaltopoOp apmOp = new CaltopoOp(onComplete);
        CaltopoPersonalSession.Authorization personal = CaltopoPersonalSession.capture("");
        if (personal != null) {
            java.io.ByteArrayOutputStream image = new java.io.ByteArrayOutputStream();
            photoBitmap.compress(Bitmap.CompressFormat.JPEG, 90, image);
            return PublishStoredPhoto(personal.getMapID(), personal.getCredentialKey(), UUID.randomUUID().toString(),
                lat, lng, markerTitle, markerDesc, folderId, clueTimestamp, image.toByteArray(), onComplete);
        }
        if (null == MapId) {
            apmOp.response = "AddPhotoMarker(): Map not specified - call OpenMap() first";
            apmOp.setOperationIsDone(false);
            return apmOp;
        }

        SubmitPhotoRequest(apmOp, () ->
                BgAddPhotoWaypoint(apmOp, lat, lng, markerTitle, markerDesc, folderId, clueTimestamp, photoBitmap));

        return apmOp;
    }

} // end of CaltopoSession class spec.
