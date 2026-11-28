package com.seif.wassel

import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.BitSet

/* ================= Transfer protocol core (pure JVM, unit tested) ================= */

object Proto {
    const val VERSION = 1
    const val CHUNK = 4 * 1024 * 1024           // 4 MB chunk = one resume unit
    const val MAGIC = 0x57534C31                // "WSL1" chunk frame magic
    const val IO_BUF = 256 * 1024               // 256 KB I/O pieces
    const val SOCK_BUF = 1024 * 1024            // 1 MB socket buffers
    const val DATA_STREAMS = 4                  // parallel data sockets
    const val HEADER_LEN = 20                   // magic(4) fileId(4) offset(8) len(4)

    data class FileEntry(val id: Int, val name: String, val dir: String, val size: Long)

    data class Chunk(val fileId: Int, val index: Int, val offset: Long, val len: Int)

    fun chunkCount(size: Long): Int = if (size <= 0) 0 else ((size + CHUNK - 1) / CHUNK).toInt()

    /** All chunks of a file. */
    fun chunksOf(f: FileEntry): List<Chunk> {
        val n = chunkCount(f.size)
        val out = ArrayList<Chunk>(n)
        for (i in 0 until n) {
            val off = i.toLong() * CHUNK
            val len = minOf(CHUNK.toLong(), f.size - off).toInt()
            out.add(Chunk(f.id, i, off, len))
        }
        return out
    }

    /** Work list = every chunk the receiver does not already have. Zero-byte files never appear (no data). */
    fun planWork(files: List<FileEntry>, have: Map<Int, BitSet>): List<Chunk> {
        val out = ArrayList<Chunk>()
        for (f in files) for (c in chunksOf(f)) {
            val bs = have[f.id]
            if (bs == null || !bs.get(c.index)) out.add(c)
        }
        return out
    }

    fun bitsetToB64(b: BitSet, bits: Int): String {
        val bytes = (bits + 7) / 8
        val arr = b.toByteArray()
        val full = if (arr.size >= bytes) arr.copyOf(bytes) else arr.copyOf(bytes) // pad
        return java.util.Base64.getEncoder().encodeToString(full)
    }

    fun b64ToBitset(s: String): BitSet = BitSet.valueOf(java.util.Base64.getMimeDecoder().decode(s))

    /* ---------- chunk frame over a data socket ---------- */

    fun writeHeader(out: OutputStream, fileId: Int, offset: Long, len: Int) {
        val b = java.nio.ByteBuffer.allocate(HEADER_LEN)
        b.putInt(MAGIC); b.putInt(fileId); b.putLong(offset); b.putInt(len)
        out.write(b.array())
    }

    /** End-of-stream marker on a data socket. */
    fun writeEnd(out: OutputStream) { writeHeader(out, -1, 0L, 0); out.flush() }

    data class Frame(val fileId: Int, val offset: Long, val len: Int)

    /** Returns null on clean end-of-stream marker; throws EOF when the socket dies mid-frame. */
    fun readHeader(inp: InputStream): Frame? {
        val b = ByteArray(HEADER_LEN)
        readFully(inp, b, 0, HEADER_LEN)
        val bb = java.nio.ByteBuffer.wrap(b)
        val magic = bb.int
        if (magic != MAGIC) throw java.io.IOException("bad chunk magic: " + Integer.toHexString(magic))
        val fileId = bb.int
        val offset = bb.long
        val len = bb.int
        if (fileId == -1 && len == 0) return null
        if (len <= 0 || len > CHUNK) throw java.io.IOException("bad chunk len $len")
        return Frame(fileId, offset, len)
    }

    fun readFully(inp: InputStream, b: ByteArray, off: Int, len: Int) {
        var got = 0
        while (got < len) {
            val r = inp.read(b, off + got, len - got)
            if (r < 0) throw EOFException("socket closed (${got}/${len})")
            got += r
        }
    }

    /* ---------- control channel JSON lines ---------- */

    fun helloMsg(name: String, session: String) =
        JSONObject().put("t", "hello").put("v", VERSION).put("name", name).put("session", session).toString()

    fun manifestMsg(files: List<FileEntry>): String {
        val arr = JSONArray()
        for (f in files) arr.put(JSONObject().put("i", f.id).put("n", f.name).put("d", f.dir).put("s", f.size))
        return JSONObject().put("t", "manifest").put("files", arr).toString()
    }

    fun parseManifest(o: JSONObject): List<FileEntry> {
        val arr = o.getJSONArray("files")
        val out = ArrayList<FileEntry>(arr.length())
        for (k in 0 until arr.length()) {
            val f = arr.getJSONObject(k)
            out.add(FileEntry(f.getInt("i"), f.getString("n"), f.optString("d", ""), f.getLong("s")))
        }
        return out
    }

    /** Receiver -> sender: which chunks already sit on disk per file, and which files are fully done. */
    fun planMsg(have: Map<Int, BitSet>, counts: Map<Int, Int>, done: Set<Int>): String {
        val arr = JSONArray()
        for (id in (have.keys + done).toSortedSet()) {
            arr.put(JSONObject().put("i", id).put("have", bitsetToB64(have[id] ?: BitSet(), counts[id] ?: 0)).put("done", done.contains(id)))
        }
        return JSONObject().put("t", "plan").put("files", arr).toString()
    }

    data class Plan(val have: Map<Int, BitSet>, val done: Set<Int>)

    fun parsePlan(o: JSONObject): Plan {
        val have = HashMap<Int, BitSet>()
        val done = HashSet<Int>()
        val arr = o.getJSONArray("files")
        for (k in 0 until arr.length()) {
            val f = arr.getJSONObject(k)
            val id = f.getInt("i")
            if (f.optBoolean("done")) done.add(id)
            val s = f.optString("have", "")
            if (s.isNotEmpty()) have[id] = b64ToBitset(s)
        }
        return Plan(have, done)
    }

    fun progressMsg(doneBytes: Long) = JSONObject().put("t", "p").put("d", doneBytes).toString()
    fun simpleMsg(type: String) = JSONObject().put("t", type).toString()
    fun errMsg(m: String) = JSONObject().put("t", "err").put("m", m.take(300)).toString()

    /* ---------- live speed meter: sliding window over stamped byte counts ---------- */

    class SpeedMeter(private val windowMs: Long = 1500) {
        private val stamps = ArrayDeque<LongArray>() // [timeMs, totalBytes]
        @Synchronized fun add(totalBytes: Long, now: Long = System.currentTimeMillis()) {
            stamps.addLast(longArrayOf(now, totalBytes))
            while (stamps.size > 2 && now - stamps.first()[0] > windowMs * 2) stamps.removeFirst()
        }
        /** Bytes/sec over the trailing window; 0 when there is not enough data yet. */
        @Synchronized fun bps(now: Long = System.currentTimeMillis()): Double {
            if (stamps.size < 2) return 0.0
            var i = stamps.size - 1
            val newest = stamps.last()
            while (i > 0 && now - stamps.elementAt(i)[0] < windowMs) i--
            val old = stamps.elementAt(i)
            val dt = newest[0] - old[0]
            if (dt <= 0) return 0.0
            return (newest[1] - old[1]) * 1000.0 / dt
        }
    }

    /* ---------- display formatting (always Latin digits) ---------- */

    fun fmtBytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
        b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0)
        else -> "%.2f GB".format(b / 1073741824.0)
    }

    fun fmtSpeed(bps: Double): String = when {
        bps < 1024 * 1024 -> "%.1f KB/s".format(bps / 1024.0)
        else -> "%.1f MB/s".format(bps / 1048576.0)
    }

    fun fmtEta(sec: Long): String = when {
        sec <= 0 -> "…"
        sec < 60 -> "${sec}s"
        sec < 3600 -> "%d:%02d".format(sec / 60, sec % 60)
        else -> "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
    }

    /** Safe relative file name: strips path separators and parent refs from a peer-supplied name/dir. */
    fun safeName(s: String): String = s.replace('\\', '/').split('/').last().ifBlank { "file" }.replace(Regex("[\u0000-\u001f]"), "").take(120)
    fun safeDir(s: String): String = s.split('/').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/") { safeName(it) }.take(160)
}
