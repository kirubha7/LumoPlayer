package com.pettagam.player.download

import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream

/** Progress of one part of a multi-part download. */
data class PartProgress(val done: Long, val total: Long) {
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Reads aria2c's control file (`<file>.aria2`), which aria2c keeps up to date while it downloads.
 * It records the piece size, the total size, which pieces are finished, and how far each piece
 * that a connection is currently working on has got (in 16 KiB blocks). From that we can draw an
 * Internet Download Manager-style bar and per-part progress.
 *
 * Format (version 1, big-endian): VER(2) EXT(4) INFOHASH_LEN(4) INFOHASH PIECE_LEN(4) TOTAL(8)
 * UPLOADED(8) BITFIELD_LEN(4) BITFIELD IN_FLIGHT_COUNT(4) then per in-flight piece:
 * INDEX(4) LENGTH(4) BLOCK_BITFIELD_LEN(4) BLOCK_BITFIELD.
 */
object Aria2Parts {

    private const val BLOCK = 16 * 1024L

    /** Bytes finished in each piece, plus the file's total size. */
    class PieceMap(val total: Long, val pieceLength: Long, val doneInPiece: LongArray, val inFlight: IntArray = IntArray(0)) {
        fun sizeOf(i: Int): Long {
            val pieces = doneInPiece.size
            return if (i == pieces - 1) total - pieceLength * (pieces - 1) else pieceLength
        }
        fun isFull(i: Int) = doneInPiece[i] >= sizeOf(i)
    }

    fun read(file: File): PieceMap? = try {
        DataInputStream(FileInputStream(file).buffered()).use { input ->
            val version = input.readUnsignedShort()
            if (version != 1) return null // version 0 uses the phone's byte order; aria2c writes 1
            input.skipBytes(4) // extension flags
            val hashLength = input.readInt()
            input.skipBytes(hashLength)
            val pieceLength = input.readInt().toLong() and 0xFFFFFFFFL
            val total = input.readLong()
            input.readLong() // uploaded bytes (torrents only)
            val bitfieldLength = input.readInt()
            val bitfield = ByteArray(bitfieldLength).also { input.readFully(it) }
            if (pieceLength <= 0 || total <= 0) return null

            val pieces = ((total + pieceLength - 1) / pieceLength).toInt()
            fun sizeOf(index: Int) = if (index == pieces - 1) total - pieceLength * (pieces - 1) else pieceLength
            val done = LongArray(pieces)
            for (i in 0 until pieces) {
                val byte = bitfield.getOrNull(i / 8)?.toInt() ?: 0
                if (byte and (0x80 ushr (i % 8)) != 0) done[i] = sizeOf(i)
            }
            // Pieces a connection is busy with: count their finished 16 KiB blocks.
            val inFlight = input.readInt()
            val busy = ArrayList<Int>()
            repeat(inFlight) {
                val index = input.readInt()
                if (index in 0 until pieces) busy += index
                input.readInt() // piece length
                val blockBitsLength = input.readInt()
                val blockBits = ByteArray(blockBitsLength).also { input.readFully(it) }
                if (index in 0 until pieces && done[index] == 0L) {
                    val blocks = blockBits.sumOf { Integer.bitCount(it.toInt() and 0xFF) }
                    done[index] = (blocks * BLOCK).coerceAtMost(sizeOf(index))
                }
            }
            PieceMap(total, pieceLength, done, busy.sorted().toIntArray())
        }
    } catch (e: Exception) {
        null // aria2c may be rewriting the file right now; try again next time
    }

    /**
     * Splits the file into [parts] equal ranges (aria2c starts one connection at each) and sums each.
     * A small file has fewer pieces than connections; then each piece is its own part.
     */
    fun parts(map: PieceMap, parts: Int): List<PartProgress> {
        val pieces = map.doneInPiece.size
        val n = minOf(parts, pieces).coerceAtLeast(1)
        fun sizeOf(i: Int) = if (i == pieces - 1) map.total - map.pieceLength * (pieces - 1) else map.pieceLength
        // Whole pieces per part, spread evenly, so no part is split mid-piece.
        return (0 until n).map { p ->
            val from = p * pieces / n
            val to = (p + 1) * pieces / n
            var done = 0L
            var total = 0L
            for (i in from until to) {
                done += map.doneInPiece[i]
                total += sizeOf(i)
            }
            PartProgress(done, total)
        }
    }

    /**
     * The file's real segments, as aria2c works on them. Each connection downloads its own range
     * from the start, so every busy piece marks a connection, and the run of finished pieces just
     * before it shows where that connection began. Those starts are remembered between reads, so a
     * finished range stays its own part; when aria2c hands half of a slow range to a free
     * connection, a new start appears and the part count grows to match.
     */
    class SegmentTracker {
        private val starts = java.util.TreeSet<Int>()

        fun parts(map: PieceMap): List<PartProgress> {
            val pieces = map.doneInPiece.size
            if (pieces == 0) return emptyList()
            starts += 0
            for (head in map.inFlight) {
                var s = head
                while (s > 0 && s !in starts && map.isFull(s - 1)) s--
                starts += s
            }
            val list = starts.filter { it < pieces }
            return list.mapIndexed { i, from ->
                val to = list.getOrNull(i + 1) ?: pieces
                var done = 0L
                var total = 0L
                for (p in from until to) {
                    done += map.doneInPiece[p]
                    total += map.sizeOf(p)
                }
                PartProgress(done, total)
            }
        }
    }

    /**
     * How full each slice of the file is, for drawing the pieces bar: one slice per piece,
     * or [maxBuckets] merged slices for big files.
     */
    fun buckets(map: PieceMap, maxBuckets: Int = 240): FloatArray {
        val pieces = map.doneInPiece.size
        val buckets = minOf(pieces, maxBuckets).coerceAtLeast(1)
        val out = FloatArray(buckets)
        if (pieces == 0) return out
        for (b in 0 until buckets) {
            val from = b * pieces / buckets
            val to = maxOf(from + 1, (b + 1) * pieces / buckets)
            var done = 0L
            var size = 0L
            for (i in from until minOf(to, pieces)) {
                done += map.doneInPiece[i]
                size += if (i == pieces - 1) map.total - map.pieceLength * (pieces - 1) else map.pieceLength
            }
            out[b] = if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else 0f
        }
        return out
    }

    /** The control file of the download in progress, if aria2c is running in [dir]. */
    fun currentControlFile(dir: File): File? =
        dir.listFiles { f -> f.name.endsWith(".aria2") }?.maxByOrNull { it.lastModified() }
}
