package io.github.pierrebog.lasermediaplayer.update

import android.util.Log
import io.github.pierrebog.lasermediaplayer.BuildConfig
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A build of FireDVD: its version name, its APK's address, its version code. */
data class AppUpdate(val version: String, val url: String, val code: Int = 0)

/**
 * FireDVD: the latest build is described by version.json on the repository's
 * "apk" branch - {"versionCode": 3, "versionName": "...", "apk": "https://..."}.
 * A build is newer when its versionCode is higher than the running one's.
 */
object UpdateCheck {

    const val VERSION_URL = "https://raw.githubusercontent.com/Samfox84/FireDVD/apk/version.json"
    private const val USER_AGENT = "FireDVD/${BuildConfig.VERSION_NAME}"

    /** The latest build, newer or not. Throws when it cannot be read. */
    suspend fun latest(): AppUpdate = withContext(Dispatchers.IO) {
        val connection = (URL("$VERSION_URL?t=${System.currentTimeMillis()}").openConnection()
                          as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Cache-Control", "no-cache")
        }
        val text = try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IllegalStateException("HTTP ${connection.responseCode}")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        val json = JSONObject(text)
        AppUpdate(json.getString("versionName"), json.getString("apk"), json.getInt("versionCode"))
    }

    /** A build newer than the running one, or null: none, or no answer. */
    suspend fun newer(): AppUpdate? = try {
        latest().takeIf { it.code > BuildConfig.VERSION_CODE }
            ?.also { Log.i(LASER_TAG, "update check: ${it.version} (${it.code}) is out") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(LASER_TAG, "update check failed: $e")
        null
    }
}
