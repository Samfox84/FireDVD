package io.github.pierrebog.lasermediaplayer.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import io.github.pierrebog.lasermediaplayer.BuildConfig
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** FireDVD: checks the repository for a newer build, downloads it and
 * installs it over the running app. */
object Updater {

    sealed interface Status {
        data object Idle : Status
        data object Checking : Status
        data object UpToDate : Status
        data class Available(val update: AppUpdate) : Status
        data class Downloading(val percent: Int) : Status
        data object Installing : Status
        data class Failed(val message: String) : Status
    }

    const val ACTION_INSTALL_STATUS = "io.github.samfox84.firedvd.INSTALL_STATUS"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val busy get() = _status.value.let {
        it is Status.Checking || it is Status.Downloading || it is Status.Installing }

    /** The settings cog's "Check for updates now". */
    fun checkNow() {
        if (busy) return
        scope.launch {
            _status.value = Status.Checking
            _status.value = try {
                val latest = UpdateCheck.latest()
                if (latest.code > BuildConfig.VERSION_CODE) Status.Available(latest) else Status.UpToDate
            } catch (e: Exception) {
                Status.Failed("No connection to GitHub")
            }
        }
    }

    /** Download the build and hand it to the system's installer. */
    fun install(context: Context, update: AppUpdate) {
        if (busy) return
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !app.packageManager.canRequestPackageInstalls()) {
            _status.value = Status.Failed("Allow FireDVD to install apps, then try again")
            openInstallPermission(app)
            return
        }
        scope.launch {
            try {
                val apk = download(app, update.url)
                _status.value = Status.Installing
                commit(app, apk)
            } catch (e: Exception) {
                Log.w(LASER_TAG, "update failed", e)
                _status.value = Status.Failed("Update failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun download(context: Context, url: String): File {
        _status.value = Status.Downloading(0)
        val file = File(context.cacheDir, "update.apk")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "FireDVD/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IllegalStateException("HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != shown) { shown = percent; _status.value = Status.Downloading(percent) }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        return file
    }

    private fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, MainActivity::class.java).setAction(ACTION_INSTALL_STATUS)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getActivity(context, id, intent, flags).intentSender)
        }
    }

    /** The installer's answer, delivered to MainActivity. */
    fun onInstallStatus(context: Context, intent: Intent) {
        when (val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> _status.value = Status.Idle
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(LASER_TAG, "install status $code: $message")
                _status.value = Status.Failed("Install failed${message?.let { ": $it" } ?: ""}")
            }
        }
    }

    private fun openInstallPermission(context: Context) {
        val tries = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in tries) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
    }

    /** What the settings row shows. */
    fun describe(status: Status): String = when (status) {
        Status.Idle -> "Version ${BuildConfig.VERSION_NAME}"
        Status.Checking -> "Checking..."
        Status.UpToDate -> "Up to date (${BuildConfig.VERSION_NAME})"
        is Status.Available -> "Install ${status.update.version}"
        is Status.Downloading -> "Downloading ${status.percent}%"
        Status.Installing -> "Installing..."
        is Status.Failed -> status.message
    }
}
