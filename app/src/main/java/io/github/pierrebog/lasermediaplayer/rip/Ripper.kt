package io.github.pierrebog.lasermediaplayer.rip

import android.content.Context
import android.hardware.usb.UsbManager
import android.util.Log
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * FireDVD: rips an audio CD to the server. Each track is read from the drive
 * as WAV, streamed over SFTP into a temporary folder, and turned into a
 * tagged MP3 there by the server's ffmpeg, in Artist/Album/NN - Title.mp3.
 */
object Ripper {

    sealed interface Status {
        data object Idle : Status
        data class Working(val text: String, val percent: Int) : Status
        data class Done(val text: String) : Status
        data class Failed(val text: String) : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    fun dismiss() {
        if (_status.value !is Status.Working) _status.value = Status.Idle
    }

    fun cancel() {
        job?.cancel()
    }

    /** Connects and runs `command -v ffmpeg`: the settings' "Test connection". */
    fun test() {
        if (job?.isActive == true) return
        val config = RipSettings.config.value
        job = scope.launch {
            _status.value = Status.Working("Connecting to ${config.host}...", 0)
            _status.value = try {
                val session = connect(config)
                try {
                    val ffmpeg = exec(session, "command -v ffmpeg").first == 0
                    val folder = exec(session, "test -d ${q(config.folder)} && test -w ${q(config.folder)}").first == 0
                    when {
                        !ffmpeg -> Status.Failed("Connected, but ffmpeg isn't installed on the server.\n\nOn the server run:\nsudo apt install ffmpeg")
                        !folder -> Status.Failed("Connected, but the folder ${config.folder} doesn't exist or can't be written to.")
                        else -> Status.Done("Connected to ${config.host}.\nffmpeg found, folder OK. Ready to rip.")
                    }
                } finally {
                    session.disconnect()
                }
            } catch (e: CancellationException) {
                Status.Idle
            } catch (e: Exception) {
                Status.Failed("Couldn't connect: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun start(context: Context, disc: DiscInfo) {
        if (job?.isActive == true) return
        val config = RipSettings.config.value
        if (!config.ready) {
            _status.value = Status.Failed("Set up the server first:\nsettings cog > Interface > Rip CDs to server.")
            return
        }
        val app = context.applicationContext as LaserApp
        job = scope.launch {
            try {
                _status.value = Status.Working("Connecting to ${config.host}...", 0)
                val session = connect(config)
                try {
                    if (exec(session, "command -v ffmpeg").first != 0)
                        throw RipException("ffmpeg isn't installed on the server.\n\nOn the server run:\nsudo apt install ffmpeg")
                    app.drives.withDriveForRip(disc.deviceName) { rip(context, disc, config, session) }
                } finally {
                    session.disconnect()
                }
            } catch (e: CancellationException) {
                _status.value = Status.Failed("Rip cancelled.")
            } catch (e: RipException) {
                _status.value = Status.Failed(e.message ?: "Rip failed")
            } catch (e: Exception) {
                Log.w(LASER_TAG, "rip failed", e)
                _status.value = Status.Failed("Rip failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun rip(context: Context, disc: DiscInfo, config: RipConfig, session: Session) {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = manager.deviceList[disc.deviceName] ?: throw RipException("The drive was unplugged.")
        val connection = DriveConnections.connection(disc.deviceName) ?: throw RipException("The drive isn't connected.")
        val reader = UsbCdReader(device, connection)
        _status.value = Status.Working("Reading the CD's track list...", 0)
        val tracks = reader.readToc().filter { it.audio && it.sectors > 0 }
        if (tracks.isEmpty()) throw RipException("This disc has no audio tracks.")

        val album = disc.album
        val albumArtist = album?.artist?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        val albumTitle = album?.title?.takeIf { it.isNotBlank() }
            ?: "Unknown Album " + SimpleDateFormat("yyyy-MM-dd HHmm", Locale.UK).format(Date())
        val year = album?.year?.takeIf { it.isNotBlank() }
        val albumDir = "${config.folder}/${safe(albumArtist)}/${safe(albumTitle)}"
        val tmpDir = "${config.folder}/.firedvd-tmp"
        exec(session, "mkdir -p ${q(albumDir)} ${q(tmpDir)}").let {
            if (it.first != 0) throw RipException("Couldn't create the folder on the server:\n${it.second.trim()}")
        }

        val sftp = session.openChannel("sftp") as ChannelSftp
        sftp.connect(15_000)
        try {
            album?.cover?.takeIf { it.isFile }?.let { cover ->
                runCatching { sftp.put(cover.absolutePath, "$albumDir/cover.jpg") }
            }
            val totalSectors = tracks.sumOf { it.sectors }.toLong()
            var doneSectors = 0L
            val first = tracks.first().number
            tracks.forEachIndexed { index, track ->
                val info = album?.tracks?.getOrNull(track.number - first)
                val title = info?.title?.takeIf { it.isNotBlank() } ?: "Track %02d".format(track.number)
                val artist = info?.artist?.takeIf { it.isNotBlank() } ?: albumArtist
                val label = "Track ${index + 1} of ${tracks.size}: $title"
                val tmp = "$tmpDir/track%02d.wav".format(track.number)
                val out = sftp.put(tmp, ChannelSftp.OVERWRITE)
                try {
                    writeWavHeader(out, track.sectors.toLong() * UsbCdReader.SECTOR)
                    var lba = track.startLba
                    while (lba < track.endLba) {
                        currentCoroutineContextCheck()
                        val count = minOf(BATCH, track.endLba - lba)
                        out.write(reader.readAudio(lba, count))
                        lba += count
                        doneSectors += count
                        val percent = (doneSectors * 100 / totalSectors).toInt()
                        _status.value = Status.Working("$label\nReading and sending...", percent)
                    }
                } finally {
                    out.close()
                }
                _status.value = Status.Working("$label\nConverting to MP3 on the server...",
                                               (doneSectors * 100 / totalSectors).toInt())
                val mp3 = "$albumDir/%02d - %s.mp3".format(index + 1, safe(title))
                val cmd = buildString {
                    append("ffmpeg -nostdin -y -loglevel error -i ${q(tmp)} -codec:a libmp3lame -b:a ${config.bitrate} -id3v2_version 3")
                    append(" -metadata title=${q(title)} -metadata artist=${q(artist)}")
                    append(" -metadata album_artist=${q(albumArtist)} -metadata album=${q(albumTitle)}")
                    append(" -metadata track=${index + 1}/${tracks.size}")
                    if (year != null) append(" -metadata date=${q(year)}")
                    append(" ${q(mp3)} && rm -f ${q(tmp)}")
                }
                val (code, err) = exec(session, cmd)
                if (code != 0) throw RipException("ffmpeg failed on \"$title\":\n${err.trim().take(300)}")
            }
            exec(session, "rmdir ${q(tmpDir)} 2>/dev/null")
        } catch (e: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { exec(session, "rm -rf ${q(tmpDir)}") }
            }
            throw e
        } finally {
            sftp.disconnect()
        }
        val bad = reader.unreadable
        _status.value = Status.Done(buildString {
            append("Saved ${tracks.size} tracks to\n$albumDir")
            if (bad > 0) append("\n\n$bad sectors couldn't be read (scratches?) and are silent.")
        })
    }

    private suspend fun currentCoroutineContextCheck() = kotlinx.coroutines.currentCoroutineContext().ensureActive()

    private fun connect(config: RipConfig): Session {
        /* Fire OS's Android has no curve25519, elliptic curves or Ed25519 of
         * its own, and newer OpenSSH servers offer nothing else: those come
         * from the BouncyCastle library bundled with the app. */
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        val session = JSch().getSession(config.user, config.host, config.port)
        session.setPassword(config.password)
        session.setConfig(Properties().apply {
            /* A home server on the local network. */
            put("StrictHostKeyChecking", "no")
            put("PreferredAuthentications", "password,keyboard-interactive")
            put("kex", "curve25519-sha256,curve25519-sha256@libssh.org," +
                "diffie-hellman-group-exchange-sha256,diffie-hellman-group16-sha512," +
                "diffie-hellman-group18-sha512,diffie-hellman-group14-sha256")
            put("server_host_key", "ssh-ed25519,rsa-sha2-512,rsa-sha2-256")
        })
        session.setServerAliveInterval(15_000)
        session.connect(15_000)
        return session
    }

    /** Runs [command] on the server: its exit code and error output. */
    private fun exec(session: Session, command: String): Pair<Int, String> {
        val channel = session.openChannel("exec") as ChannelExec
        channel.setCommand(command)
        val err = ByteArrayOutputStream()
        channel.setErrStream(err)
        val input = channel.inputStream
        channel.connect(15_000)
        try {
            input.readBytes()
            while (!channel.isClosed) Thread.sleep(50)
            return channel.exitStatus to err.toString("UTF-8")
        } finally {
            channel.disconnect()
        }
    }

    private fun writeWavHeader(out: OutputStream, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((36 + dataBytes).toInt()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2)
            putInt(44_100); putInt(44_100 * 4); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(dataBytes.toInt())
        }.array()
        out.write(header)
    }

    /** A name fit for a folder or a file. */
    private fun safe(name: String): String =
        name.replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1f]"), "_").trim().trim('.').take(120).ifEmpty { "_" }

    /** Single-quoted for the server's shell. */
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private class RipException(message: String) : Exception(message)

    /* 24 sectors a command: 56 KB, a third of a second of music. */
    private const val BATCH = 24
}
