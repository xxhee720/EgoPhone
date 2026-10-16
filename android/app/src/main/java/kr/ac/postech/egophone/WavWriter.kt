package kr.ac.postech.egophone

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Streams 16-bit PCM to a .wav file; the header sizes are patched in close(). */
class WavWriter(private val file: File, private val sampleRate: Int, private val channels: Int) {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var dataBytes = 0L
    private var buf = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

    init {
        out.write(ByteArray(44)) // placeholder header
    }

    fun write(samples: ShortArray, count: Int) {
        val need = count * 2
        if (buf.capacity() < need) buf = ByteBuffer.allocate(need).order(ByteOrder.LITTLE_ENDIAN)
        buf.clear()
        for (i in 0 until count) buf.putShort(samples[i])
        out.write(buf.array(), 0, need)
        dataBytes += need
    }

    fun close() {
        out.flush()
        out.close()
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header(dataBytes))
        }
    }

    private fun header(dataLen: Long): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = sampleRate * channels * 2
        b.put("RIFF".toByteArray())
        b.putInt((36 + dataLen).toInt())
        b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray())
        b.putInt(16)
        b.putShort(1)                       // PCM
        b.putShort(channels.toShort())
        b.putInt(sampleRate)
        b.putInt(byteRate)
        b.putShort((channels * 2).toShort()) // block align
        b.putShort(16)                      // bits per sample
        b.put("data".toByteArray())
        b.putInt(dataLen.toInt())
        return b.array()
    }
}
