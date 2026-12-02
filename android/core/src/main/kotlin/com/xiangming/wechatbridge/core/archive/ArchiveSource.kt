package com.xiangming.wechatbridge.core.archive

import com.xiangming.wechatbridge.core.WeChatReadException
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Random-access bytes of one ZIP. Android heaps are far smaller than a Mac's
 * `Data(mappedIfSafe)`, so the parser never loads the whole archive: it reads
 * the tail, the central directory, and then streams each entry.
 */
interface ArchiveSource : Closeable {
    val size: Long

    /** Fills `dest[off, off+len)` from absolute `position`, or throws. */
    fun readFully(position: Long, dest: ByteArray, off: Int = 0, len: Int = dest.size - off)

    override fun close() {}

    companion object {
        fun of(bytes: ByteArray): ArchiveSource = ByteArraySource(bytes)
        fun open(file: File): ArchiveSource = FileChannelSource(file)
    }
}

private class ByteArraySource(private val bytes: ByteArray) : ArchiveSource {
    override val size: Long get() = bytes.size.toLong()
    override fun readFully(position: Long, dest: ByteArray, off: Int, len: Int) {
        if (position < 0 || len < 0 || position > size - len) throw WeChatReadException.invalid("read past end")
        System.arraycopy(bytes, position.toInt(), dest, off, len)
    }
}

private class FileChannelSource(file: File) : ArchiveSource {
    private val channel: FileChannel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
    override val size: Long = channel.size()

    override fun readFully(position: Long, dest: ByteArray, off: Int, len: Int) {
        if (position < 0 || len < 0 || position > size - len) throw WeChatReadException.invalid("read past end")
        val buffer = ByteBuffer.wrap(dest, off, len)
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw WeChatReadException.invalid("file shrank while reading")
            at += n
        }
    }

    override fun close() = channel.close()
}
