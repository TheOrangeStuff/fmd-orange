package de.nulide.findmydevice.services

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import de.nulide.findmydevice.R
import de.nulide.findmydevice.data.EncryptedSettingsRepository
import de.nulide.findmydevice.data.Settings
import de.nulide.findmydevice.data.SettingsRepository
import de.nulide.findmydevice.net.FMD_SERVER_PROTO_V2
import de.nulide.findmydevice.net.FmdServerApiV2RepoSpec
import de.nulide.findmydevice.net.FmdServerApiV2Repository
import de.nulide.findmydevice.net.ServerCommandDownloader
import de.nulide.findmydevice.net.interceptor.UserAgentInterceptor
import de.nulide.findmydevice.ui.MainActivity
import de.nulide.findmydevice.utils.Notifications
import de.nulide.findmydevice.utils.log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Keeps a connection to the server open, so that commands arrive immediately
 * without needing a separate UnifiedPush distributor app.
 *
 * The stream only says "there is something to fetch". Fetching, decrypting and
 * executing works exactly like for a push message.
 */
class EventStreamService : Service() {

    companion object {
        private val TAG = EventStreamService::class.simpleName

        // The server sends something at least every 45 seconds
        private const val READ_TIMEOUT_SECS = 110L
        private const val STALE_MILLIS = 3 * 60 * 1000L
        private const val MIN_BACKOFF_MILLIS = 2_000L
        private const val MAX_BACKOFF_MILLIS = 5 * 60 * 1000L

        private fun isUsable(context: Context): Boolean {
            val settings = SettingsRepository.getInstance(context)
            return settings.serverAccountExists() &&
                    (settings.get(Settings.SET_FMD_CRYPT_PROTO) as Number).toInt() == FMD_SERVER_PROTO_V2
        }

        /** Starts the service. If it already runs, checks that its connection is still alive. */
        @JvmStatic
        fun ensureRunning(context: Context) {
            if (!isUsable(context)) return
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, EventStreamService::class.java)
                )
            } catch (e: IllegalStateException) {
                // Not allowed from the background unless battery optimisation is off for this app.
                context.log().w(TAG, "Cannot start event stream now: ${e.message}")
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.stopService(Intent(context, EventStreamService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val retryNow = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var call: Call? = null

    // elapsedRealtime also counts the time that the phone was asleep
    @Volatile
    private var lastActivity = 0L

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(UserAgentInterceptor())
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECS, TimeUnit.SECONDS)
            .build()
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null

        override fun onAvailable(network: Network) {
            if (network == current) return
            current = network
            reconnect() // the old connection is bound to the previous network
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(Notifications.ID_EVENT_STREAM, buildNotification())
        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Required for every startForegroundService() call, even if already running
        startForeground(Notifications.ID_EVENT_STREAM, buildNotification())

        if (loop?.isActive != true) {
            loop = scope.launch { run() }
        } else if (SystemClock.elapsedRealtime() - lastActivity > STALE_MILLIS) {
            // While the phone sleeps, the read timeout doesn't fire. This does.
            log().i(TAG, "Connection looks dead, reconnecting")
            reconnect()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        scope.cancel()
        // Cancelling closes the socket, which must not happen on the main thread
        call?.let { c -> Thread { c.cancel() }.start() }
        super.onDestroy()
    }

    private fun reconnect() {
        retryNow.trySend(Unit)
        call?.let { c -> scope.launch { c.cancel() } }
    }

    private suspend fun run() {
        var backoff = MIN_BACKOFF_MILLIS
        while (scope.isActive) {
            if (!isUsable(this)) {
                stopSelf()
                return
            }
            lastActivity = SystemClock.elapsedRealtime()
            val connected = try {
                stream()
            } catch (e: IOException) {
                log().d(TAG, "Event stream ended: ${e.message}")
                gotEvent
            }
            backoff = if (connected) MIN_BACKOFF_MILLIS
            else (backoff * 2).coerceAtMost(MAX_BACKOFF_MILLIS)

            withTimeoutOrNull(backoff) { retryNow.receive() }
        }
    }

    private var gotEvent = false

    /** Blocks while connected. Returns whether the connection had worked. */
    private suspend fun stream(): Boolean {
        gotEvent = false
        val settings = SettingsRepository.getInstance(this)
        val url = (settings.get(Settings.SET_FMDSERVER_URL) as String).trimEnd('/')
        val token = EncryptedSettingsRepository.getInstance(this).getCachedAccessToken()

        val request = Request.Builder()
            .url("$url/api/v2/events")
            .header("Authorization", "Bearer $token")
            .build()
        val newCall = httpClient.newCall(request)
        call = newCall

        newCall.execute().use { response ->
            // 400: there is no cached token
            if (response.code == 401 || response.code == 400) return refreshToken()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")

            log().i(TAG, "Connected to the event stream")
            val source = response.body.source()
            while (true) {
                val line = source.readUtf8Line() ?: break
                lastActivity = SystemClock.elapsedRealtime()
                gotEvent = true
                if (line == "event: wake") onWake()
            }
        }
        return gotEvent
    }

    private fun onWake() {
        // Keep the CPU on until WorkManager takes over with the command
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fmd:event_stream")
            .acquire(20_000)
        ServerCommandDownloader(applicationContext).download()
    }

    private suspend fun refreshToken(): Boolean {
        val done = CompletableDeferred<Boolean>()
        FmdServerApiV2Repository.getInstance(FmdServerApiV2RepoSpec(applicationContext))
            .refreshAccessToken({ done.complete(true) }, { error ->
                log().w(TAG, "Cannot refresh token: ${error.statusCode} ${error.message}")
                done.complete(false)
            })
        return withTimeoutOrNull(60_000) { done.await() } ?: false
    }

    private fun buildNotification() =
        NotificationCompat.Builder(this, Notifications.CHANNEL_CONNECTION.toString())
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.event_stream_title))
            .setContentText(getString(R.string.event_stream_text))
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
}
