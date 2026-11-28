package com.seif.wassel

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/* ================= Transfer engine: send + receive sessions ================= */

enum class Stage { Idle, ScanningQr, Joining, Connecting, Transferring, Hosting, WaitingPeer, Receiving, Done, Error }

/** Compose-observable transfer state. */
object St {
    var screen by mutableStateOf(0)               // 0 home, 1 send, 2 receive
    var stage by mutableStateOf(Stage.Idle)
    var error by mutableStateOf("")
    var peerName by mutableStateOf("")
    var qrText by mutableStateOf("")
    var netInfo by mutableStateOf("")
    var totalBytes by mutableLongStateOf(0L)
    var doneBytes by mutableLongStateOf(0L)
    var speedBps by mutableStateOf(0.0)
    var etaSec by mutableLongStateOf(-1L)
    var fileCount by mutableStateOf(0)
    var doneFileCount by mutableStateOf(0)
    var currentFile by mutableStateOf("")
    var skippedFiles by mutableStateOf(0)
    var avgSpeedBps by mutableStateOf(0.0)
    var elapsedSec by mutableStateOf(0L)
    val perFile = ConcurrentHashMap<Int, AtomicLong>()
    val fileNames = ConcurrentHashMap<Int, String>()
    val fileSizes = ConcurrentHashMap<Int, Long>()
    var uiTick by mutableLongStateOf(0L)
    fun bump() { uiTick++ }
    fun reset() {
        stage = Stage.Idle; error = ""; peerName = ""; qrText = ""; netInfo = ""
        totalBytes = 0; doneBytes = 0; speedBps = 0.0; etaSec = -1
        fileCount = 0; doneFileCount = 0; currentFile = ""; skippedFiles = 0; avgSpeedBps = 0.0; elapsedSec = 0
        perFile.clear(); fileNames.clear(); fileSizes.clear()
    }
}

data class Pick(val uri: String, val name: String, val size: Long, val dir: String)

object Picks {
    val list = androidx.compose.runtime.mutableStateListOf<Pick>()
    fun total() = list.sumOf { it.size }
}

object Engine {
    @Volatile var cancel = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var host: Link.Host? = null
    private var join: Link.Join? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private var server: ServerSocket? = null
    @Volatile private var running = false
    private val doneAtomic = AtomicLong(0)
    private val nameSeen = ConcurrentHashMap.newKeySet<String>()

    fun deviceName(ctx: Context): String { val id = Identity.get(ctx); return id.name }
    fun isRunning() = running

    private fun lock(ctx: Context) {
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wassel:transfer").apply { acquire(4 * 3600 * 1000L) }
        } catch (e: Throwable) {}
    }

    fun cancelSession() {
        cancel = true
        try { server?.close() } catch (e: Throwable) {}
        for (s in sockets) try { s.close() } catch (e: Throwable) {}
    }

    private fun cleanup() {
        cancelSession()
        try { host?.close() } catch (e: Throwable) {}
        try { join?.release() } catch (e: Throwable) {}
        host = null; join = null
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (e: Throwable) {}
        wakeLock = null
        running = false
    }

    private fun ctl(sock: Socket): Pair<BufferedReader, BufferedWriter> {
        sock.tcpNoDelay = true
        return BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)) to
            BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
    }

    private fun sendLine(w: BufferedWriter, s: String) { w.write(s); w.write("\n"); w.flush() }

    private fun readLine(r: BufferedReader, timeoutMs: Int, sock: Socket): String {
        sock.soTimeout = timeoutMs
        try { return r.readLine() ?: throw java.io.IOException("peer closed") }
        finally { try { sock.soTimeout = 0 } catch (e: Throwable) {} }
    }

    /* ================================ SENDER ================================ */

    fun startSend(ctx: Context, payload: LinkPayload) {
        if (running) return
        running = true
        St.reset(); St.peerName = payload.name
        val appCtx = ctx.applicationContext
        lock(appCtx)
        Thread {
            var fail: String? = null
            val startedAt = System.currentTimeMillis()
            try {
                St.stage = Stage.Joining; St.bump()
                val j = Link.Join(appCtx); join = j
                j.join(payload)
                St.stage = Stage.Connecting; St.bump()
                var control: Socket? = null
                var lastErr: Throwable? = null
                for (i in 1..25) {
                    if (cancel) throw Cancelled()
                    try {
                        val s = j.socket()
                        s.connect(InetSocketAddress(payload.ip, payload.port), 3000)
                        control = s; break
                    } catch (e: Throwable) { lastErr = e; Thread.sleep(400) }
                }
                val sock = control ?: throw LinkFail("connect", lastErr?.message ?: "unreachable")
                sockets.add(sock)
                val (r, w) = ctl(sock)
                val session = "%08x".format(System.nanoTime() and 0xffffffffL)
                sendLine(w, Proto.helloMsg(deviceName(appCtx), session))
                val hi = JSONObject(readLine(r, 15_000, sock))
                St.peerName = hi.optString("name", St.peerName)
                val files = Picks.list.mapIndexed { i, p -> Proto.FileEntry(i, p.name, p.dir, p.size) }
                files.forEach { St.fileNames[it.id] = it.name; St.fileSizes[it.id] = it.size; St.perFile[it.id] = AtomicLong(0) }
                sendLine(w, Proto.manifestMsg(files))
                val plan = Proto.parsePlan(JSONObject(readLine(r, 30_000, sock)))
                var resumedBytes = 0L
                for ((id, bs) in plan.have) {
                    val f = files.firstOrNull { it.id == id } ?: continue
                    val chunks = Proto.chunksOf(f)
                    var i = bs.nextSetBit(0)
                    while (i >= 0) { resumedBytes += chunks[i].len; St.perFile[id]?.addAndGet(chunks[i].len.toLong()); i = bs.nextSetBit(i + 1) }
                }
                val doneSum = files.filter { plan.done.contains(it.id) }.sumOf { it.size }
                for (f in files) if (plan.done.contains(f.id)) St.perFile[f.id]?.set(f.size)
                val workFiles = files.filter { !plan.done.contains(it.id) }
                St.skippedFiles = files.size - workFiles.size
                St.fileCount = files.size
                St.doneFileCount = St.skippedFiles
                St.totalBytes = files.sumOf { it.size }
                doneAtomic.set(resumedBytes + doneSum)
                St.doneBytes = doneAtomic.get()
                St.bump()
                // 4 parallel data sockets, tagged so the receiver can label them
                val dataSocks = ArrayList<Socket>()
                for (i in 0 until Proto.DATA_STREAMS) {
                    val s = j.socket()
                    s.tcpNoDelay = true
                    s.sendBufferSize = Proto.SOCK_BUF
                    s.connect(InetSocketAddress(payload.ip, payload.port), 5000)
                    s.getOutputStream().write(("WSDATA $session\n").toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().flush()
                    sockets.add(s); dataSocks.add(s)
                }
                St.stage = Stage.Transferring; St.bump()
                val work = Proto.planWork(workFiles, plan.have)
                val meter = Proto.SpeedMeter()
                meter.add(doneAtomic.get())
                val reporter = Thread {
                    while (!cancel && St.stage == Stage.Transferring) {
                        try {
                            Thread.sleep(500)
                            val d = doneAtomic.get()
                            meter.add(d)
                            val sp = meter.bps()
                            St.doneBytes = d
                            St.speedBps = sp
                            St.etaSec = if (sp > 0 && St.totalBytes > d) ((St.totalBytes - d) / sp).toLong() else -1
                            St.bump()
                        } catch (e: Throwable) { break }
                    }
                }
                reporter.isDaemon = true; reporter.start()
                val cursor = AtomicInteger(0)
                val err = java.util.concurrent.atomic.AtomicReference<Throwable?>()
                val threads = dataSocks.map { ds ->
                    Thread {
                        var curUri: String? = null
                        var curIn: InputStream? = null
                        var curPos = 0L
                        val buf = ByteArray(Proto.IO_BUF)
                        try {
                            val out = ds.getOutputStream()
                            while (!cancel && err.get() == null) {
                                val idx = cursor.getAndIncrement()
                                if (idx >= work.size) break
                                val c = work[idx]
                                val pick = Picks.list[c.fileId]
                                if (curUri != pick.uri) {
                                    try { curIn?.close() } catch (e: Throwable) {}
                                    curIn = appCtx.contentResolver.openInputStream(Uri.parse(pick.uri)) ?: throw java.io.IOException("cannot open " + pick.name)
                                    curUri = pick.uri; curPos = 0
                                }
                                if (curPos != c.offset) {
                                    val fi = curIn
                                    var ok = false
                                    if (fi is java.io.FileInputStream) { try { fi.channel.position(c.offset); ok = true } catch (e: Throwable) {} }
                                    if (!ok) {
                                        var left = c.offset - curPos
                                        while (left > 0) {
                                            val sk = curIn!!.skip(left)
                                            if (sk <= 0) { if (curIn!!.read() < 0) break else left-- } else left -= sk
                                        }
                                    }
                                    curPos = c.offset
                                }
                                St.currentFile = pick.name
                                Proto.writeHeader(out, c.fileId, c.offset, c.len)
                                var left = c.len
                                while (left > 0) {
                                    if (cancel || err.get() != null) break
                                    val rd = curIn!!.read(buf, 0, minOf(buf.size, left))
                                    if (rd < 0) throw java.io.IOException("source ended early: " + pick.name)
                                    out.write(buf, 0, rd)
                                    curPos += rd; left -= rd
                                    doneAtomic.addAndGet(rd.toLong())
                                    St.perFile[c.fileId]?.addAndGet(rd.toLong())
                                }
                            }
                            if (!cancel && err.get() == null) Proto.writeEnd(out)
                        } catch (e: Throwable) {
                            err.compareAndSet(null, e)
                        } finally {
                            try { curIn?.close() } catch (e: Throwable) {}
                        }
                    }
                }
                threads.forEach { it.start() }
                threads.forEach { it.join() }
                err.get()?.let { throw java.io.IOException(it.message ?: "stream failed") }
                if (cancel) throw Cancelled()
                // final ack from the receiver
                val deadline = System.currentTimeMillis() + 180_000
                var acked = false
                while (System.currentTimeMillis() < deadline) {
                    val line = try { readLine(r, 10_000, sock) } catch (e: java.net.SocketTimeoutException) { continue }
                    when (JSONObject(line).optString("t")) {
                        "done" -> { acked = true; break }
                        "err" -> throw java.io.IOException("receiver error")
                        "cancel" -> throw Cancelled()
                    }
                }
                if (!acked) throw java.io.IOException("no confirmation")
                St.doneFileCount = St.fileCount
                St.doneBytes = doneAtomic.get()
                St.speedBps = 0.0
                val el = (System.currentTimeMillis() - startedAt) / 1000
                St.elapsedSec = el
                St.avgSpeedBps = if (el > 0) doneAtomic.get() / el.toDouble() else 0.0
                St.stage = Stage.Done
            } catch (c: Cancelled) {
                St.stage = Stage.Idle
            } catch (t: Throwable) {
                fail = if (t is LinkFail) t.stage + (if (t.message != null) " " + t.message else "") else (t.message ?: t.javaClass.simpleName)
                St.stage = Stage.Error
            } finally {
                cleanup()
                if (fail != null) St.error = fail ?: ""
                St.bump()
            }
        }.also { it.isDaemon = true; it.name = "wassel-send" }.start()
    }

    /* ================================ RECEIVER ================================ */

    fun startReceive(ctx: Context) {
        if (running) return
        running = true
        St.reset()
        val appCtx = ctx.applicationContext
        lock(appCtx)
        Thread {
            var fail: String? = null
            val startedAt = System.currentTimeMillis()
            val partsDir = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "parts").apply { mkdirs() }
            try {
                try { partsDir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 7L * 86400_000) it.delete() } } catch (e: Throwable) {}
                if (!Link.locationOn(appCtx)) throw LinkFail("location_off")
                St.stage = Stage.Hosting; St.bump()
                val h = Link.Host(appCtx); host = h
                val (ssid, pass) = h.start()
                Thread.sleep(700)
                var ip = Link.localIp()
                if (ip == null) { Thread.sleep(1500); ip = Link.localIp() }
                if (ip == null) throw LinkFail("hotspot", "no ip")
                val srv = ServerSocket(0); server = srv
                St.netInfo = ssid + " / " + pass
                St.qrText = LinkPayload(ssid, pass, ip, srv.localPort, deviceName(appCtx)).encode()
                St.stage = Stage.WaitingPeer; St.bump()
                srv.soTimeout = 10 * 60 * 1000
                val control = srv.accept(); sockets.add(control)
                val (r, w) = ctl(control)
                val hello = JSONObject(readLine(r, 30_000, control))
                if (hello.optString("t") != "hello") throw java.io.IOException("bad hello")
                val session = hello.optString("session", "")
                St.peerName = hello.optString("name", ""); St.bump()
                sendLine(w, JSONObject().put("t", "hi").put("name", deviceName(appCtx)).toString())
                val man = JSONObject(readLine(r, 60_000, control))
                if (man.optString("t") != "manifest") throw java.io.IOException("bad manifest")
                val files = Proto.parseManifest(man)
                files.forEach { St.fileNames[it.id] = it.name; St.fileSizes[it.id] = it.size; St.perFile[it.id] = AtomicLong(0) }
                St.fileCount = files.size
                St.totalBytes = files.sumOf { it.size }
                // resume: part files on disk keyed by name+size
                val have = HashMap<Int, BitSet>()
                val doneSet = HashSet<Int>()
                val parts = HashMap<Int, PartFile>()
                var resumedBytes = 0L
                for (f in files) {
                    val pf = PartFile.open(partsDir, f) ?: continue
                    parts[f.id] = pf
                    val bs = pf.loadBits()
                    if (f.size > 0 && bs.cardinality() == Proto.chunkCount(f.size)) {
                        doneSet.add(f.id); St.perFile[f.id]?.set(f.size)
                    } else {
                        have[f.id] = bs
                        val chunks = Proto.chunksOf(f)
                        var i = bs.nextSetBit(0)
                        var sum = 0L
                        while (i >= 0) { sum += chunks[i].len; i = bs.nextSetBit(i + 1) }
                        resumedBytes += sum
                        St.perFile[f.id]?.set(sum)
                    }
                }
                doneAtomic.set(resumedBytes + doneSet.sumOf { id -> files.first { it.id == id }.size })
                St.doneBytes = doneAtomic.get()
                St.doneFileCount = doneSet.size
                St.skippedFiles = doneSet.size
                sendLine(w, Proto.planMsg(have, files.associate { it.id to Proto.chunkCount(it.size) }, doneSet))
                // now the data sockets arrive
                val dataSocks = ArrayList<Socket>()
                srv.soTimeout = 30_000
                while (dataSocks.size < Proto.DATA_STREAMS) {
                    val s = srv.accept()
                    s.tcpNoDelay = true
                    s.receiveBufferSize = Proto.SOCK_BUF
                    s.soTimeout = 15_000
                    val tag = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII)).readLine()
                    s.soTimeout = 0
                    if (tag != "WSDATA " + session) { try { s.close() } catch (e: Throwable) {} ; continue }
                    sockets.add(s); dataSocks.add(s)
                }
                St.stage = Stage.Receiving; St.bump()
                val meter = Proto.SpeedMeter()
                meter.add(doneAtomic.get())
                val saver = Thread {
                    while (!cancel && St.stage == Stage.Receiving) {
                        try { Thread.sleep(2000); parts.values.forEach { it.saveBits() } } catch (e: Throwable) {}
                    }
                }
                saver.isDaemon = true; saver.start()
                val reporter = Thread {
                    while (!cancel && St.stage == Stage.Receiving) {
                        try {
                            Thread.sleep(500)
                            val d = doneAtomic.get()
                            meter.add(d)
                            val sp = meter.bps()
                            St.doneBytes = d
                            St.speedBps = sp
                            St.etaSec = if (sp > 0 && St.totalBytes > d) ((St.totalBytes - d) / sp).toLong() else -1
                            sendLine(w, Proto.progressMsg(d))
                            St.bump()
                        } catch (e: Throwable) { break }
                    }
                }
                reporter.isDaemon = true; reporter.start()
                val err = java.util.concurrent.atomic.AtomicReference<Throwable?>()
                val sinkThreads = dataSocks.map { ds ->
                    Thread {
                        val buf = ByteArray(Proto.IO_BUF)
                        try {
                            val inp = ds.getInputStream()
                            while (!cancel && err.get() == null) {
                                val fr = Proto.readHeader(inp) ?: break
                                val f = files[fr.fileId]
                                val pf = parts.getOrPut(fr.fileId) {
                                    PartFile.open(partsDir, f, create = true) ?: throw java.io.IOException("cannot stage " + f.name)
                                }
                                St.currentFile = f.name
                                var left = fr.len
                                var off = fr.offset
                                while (left > 0) {
                                    val want = minOf(buf.size, left)
                                    Proto.readFully(inp, buf, 0, want)
                                    pf.write(off, buf, want)
                                    off += want; left -= want
                                    doneAtomic.addAndGet(want.toLong())
                                    St.perFile[fr.fileId]?.addAndGet(want.toLong())
                                }
                                pf.mark(fr)
                            }
                        } catch (e: Throwable) {
                            if (!cancel) err.compareAndSet(null, e)
                        }
                    }
                }
                sinkThreads.forEach { it.start() }
                sinkThreads.forEach { it.join() }
                err.get()?.let { throw java.io.IOException(it.message ?: "receive failed") }
                if (cancel) throw Cancelled()
                parts.values.forEach { it.saveBits(); it.closeQuietly() }
                nameSeen.clear()
                for (f in files) {
                    if (f.size == 0L) finalizeZero(appCtx, f)
                    else {
                        val key = partKey(f)
                        val part = File(partsDir, "$key.part")
                        if (!part.exists() || part.length() != f.size) throw java.io.IOException("incomplete: " + f.name)
                        moveToDownloads(appCtx, part, f)
                        File(partsDir, "$key.json").delete()
                    }
                    St.doneFileCount++
                    St.bump()
                }
                sendLine(w, Proto.simpleMsg("done"))
                St.speedBps = 0.0
                val el = (System.currentTimeMillis() - startedAt) / 1000
                St.elapsedSec = el
                St.avgSpeedBps = if (el > 0) doneAtomic.get() / el.toDouble() else 0.0
                St.stage = Stage.Done
                notifyDone(appCtx)
            } catch (c: Cancelled) {
                St.stage = Stage.Idle
            } catch (t: Throwable) {
                fail = when (t) {
                    is LinkFail -> t.stage
                    is java.net.SocketTimeoutException -> "timeout"
                    else -> t.message ?: t.javaClass.simpleName
                }
                St.stage = Stage.Error
            } finally {
                cleanup()
                if (fail != null) St.error = fail ?: ""
                St.bump()
            }
        }.also { it.isDaemon = true; it.name = "wassel-recv" }.start()
    }

    class Cancelled : Exception()

    /* ------------------------- staging + finalize ------------------------- */

    private fun partKey(f: Proto.FileEntry): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update((f.name + "|" + f.size).toByteArray(Charsets.UTF_8))
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    class PartFile private constructor(f: Proto.FileEntry, private val raf: RandomAccessFile?, private val bits: BitSet, private val meta: File) {
        private val lock = Any()
        private val size = f.size
        fun loadBits(): BitSet = bits
        fun write(off: Long, buf: ByteArray, len: Int) { synchronized(lock) { val r = raf ?: return; r.seek(off); r.write(buf, 0, len) } }
        fun mark(fr: Proto.Frame) { synchronized(lock) { bits.set((fr.offset / Proto.CHUNK).toInt()) } }
        fun saveBits() {
            synchronized(lock) {
                try {
                    val o = JSONObject()
                    o.put("s", size)
                    o.put("have", Proto.bitsetToB64(bits, Proto.chunkCount(size)))
                    meta.writeText(o.toString())
                } catch (e: Throwable) {}
            }
        }
        fun closeQuietly() { try { raf?.close() } catch (e: Throwable) {} }
        companion object {
            fun open(dir: File, f: Proto.FileEntry, create: Boolean = false): PartFile? {
                if (f.size == 0L) return null
                val key = run {
                    val md = MessageDigest.getInstance("SHA-1")
                    md.update((f.name + "|" + f.size).toByteArray(Charsets.UTF_8))
                    md.digest().take(8).joinToString("") { "%02x".format(it) }
                }
                val part = File(dir, "$key.part")
                val meta = File(dir, "$key.json")
                val bits = BitSet(Proto.chunkCount(f.size))
                if (part.exists() && meta.exists()) {
                    try {
                        val o = JSONObject(meta.readText())
                        if (o.optLong("s") == f.size && part.length() >= f.size) {
                            val hv = o.optString("have", "")
                            if (hv.isNotEmpty()) bits.or(Proto.b64ToBitset(hv))
                            return PartFile(f, RandomAccessFile(part, "rw"), bits, meta)
                        }
                    } catch (e: Throwable) {}
                    part.delete(); meta.delete()
                }
                if (!create) return null
                return try {
                    val raf = RandomAccessFile(part, "rw")
                    raf.setLength(f.size)
                    PartFile(f, raf, bits, meta)
                } catch (e: Throwable) { null }
            }
        }
    }

    private fun relPath(dir: String) = "Download/Wassel" + (if (dir.isNotBlank()) "/$dir" else "")

    private fun nameTaken(ctx: Context, dir: String, name: String): Boolean {
        val rp = relPath(dir)
        if (Build.VERSION.SDK_INT < 29) return File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Wassel" + (if (dir.isNotBlank()) "/$dir" else "") + "/$name").exists()
        return try {
            val sel = MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?"
            ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID), sel, arrayOf(name, "$rp/"), null)?.use { it.moveToFirst() } == true
        } catch (e: Throwable) { false }
    }

    private fun uniqueName(ctx: Context, dir: String, name: String): String {
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var candidate = name
        var i = 1
        while (nameTaken(ctx, dir, candidate) || !nameSeen.add(candidate)) { candidate = "$base (${i++})$ext" }
        return candidate
    }

    private fun finalizeZero(ctx: Context, f: Proto.FileEntry) {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues()
            v.put(MediaStore.Downloads.DISPLAY_NAME, uniqueName(ctx, f.dir, f.name))
            v.put(MediaStore.Downloads.RELATIVE_PATH, relPath(f.dir) + "/")
            v.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Wassel" + if (f.dir.isNotBlank()) "/" + f.dir else "")
            dir.mkdirs()
            File(dir, uniqueName(ctx, f.dir, f.name)).createNewFile()
        }
    }

    private fun moveToDownloads(ctx: Context, part: File, f: Proto.FileEntry) {
        val name = uniqueName(ctx, f.dir, f.name)
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues()
            v.put(MediaStore.Downloads.DISPLAY_NAME, name)
            v.put(MediaStore.Downloads.RELATIVE_PATH, relPath(f.dir) + "/")
            v.put(MediaStore.Downloads.MIME_TYPE, mimeOf(f.name))
            v.put(MediaStore.Downloads.IS_PENDING, 1)
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("mediastore insert failed")
            (ctx.contentResolver.openOutputStream(uri) ?: throw java.io.IOException("mediastore write failed")).use { out ->
                part.inputStream().use { it.copyTo(out, Proto.IO_BUF) }
            }
            part.delete()
            v.clear(); v.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Wassel" + if (f.dir.isNotBlank()) "/" + f.dir else "")
            dir.mkdirs()
            val dest = File(dir, name)
            part.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out, Proto.IO_BUF) } }
            part.delete()
        }
    }

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "")
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
    }

    private fun notifyDone(ctx: Context) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.createNotificationChannel(android.app.NotificationChannel("xfer", "Wassel", android.app.NotificationManager.IMPORTANCE_DEFAULT))
            val n = androidx.core.app.NotificationCompat.Builder(ctx, "xfer")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("اكتمل الاستلام ✅")
                .setContentText("${St.fileCount} ملف • " + Proto.fmtBytes(St.totalBytes))
                .setAutoCancel(true).build()
            nm.notify(7, n)
        } catch (e: Throwable) {}
    }
}
