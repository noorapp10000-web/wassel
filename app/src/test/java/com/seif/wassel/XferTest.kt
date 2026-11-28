package com.seif.wassel

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.BitSet

class XferTest {

    @Test fun chunkCounts() {
        assertEquals(0, Proto.chunkCount(0))
        assertEquals(1, Proto.chunkCount(1))
        assertEquals(1, Proto.chunkCount(Proto.CHUNK.toLong()))
        assertEquals(2, Proto.chunkCount(Proto.CHUNK + 1L))
        assertEquals(3, Proto.chunkCount(Proto.CHUNK * 2L + 5))
    }

    @Test fun chunkOffsetsAndLens() {
        val f = Proto.FileEntry(0, "a.bin", "", Proto.CHUNK * 2L + 5)
        val cs = Proto.chunksOf(f)
        assertEquals(3, cs.size)
        assertEquals(0L, cs[0].offset)
        assertEquals(Proto.CHUNK, cs[0].len)
        assertEquals(Proto.CHUNK.toLong(), cs[1].offset)
        assertEquals(5, cs[2].len)
    }

    @Test fun planWorkSkipsReceived() {
        val f = Proto.FileEntry(0, "a.bin", "", Proto.CHUNK * 3L)
        val have = BitSet(3); have.set(1)
        val work = Proto.planWork(listOf(f), mapOf(0 to have))
        assertEquals(2, work.size)
        assertTrue(work.none { it.index == 1 })
        // nothing known -> all chunks
        assertEquals(3, Proto.planWork(listOf(f), emptyMap()).size)
    }

    @Test fun frameRoundTrip() {
        val out = ByteArrayOutputStream()
        Proto.writeHeader(out, 7, 123456789L, 4096)
        Proto.writeEnd(out)
        val inp = ByteArrayInputStream(out.toByteArray())
        val fr = Proto.readHeader(inp)!!
        assertEquals(7, fr.fileId); assertEquals(123456789L, fr.offset); assertEquals(4096, fr.len)
        assertNull(Proto.readHeader(inp))
    }

    @Test fun frameRejectsGarbage() {
        val inp = ByteArrayInputStream(ByteArray(20) { 42 })
        try { Proto.readHeader(inp); fail("should throw") } catch (e: java.io.IOException) { }
    }

    @Test fun bitsetB64RoundTrip() {
        val b = BitSet(37); b.set(0); b.set(3); b.set(36)
        val s = Proto.bitsetToB64(b, 37)
        val back = Proto.b64ToBitset(s)
        assertTrue(back.get(0)); assertTrue(back.get(3)); assertTrue(back.get(36)); assertFalse(back.get(1))
    }

    @Test fun manifestRoundTripArabic() {
        val files = listOf(
            Proto.FileEntry(0, "فيديو العرس.mp4", "حفلات/٢٠٢٦", 123456789L),
            Proto.FileEntry(1, "notes.txt", "", 42L),
        )
        val parsed = Proto.parseManifest(JSONObject(Proto.manifestMsg(files)))
        assertEquals(2, parsed.size)
        assertEquals("فيديو العرس.mp4", parsed[0].name)
        assertEquals("حفلات/٢٠٢٦", parsed[0].dir)
        assertEquals(123456789L, parsed[0].size)
        assertEquals(42L, parsed[1].size)
    }

    @Test fun planRoundTrip() {
        val have = mapOf(0 to BitSet(5).apply { set(0); set(2) })
        val plan = Proto.parsePlan(JSONObject(Proto.planMsg(have, mapOf(0 to 5), setOf(1))))
        assertTrue(plan.done.contains(1))
        val bs = plan.have[0]!!
        assertTrue(bs.get(0)); assertTrue(bs.get(2)); assertFalse(bs.get(1))
    }

    @Test fun speedMeterMath() {
        val m = Proto.SpeedMeter(1000)
        val t0 = 1_000_000L
        m.add(0, t0)
        m.add(50 * 1024 * 1024L, t0 + 1000)  // 50 MB in 1s
        val bps = m.bps(t0 + 1000)
        assertEquals(50 * 1024 * 1024.0, bps, 1.0)
    }

    @Test fun safeNames() {
        assertEquals("evil.txt", Proto.safeName("../../evil.txt"))
        assertEquals("evil.txt", Proto.safeName("..\\..\\evil.txt"))
        assertEquals("", Proto.safeDir("../../.."))
        assertEquals("a/b", Proto.safeDir("a/b"))
        assertEquals("a", Proto.safeDir("a/./."))
    }

    @Test fun fmt() {
        assertEquals("512 B", Proto.fmtBytes(512))
        assertEquals("1.0 MB", Proto.fmtBytes(1048576))
        assertEquals("50.0 MB/s", Proto.fmtSpeed(50 * 1048576.0))
        assertEquals("59s", Proto.fmtEta(59))
        assertEquals("1:05", Proto.fmtEta(65))
    }
}
