package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportMemoryGateTest {
    private val mb = 1024L * 1024
    private fun spec(engine: ExportEngine = ExportEngine.SHERPA, model: String? = "kokoro") =
        ExportSpec(voice = VoiceSpec(engine = engine, modelId = model)).toJson()

    private fun gate(
        reader: String?, avail: Long = 300 * mb, lowRam: Boolean = false,
        sizes: Map<String, Long> = mapOf("kokoro" to 300 * mb, "piper" to 60 * mb),
        calls: MutableList<String>? = null,
    ) = ExportMemoryGate(
        readerPlayingModelId = { reader },
        modelBytes = { calls?.add(it); sizes[it] ?: 0L },
        memory = { ExportMemoryPolicy.DeviceMemory(avail, 256, lowRam) },
    )

    @Test fun `heavy model while the reader plays and memory is short pauses`() =
        assertTrue(gate("piper").shouldPause(spec()))

    @Test fun `reader silent never pauses`() = assertFalse(gate(null).shouldPause(spec()))

    @Test fun `plenty of memory does not pause`() = assertFalse(gate("piper", avail = 4000 * mb).shouldPause(spec()))

    @Test fun `low ram device pauses a heavy model`() = assertTrue(gate("piper", avail = 4000 * mb, lowRam = true).shouldPause(spec()))

    @Test fun `light model never pauses`() = assertFalse(gate("kokoro").shouldPause(spec(model = "piper")))

    @Test fun `system voice and unreadable spec never pause`() {
        assertFalse(gate("piper").shouldPause(spec(engine = ExportEngine.SYSTEM, model = null)))
        assertFalse(gate("piper").shouldPause("not json"))
        assertFalse(gate("piper").shouldPause(null))
    }

    @Test fun `model size is looked up once per model`() {
        val calls = mutableListOf<String>()
        val g = gate("piper", calls = calls)
        repeat(5) { g.shouldPause(spec()) }
        assertEquals(listOf("kokoro"), calls)
    }
}
