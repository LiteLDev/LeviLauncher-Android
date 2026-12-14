package org.levimc.launcher.core.minecraft

import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

internal object GxCoreLibraryBundle {
    private const val END_HEADER_SIZE = 22
    private const val END_SIGNATURE = 0x06054b50
    private const val CENTRAL_HEADER_SIZE = 46
    private const val CENTRAL_SIGNATURE = 0x02014b50
    private const val LOCAL_HEADER_SIZE = 30

    fun extract(bundle: File, fileName: String, output: File) {
        val entryName = "lib/$fileName"
        FileInputStream(bundle).use { input ->
            input.channel.position(findEntryOffset(input.channel, entryName))
            ZipInputStream(input.buffered()).use { zip ->
                val entry = zip.nextEntry
                if (entry?.name != entryName || entry.size <= 0L) {
                    throw ZipException("Invalid $fileName entry in libgxcore.so")
                }
                val copied = output.outputStream().use { zip.copyTo(it, 256 * 1024) }
                if (copied != entry.size) {
                    throw ZipException("Incomplete $fileName entry in libgxcore.so")
                }
            }
        }
    }

    private fun findEntryOffset(channel: FileChannel, name: String): Long {
        val endOffset = channel.size() - END_HEADER_SIZE
        if (endOffset < 0) throw ZipException("Missing runtime bundle in libgxcore.so")
        val end = channel.readAt(endOffset, END_HEADER_SIZE)
        if (end.getInt(0) != END_SIGNATURE || end.unsignedShort(20) != 0) {
            throw ZipException("Missing runtime bundle in libgxcore.so")
        }
        val directoryStart = end.unsignedInt(16)
        val directorySize = end.unsignedInt(12)
        if (directoryStart + directorySize != endOffset) {
            throw ZipException("Invalid runtime bundle directory in libgxcore.so")
        }

        val expectedName = name.toByteArray(Charsets.UTF_8)
        var offset = directoryStart
        while (offset < endOffset) {
            if (endOffset - offset < CENTRAL_HEADER_SIZE) {
                throw ZipException("Incomplete runtime bundle directory in libgxcore.so")
            }
            val header = channel.readAt(offset, CENTRAL_HEADER_SIZE)
            if (header.getInt(0) != CENTRAL_SIGNATURE) {
                throw ZipException("Invalid runtime bundle entry in libgxcore.so")
            }
            val nameLength = header.unsignedShort(28)
            val nameOffset = offset + CENTRAL_HEADER_SIZE
            offset = nameOffset + nameLength + header.unsignedShort(30) + header.unsignedShort(32)
            if (offset > endOffset) {
                throw ZipException("Incomplete runtime bundle entry in libgxcore.so")
            }
            if (nameLength == expectedName.size &&
                channel.readAt(nameOffset, nameLength).array().contentEquals(expectedName)
            ) {
                val localOffset = header.unsignedInt(42)
                if (localOffset + LOCAL_HEADER_SIZE > directoryStart) {
                    throw ZipException("Invalid offset for $name in libgxcore.so")
                }
                return localOffset
            }
        }
        throw ZipException("$name is missing from libgxcore.so")
    }

    private fun FileChannel.readAt(offset: Long, size: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        position(offset)
        while (buffer.hasRemaining()) {
            if (read(buffer) <= 0) throw EOFException("Incomplete runtime bundle in libgxcore.so")
        }
        return buffer
    }

    private fun ByteBuffer.unsignedShort(offset: Int): Int = getShort(offset).toInt() and 0xffff

    private fun ByteBuffer.unsignedInt(offset: Int): Long = getInt(offset).toLong() and 0xffffffffL
}