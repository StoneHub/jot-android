package space.jot.android

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ModelLogicTest {
    @Test fun wordScoreCountsSubstitutionAndInsertion() {
        assertEquals("Word error rate: 0.0%", WordScore.errorRate("Blue folder.", "blue folder"))
        assertEquals("Word error rate: 50.0%", WordScore.errorRate("blue folder", "red folder"))
        assertEquals("Word error rate: 50.0%", WordScore.errorRate("blue folder", "the blue folder"))
    }
    @Test fun melSilenceAndToneHaveWhisperShape() {
        val silence = MelFeatures.extract(FloatArray(16000))
        assertEquals(240000, silence.size)
        assertTrue(silence.all { it == -1.5f })
        val tone = MelFeatures.extract(FloatArray(16000) { kotlin.math.sin(it * 2 * Math.PI * 440 / 16000).toFloat() * 0.1f })
        assertTrue(tone.all { it.isFinite() })
        assertTrue(tone.maxOrNull()!! > silence.maxOrNull()!!)
    }
    @Test fun waveDecoderRejectsUnexpectedRateAndTruncation() {
        val wave = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(40); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(4); putShort(16384); putShort(-16384)
        }.array()
        assertArrayEquals(floatArrayOf(0.5f, -0.5f), PcmWave.decode(wave), 0f)
        assertThrows(IllegalArgumentException::class.java) { PcmWave.decode(wave.copyOf(45)) }
        ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 48000)
        assertThrows(IllegalArgumentException::class.java) { PcmWave.decode(wave) }
    }
    @Test fun whisperQnnOptionsOmitProfilingUnlessRequested() {
        val disabled = WhisperNpu.qnnProviderOptions("/app/lib/arm64", profileCsvPath = null)
        assertEquals("/app/lib/arm64/libQnnHtp.so", disabled["backend_path"])
        assertEquals("balanced", disabled["htp_performance_mode"])
        assertFalse(disabled.containsKey("profiling_level"))
        assertFalse(disabled.containsKey("profiling_file_path"))

        val enabled = WhisperNpu.qnnProviderOptions("/app/lib/arm64", profileCsvPath = "/data/files/qnn.csv")
        assertEquals("basic", enabled["profiling_level"])
        assertEquals("/data/files/qnn.csv", enabled["profiling_file_path"])
    }
    @Test fun cleanupConfigSkipsRewriteWhenUnchanged() {
        val dir = java.nio.file.Files.createTempDirectory("jot-cleanup-config").toFile()
        try {
            val file = java.io.File(dir, "jot-genie-config.json")
            assertTrue(CleanupNpu.writeTextIfChanged(file, """{"v":1}"""))
            val oldStamp = 1_700_000_000_000L
            assertTrue(file.setLastModified(oldStamp))
            assertFalse(CleanupNpu.writeTextIfChanged(file, """{"v":1}"""))
            assertEquals(oldStamp, file.lastModified())
            assertTrue(CleanupNpu.writeTextIfChanged(file, """{"v":2}"""))
            assertEquals("""{"v":2}""", file.readText())
            // Corrupted / invalid UTF-8 existing config is repaired on next load.
            file.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00))
            assertTrue(CleanupNpu.writeTextIfChanged(file, """{"v":2}"""))
            assertEquals("""{"v":2}""", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
