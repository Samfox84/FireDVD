package io.github.pierrebog.lasermediaplayer.rip

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.util.Log
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One track of an audio CD's table of contents. */
data class CdTrack(val number: Int, val startLba: Int, val endLba: Int, val audio: Boolean) {
    val sectors: Int get() = endLba - startLba
}

/**
 * FireDVD: reads an audio CD's sectors straight from the drive, with SCSI
 * commands over USB mass storage's bulk-only transport - the same connection
 * liblaser uses, while the drive is left alone by everything else (see
 * DriveRepository.withDriveForRip). The interface is liblaser's claim: it is
 * never released here.
 */
class UsbCdReader(device: UsbDevice, private val connection: UsbDeviceConnection) {

    private val intf: UsbInterface
    private val bulkIn: UsbEndpoint
    private val bulkOut: UsbEndpoint
    private var tag = 1

    init {
        var found: Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? = null
        for (i in 0 until device.interfaceCount) {
            val candidate = device.getInterface(i)
            var input: UsbEndpoint? = null
            var output: UsbEndpoint? = null
            for (e in 0 until candidate.endpointCount) {
                val ep = candidate.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) input = ep else output = ep
            }
            if (input != null && output != null) {
                found = Triple(candidate, input, output)
                if (candidate.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE) break
            }
        }
        val (i, input, output) = found ?: throw IOException("The drive has no bulk endpoints")
        intf = i
        bulkIn = input
        bulkOut = output
        /* Already liblaser's on this descriptor: the kernel answers at once. */
        connection.claimInterface(intf, true)
    }

    /** The audio and data tracks, with the lead-out as the last track's end. */
    fun readToc(): List<CdTrack> {
        val alloc = 804
        val cdb = byteArrayOf(0x43, 0x00, 0x00, 0, 0, 0, 0x01, (alloc shr 8).toByte(), alloc.toByte(), 0)
        val data = command(cdb, alloc, 10_000) ?: command(cdb, alloc, 10_000)
            ?: throw IOException("The drive did not give its table of contents")
        val length = ((data[0].toInt() and 0xff) shl 8 or (data[1].toInt() and 0xff)) + 2
        val entries = ArrayList<Triple<Int, Int, Boolean>>()
        var offset = 4
        while (offset + 8 <= minOf(length, data.size)) {
            val control = data[offset + 1].toInt() and 0x0f
            val number = data[offset + 2].toInt() and 0xff
            val lba = ByteBuffer.wrap(data, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).int
            entries += Triple(number, lba, (control and 0x04) == 0)
            offset += 8
        }
        val leadOut = entries.firstOrNull { it.first == 0xAA }?.second
            ?: throw IOException("The table of contents has no lead-out")
        val tracks = entries.filter { it.first in 1..99 }.sortedBy { it.second }
        return tracks.mapIndexed { i, (number, start, audio) ->
            /* A data session after the audio (an enhanced CD) starts 11400
             * sectors after the last audio track's end. */
            val next = tracks.getOrNull(i + 1)
            val end = when {
                next == null -> leadOut
                audio && !next.third -> next.second - 11_400
                else -> next.second
            }
            CdTrack(number, start, maxOf(start, end), audio)
        }
    }

    /**
     * [count] audio sectors from [lba], 2352 bytes each: 16-bit stereo PCM at
     * 44.1 kHz, little-endian, as a WAV file holds it. A run that fails is
     * read again, then sector by sector; a sector that never reads comes back
     * as silence, counted in [unreadable].
     */
    var unreadable = 0
        private set

    fun readAudio(lba: Int, count: Int): ByteArray {
        repeat(3) {
            readCd(lba, count)?.let { return it }
        }
        val out = ByteArray(count * SECTOR)
        for (s in 0 until count) {
            var sector: ByteArray? = null
            for (attempt in 0 until 4) {
                sector = readCd(lba + s, 1)
                if (sector != null) break
            }
            if (sector != null) System.arraycopy(sector, 0, out, s * SECTOR, SECTOR)
            else {
                unreadable++
                Log.w(LASER_TAG, "rip: sector ${lba + s} unreadable, written as silence")
            }
        }
        return out
    }

    private fun readCd(lba: Int, count: Int): ByteArray? {
        val cdb = byteArrayOf(
            0xBE.toByte(), 0x04,
            (lba shr 24).toByte(), (lba shr 16).toByte(), (lba shr 8).toByte(), lba.toByte(),
            (count shr 16).toByte(), (count shr 8).toByte(), count.toByte(),
            0x10, 0x00, 0x00,
        )
        return command(cdb, count * SECTOR, 20_000)?.takeIf { it.size == count * SECTOR }
    }

    /** One command reading [length] bytes; the data, or null if it failed. */
    private fun command(cdb: ByteArray, length: Int, timeout: Int): ByteArray? {
        val myTag = tag++
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x43425355)
            putInt(myTag)
            putInt(length)
            put(0x80.toByte())
            put(0)
            put(cdb.size.toByte())
            put(cdb.copyOf(16))
        }.array()
        if (connection.bulkTransfer(bulkOut, cbw, cbw.size, 5_000) != cbw.size) {
            Log.w(LASER_TAG, "rip: command not sent")
            resetRecovery()
            return null
        }
        val data = ByteArray(length)
        var done = 0
        var stalled = false
        while (done < length) {
            val n = connection.bulkTransfer(bulkIn, data, done, minOf(CHUNK, length - done), timeout)
            if (n < 0) { stalled = true; break }
            done += n
            if (n == 0) break
            /* A short packet ends the data. */
            if (n % bulkIn.maxPacketSize != 0) break
        }
        if (stalled) clearHalt(bulkIn)
        val csw = ByteArray(13)
        var got = connection.bulkTransfer(bulkIn, csw, 13, 5_000)
        if (got != 13) {
            clearHalt(bulkIn)
            got = connection.bulkTransfer(bulkIn, csw, 13, 5_000)
        }
        if (got != 13) {
            resetRecovery()
            return null
        }
        val status = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (status.getInt(0) != 0x53425355) { resetRecovery(); return null }
        if (csw[12].toInt() != 0) {
            requestSense()
            return null
        }
        return if (done == length) data else data.copyOf(done)
    }

    /** Clears the drive's error after a failed command. */
    private fun requestSense() {
        val cdb = byteArrayOf(0x03, 0, 0, 0, 18, 0)
        val myTag = tag++
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x43425355); putInt(myTag); putInt(18); put(0x80.toByte()); put(0)
            put(cdb.size.toByte()); put(cdb.copyOf(16))
        }.array()
        if (connection.bulkTransfer(bulkOut, cbw, 31, 5_000) != 31) return
        val sense = ByteArray(18)
        if (connection.bulkTransfer(bulkIn, sense, 18, 5_000) < 0) clearHalt(bulkIn)
        connection.bulkTransfer(bulkIn, ByteArray(13), 13, 5_000)
    }

    private fun clearHalt(endpoint: UsbEndpoint) {
        connection.controlTransfer(0x02, 0x01, 0, endpoint.address, null, 0, 2_000)
    }

    /** Bulk-only mass storage reset, then both endpoints cleared. */
    private fun resetRecovery() {
        connection.controlTransfer(0x21, 0xFF, 0, intf.id, null, 0, 2_000)
        clearHalt(bulkIn)
        clearHalt(bulkOut)
    }

    companion object {
        const val SECTOR = 2352
        /* Older Android caps one bulk transfer at 16 KB. */
        private const val CHUNK = 16_384
    }
}
