package com.musicsync.tagio

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Random access to the original file: a raw path or an Android file descriptor. */
interface Target {
    fun size(): Long
    fun read(dst: ByteBuffer, position: Long): Int
    fun write(src: ByteBuffer, position: Long): Int
    fun truncate(size: Long)
    fun sync()
}

class ChannelTarget(private val read: FileChannel, private val write: FileChannel = read) : Target {
    override fun size() = read.size()
    override fun read(dst: ByteBuffer, position: Long) = read.read(dst, position)
    override fun write(src: ByteBuffer, position: Long) = write.write(src, position)
    override fun truncate(size: Long) {
        write.truncate(size)
    }
    override fun sync() = write.force(true)
}

class WriteResult(val bytesWritten: Long, val resized: Boolean)

/**
 * Copies an edited scratch file over the original in place, writing only the byte range that
 * changed. The original keeps its identity (inode, MediaStore id), and a tag edit that fits the
 * existing padding touches a few KB. The overwritten bytes are saved to [backup] first and
 * written back if anything fails.
 */
object WriteBack {
    private const val BLOCK = 64 * 1024

    private fun readFully(t: Target, buf: ByteBuffer, pos: Long) {
        var p = pos
        while (buf.hasRemaining()) {
            val n = t.read(buf, p)
            if (n < 0) break
            p += n
        }
        buf.flip()
    }

    private fun writeFully(t: Target, buf: ByteBuffer, pos: Long) {
        var p = pos
        while (buf.hasRemaining()) p += t.write(buf, p)
    }

    /** First and last+1 differing offsets of [edited] vs [target] over their common length. */
    private fun diffRange(edited: FileChannel, target: Target, common: Long): LongArray? {
        val a = ByteBuffer.allocate(BLOCK)
        val b = ByteBuffer.allocate(BLOCK)
        var first = -1L
        var last = -1L
        var pos = 0L
        while (pos < common) {
            val len = minOf(BLOCK.toLong(), common - pos).toInt()
            a.clear().limit(len)
            b.clear().limit(len)
            while (a.hasRemaining()) if (edited.read(a, pos + a.position()) < 0) break
            a.flip()
            readFully(target, b, pos)
            if (a != b) {
                for (i in 0 until len) {
                    if (a.get(i) != b.get(i)) {
                        if (first < 0) first = pos + i
                        last = pos + i + 1
                    }
                }
            }
            pos += len
        }
        return if (first < 0) null else longArrayOf(first, last)
    }

    private fun copyRange(from: FileChannel, to: Target, start: Long, end: Long) {
        val buf = ByteBuffer.allocate(BLOCK)
        var pos = start
        while (pos < end) {
            buf.clear().limit(minOf(BLOCK.toLong(), end - pos).toInt())
            while (buf.hasRemaining()) if (from.read(buf, pos + buf.position()) < 0) throw IOException("short read at $pos")
            buf.flip()
            writeFully(to, buf, pos)
            pos += buf.limit()
        }
    }

    fun apply(edited: File, target: Target, backup: File): WriteResult {
        RandomAccessFile(edited, "r").channel.use { src ->
            val newLen = src.size()
            val oldLen = target.size()
            val common = minOf(newLen, oldLen)
            val diff = diffRange(src, target, common)
            if (diff == null && newLen == oldLen) return WriteResult(0, false)
            val start = diff?.get(0) ?: common
            val end = if (newLen == oldLen) diff!![1] else newLen
            val backupEnd = if (newLen == oldLen) end else oldLen

            RandomAccessFile(backup, "rw").channel.use { bak ->
                bak.truncate(0)
                val buf = ByteBuffer.allocate(BLOCK)
                var pos = start
                while (pos < backupEnd) {
                    buf.clear().limit(minOf(BLOCK.toLong(), backupEnd - pos).toInt())
                    readFully(target, buf, pos)
                    if (buf.limit() == 0) break
                    while (buf.hasRemaining()) bak.write(buf)
                    pos += buf.limit()
                }
                bak.force(true)
                try {
                    copyRange(src, target, start, end)
                    if (newLen < oldLen) target.truncate(newLen)
                    target.sync()
                    if (target.size() != newLen || diffRange(src, target, newLen) != null) {
                        throw IOException("verification after write failed")
                    }
                } catch (e: Exception) {
                    try {
                        copyRange(bak, object : Target by target {
                            override fun write(src: ByteBuffer, position: Long) = target.write(src, position + start)
                        }, 0, bak.size())
                        target.truncate(oldLen)
                        target.sync()
                    } catch (restore: Exception) {
                        e.addSuppressed(restore)
                    }
                    throw e
                }
            }
            backup.delete()
            return WriteResult(end - start, newLen != oldLen)
        }
    }
}
