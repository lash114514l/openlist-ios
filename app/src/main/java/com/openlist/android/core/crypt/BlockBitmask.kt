package com.openlist.android.core.crypt

import java.util.Base64
import kotlinx.serialization.Serializable

/**
 * Compact LSB-first bitmask tracking which Rclone Crypt ciphertext blocks (65,552 B each)
 * are present on disk.
 */
@Serializable
data class BlockBitmask(
    val bytesBase64: String,
    val totalBlocks: Long,
) {
    /**
     * Returns whether [blockIndex] is marked present in this bitmask.
     */
    fun isSet(blockIndex: Long): Boolean {
        if (blockIndex < 0L || blockIndex >= totalBlocks) return false
        val byteIndex64 = blockIndex ushr 3
        if (byteIndex64 >= Int.MAX_VALUE.toLong()) return false
        val bytes = normalizedBytes()
        val byteIndex = byteIndex64.toInt()
        if (byteIndex >= bytes.size) return false
        val mask = 1 shl (blockIndex and 7L).toInt()
        return (bytes[byteIndex].toInt() and mask) != 0
    }

    /**
     * Alias for [isSet].
     */
    fun contains(blockIndex: Long): Boolean = isSet(blockIndex)

    /**
     * Returns a new [BlockBitmask] with [blockIndex] marked present.
     */
    fun set(blockIndex: Long): BlockBitmask {
        if (blockIndex < 0L || blockIndex >= totalBlocks) return this
        val byteIndex64 = blockIndex ushr 3
        if (byteIndex64 >= Int.MAX_VALUE.toLong()) return this
        val bytes = normalizedBytes()
        val byteIndex = byteIndex64.toInt()
        if (byteIndex >= bytes.size) return this
        val mask = 1 shl (blockIndex and 7L).toInt()
        bytes[byteIndex] = (bytes[byteIndex].toInt() or mask).toByte()
        maskTrailingUnusedBits(bytes, totalBlocks)
        return BlockBitmask(
            bytesBase64 = Base64.getEncoder().encodeToString(bytes),
            totalBlocks = totalBlocks,
        )
    }

    /**
     * Returns a new [BlockBitmask] with every block in `[start..endInclusive]` marked present.
     */
    fun setRange(start: Long, endInclusive: Long): BlockBitmask {
        if (totalBlocks <= 0L) return this
        val clampedStart = maxOf(0L, start)
        val clampedEnd = minOf(totalBlocks - 1L, endInclusive)
        if (clampedStart > clampedEnd) return this

        val bytes = normalizedBytes()
        var idx = clampedStart
        while (idx <= clampedEnd) {
            val byteIndex = (idx ushr 3).toInt()
            if (byteIndex >= bytes.size) break
            val bitOffset = (idx and 7L).toInt()
            if (bitOffset == 0 && idx + 7L <= clampedEnd) {
                bytes[byteIndex] = 0xFF.toByte()
                idx += 8L
            } else {
                bytes[byteIndex] = (bytes[byteIndex].toInt() or (1 shl bitOffset)).toByte()
                idx += 1L
            }
        }
        maskTrailingUnusedBits(bytes, totalBlocks)
        return BlockBitmask(
            bytesBase64 = Base64.getEncoder().encodeToString(bytes),
            totalBlocks = totalBlocks,
        )
    }

    /**
     * Returns a new [BlockBitmask] with every valid index in [indices] marked present in a
     * single Base64 decode/encode pass.
     */
    fun setAll(indices: Collection<Long>): BlockBitmask {
        if (totalBlocks <= 0L || indices.isEmpty()) return this
        val bytes = normalizedBytes()
        var mutated = false
        for (blockIndex in indices) {
            if (blockIndex < 0L || blockIndex >= totalBlocks) continue
            val byteIndex64 = blockIndex ushr 3
            if (byteIndex64 >= Int.MAX_VALUE.toLong()) continue
            val byteIndex = byteIndex64.toInt()
            if (byteIndex >= bytes.size) continue
            val mask = 1 shl (blockIndex and 7L).toInt()
            val prev = bytes[byteIndex].toInt() and 0xFF
            val next = prev or mask
            if (next != prev) {
                bytes[byteIndex] = next.toByte()
                mutated = true
            }
        }
        if (!mutated) return this
        maskTrailingUnusedBits(bytes, totalBlocks)
        return BlockBitmask(
            bytesBase64 = Base64.getEncoder().encodeToString(bytes),
            totalBlocks = totalBlocks,
        )
    }

    /**
     * Counts how many valid blocks in `[0 until totalBlocks]` are marked present.
     */
    fun presentCount(): Long {
        if (totalBlocks <= 0L) return 0L
        val bytes = normalizedBytes()
        if (bytes.isEmpty()) return 0L

        val fullByteCount64 = totalBlocks ushr 3
        val trailingBits = (totalBlocks and 7L).toInt()
        val fullBytesToScan = minOf(fullByteCount64, bytes.size.toLong()).toInt()

        var count = 0L
        for (i in 0 until fullBytesToScan) {
            count += Integer.bitCount(bytes[i].toInt() and 0xFF).toLong()
        }
        if (trailingBits > 0 && fullByteCount64 < bytes.size.toLong()) {
            val validMask = (1 shl trailingBits) - 1
            count += Integer.bitCount(bytes[fullByteCount64.toInt()].toInt() and validMask).toLong()
        }
        return count
    }

    /**
     * Returns `true` if all blocks are present (`totalBlocks == 0L` is complete by definition).
     */
    fun isComplete(): Boolean {
        if (totalBlocks <= 0L) return true
        return presentCount() == totalBlocks
    }

    /**
     * Returns completion ratio in `[0.0, 1.0]` (`1.0` when `totalBlocks == 0L`).
     */
    fun completionFraction(): Double {
        if (totalBlocks <= 0L) return 1.0
        return minOf(1.0, presentCount().toDouble() / totalBlocks.toDouble())
    }

    /**
     * Returns contiguous missing block ranges (inclusive) within `[from..toInclusive]`.
     */
    fun missingBlockRanges(
        from: Long = 0L,
        toInclusive: Long = totalBlocks - 1L,
    ): List<LongRange> {
        if (totalBlocks <= 0L) return emptyList()
        val start = maxOf(0L, from)
        val end = minOf(totalBlocks - 1L, toInclusive)
        if (start > end) return emptyList()

        val bytes = normalizedBytes()
        val ranges = ArrayList<LongRange>()
        var missingStart: Long? = null

        var idx = start
        while (idx <= end) {
            val byteIndex = (idx ushr 3).toInt()
            val bitOffset = (idx and 7L).toInt()

            if (byteIndex >= bytes.size) {
                if (missingStart == null) missingStart = idx
                break
            }

            val b = bytes[byteIndex].toInt() and 0xFF
            if (bitOffset == 0 && idx + 7L <= end) {
                if (b == 0xFF) {
                    val mStart = missingStart
                    if (mStart != null) {
                        ranges.add(mStart..(idx - 1L))
                        missingStart = null
                    }
                    idx += 8L
                    continue
                }
                if (b == 0x00) {
                    if (missingStart == null) missingStart = idx
                    idx += 8L
                    continue
                }
            }

            val isPresent = (b and (1 shl bitOffset)) != 0
            if (isPresent) {
                val mStart = missingStart
                if (mStart != null) {
                    ranges.add(mStart..(idx - 1L))
                    missingStart = null
                }
            } else if (missingStart == null) {
                missingStart = idx
            }
            idx += 1L
        }

        val tailStart = missingStart
        if (tailStart != null) {
            ranges.add(tailStart..end)
        }
        return ranges
    }

    /**
     * Returns a copy of the normalized underlying bitmask bytes with trailing unused bits masked.
     */
    fun rawBytes(): ByteArray = normalizedBytes()

    private fun normalizedBytes(): ByteArray {
        val required = requiredByteCount(totalBlocks)
        if (required == 0) return ByteArray(0)
        val decoded = if (bytesBase64.isEmpty()) {
            ByteArray(0)
        } else {
            try {
                Base64.getDecoder().decode(bytesBase64)
            } catch (_: IllegalArgumentException) {
                ByteArray(0)
            }
        }
        val normalized = if (decoded.size == required) {
            decoded
        } else {
            decoded.copyOf(required)
        }
        maskTrailingUnusedBits(normalized, totalBlocks)
        return normalized
    }

    companion object {
        fun empty(totalBlocks: Long): BlockBitmask {
            val safeTotal = maxOf(0L, totalBlocks)
            val bytes = ByteArray(requiredByteCount(safeTotal))
            return BlockBitmask(
                bytesBase64 = if (bytes.isEmpty()) "" else Base64.getEncoder().encodeToString(bytes),
                totalBlocks = safeTotal,
            )
        }

        fun fromBytes(raw: ByteArray, totalBlocks: Long): BlockBitmask {
            val safeTotal = maxOf(0L, totalBlocks)
            val required = requiredByteCount(safeTotal)
            val normalized = if (required == 0) {
                ByteArray(0)
            } else {
                raw.copyOf(required).also { maskTrailingUnusedBits(it, safeTotal) }
            }
            return BlockBitmask(
                bytesBase64 = if (normalized.isEmpty()) "" else Base64.getEncoder().encodeToString(normalized),
                totalBlocks = safeTotal,
            )
        }

        private fun requiredByteCount(totalBlocks: Long): Int {
            if (totalBlocks <= 0L) return 0
            val byteCount64 = ((totalBlocks - 1L) ushr 3) + 1L
            return minOf(byteCount64, Int.MAX_VALUE.toLong()).toInt()
        }

        private fun maskTrailingUnusedBits(bytes: ByteArray, totalBlocks: Long) {
            if (totalBlocks <= 0L || bytes.isEmpty()) return
            val rem = (totalBlocks and 7L).toInt()
            if (rem > 0) {
                val validMask = (1 shl rem) - 1
                bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() and validMask).toByte()
            }
        }
    }
}
