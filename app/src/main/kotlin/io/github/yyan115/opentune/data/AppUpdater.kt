package io.github.yyan115.opentune.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.ReleaseNotice
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request

@UnstableApi
class AppUpdater(private val app: OpenTuneApp) {
    sealed interface Step {
        data object Idle : Step
        data class Downloading(val percent: Int) : Step
        data object Installing : Step
        data object Failed : Step
    }

    private val mutable = MutableStateFlow<Step>(Step.Idle)
    val step = mutable.asStateFlow()
    private var job: Job? = null

    fun start(release: ReleaseNotice) {
        if (job?.isActive == true) return
        mutable.value = Step.Downloading(0)
        job = app.background.launch {
            try {
                install(release)
                //noinspection SilentCatch: failed writes the failure to the debug log
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failed("not downloaded", error)
            }
        }
    }

    fun cancel() {
        job?.cancel()
        mutable.value = Step.Idle
    }

    fun failed(detail: String, cause: Throwable? = null) {
        app.debugLog.fault(Fault.UPDATE_FAILED, detail, cause)
        mutable.value = Step.Failed
    }

    private suspend fun install(release: ReleaseNotice) {
        val address = release.apk ?: throw IOException("The release has no APK")
        val expected = release.sha256 ?: throw IOException("The release has no SHA-256")
        val installer = app.packageManager.packageInstaller
        installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        )
        params.setAppPackageName(app.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                if (download(address, session) != expected.lowercase()) {
                    throw IOException("The APK does not match its SHA-256")
                }
                mutable.value = Step.Installing
                session.commit(UpdateReceiver.intent(app).intentSender)
            }
        } catch (error: Exception) {
            installer.abandonSession(id)
            throw error
        }
    }

    private suspend fun download(address: String, session: PackageInstaller.Session): String {
        val context = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(address).header("User-Agent", "OpenTune").build()
        app.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val length = response.body.contentLength()
            session.openWrite("update.apk", 0, length).use { output ->
                val input = response.body.byteStream()
                val buffer = ByteArray(BUFFER)
                var done = 0L
                while (true) {
                    context.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    done += read
                    if (length > 0) {
                        mutable.value = Step.Downloading((done * 100 / length).toInt())
                    }
                }
                session.fsync(output)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun ended() {
        mutable.value = Step.Idle
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

@UnstableApi
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as OpenTuneApp
        when (
            val status = intent.getIntExtra(
                PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE
            )
        ) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(
                    intent,
                    Intent.EXTRA_INTENT,
                    Intent::class.java
                )
                if (confirm == null) {
                    app.updater.failed("no confirmation from Android")
                } else {
                    // An earlier try can leave a page of the settings in the task of the installer,
                    // which would come to the front in place of the question.
                    context.startActivity(
                        confirm.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        )
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS,
            PackageInstaller.STATUS_FAILURE_ABORTED -> app.updater.ended()

            else -> app.updater.failed("not installed, status $status")
        }
    }

    companion object {
        private const val REQUEST = 3

        fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST,
            Intent(context, UpdateReceiver::class.java)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        )
    }
}
