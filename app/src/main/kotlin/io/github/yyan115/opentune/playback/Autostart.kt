package io.github.yyan115.opentune.playback

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.data.DebugLog
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@UnstableApi
class AutostartService : Service() {
    private val app get() = application as OpenTuneApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var starting: Job? = null
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = play()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private var registered = false

    override fun onCreate() {
        super.onCreate()
        // Android 15 lets no receiver of BOOT_COMPLETED start a service of media playback, and the
        // service then failed at every start of the car. It waits as a special use instead, and the
        // player service takes the media playback type itself once music plays.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION,
                notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                }
            )
        } catch (error: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is an IllegalStateException.
            app.debugLog.add(
                DebugLog.Category.PLAYER,
                "autostart could not wait in the foreground: ${DebugLog.describe(error)}"
            )
            stopSelf()
            return
        }
        registered = true
        ContextCompat.registerReceiver(
            this,
            screen,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!app.settings.state.value.autostart) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.getBooleanExtra(PLAY, false) == true) play()
        return START_STICKY
    }

    override fun onDestroy() {
        if (registered) unregisterReceiver(screen)
        scope.cancel()
        super.onDestroy()
    }

    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun play() {
        if (starting?.isActive == true || !unlocked()) return
        starting = scope.launch {
            delay(WAKE_MS)
            if (!unlocked()) return@launch
            val token = SessionToken(
                this@AutostartService,
                ComponentName(this@AutostartService, PlaybackService::class.java)
            )
            val connection = MediaController.Builder(this@AutostartService, token).buildAsync()
            connection.addListener({
                try {
                    val player = connection.get()
                    if (player.isPlaying) return@addListener
                    // A player that was started without the screen holds no queue yet. The saved
                    // queue is brought back first, because play() on an empty player does nothing.
                    if (player.mediaItemCount == 0) {
                        val restored = player.sendCustomCommand(
                            PlaybackCommands.Restore,
                            Bundle.EMPTY
                        )
                        restored.addListener(
                            { start(player) },
                            ContextCompat.getMainExecutor(this@AutostartService)
                        )
                    } else {
                        start(player)
                    }
                } catch (error: ExecutionException) {
                    app.debugLog.add(
                        DebugLog.Category.PLAYER,
                        "autostart failed: ${DebugLog.describe(error)}"
                    )
                }
            }, ContextCompat.getMainExecutor(this@AutostartService))
            try {
                delay(CONNECTED_MS)
            } finally {
                MediaController.releaseFuture(connection)
            }
        }
    }

    private fun start(player: MediaController) {
        if (!player.isConnected || player.isPlaying) return
        if (player.mediaItemCount == 0) {
            app.debugLog.add(DebugLog.Category.PLAYER, "autostart: no saved queue")
            return
        }
        app.debugLog.add(DebugLog.Category.PLAYER, "autostart: playing")
        player.resumeFromLaunch()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.settings_autostart),
                NotificationManager.IMPORTANCE_MIN
            )
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.autostart_ready))
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    NOTIFICATION,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "autostart"
        private const val NOTIFICATION = 4711
        private const val PLAY = "play"
        private const val WAKE_MS = 1_500L
        private const val CONNECTED_MS = 20_000L

        fun apply(app: OpenTuneApp, enabled: Boolean, play: Boolean = false) {
            val intent = Intent(app, AutostartService::class.java).putExtra(PLAY, play)
            if (!enabled) {
                app.stopService(intent)
                return
            }
            try {
                ContextCompat.startForegroundService(app, intent)
            } catch (error: IllegalStateException) {
                app.debugLog.add(
                    DebugLog.Category.PLAYER,
                    "autostart not started: ${DebugLog.describe(error)}"
                )
            }
        }
    }
}

/**
 * Starts the queue that the player holds, from where it stood: a player that ended plays its queue
 * from the start, and a player that stopped with an error or was never prepared is prepared first.
 */
fun Player.resumeFromLaunch() {
    if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
    if (playerError != null || playbackState == Player.STATE_IDLE) prepare()
    play()
}

@UnstableApi
class AutostartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as OpenTuneApp
        if (!app.settings.state.value.autostart) return
        AutostartService.apply(
            app,
            enabled = true,
            play = intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        )
    }
}
