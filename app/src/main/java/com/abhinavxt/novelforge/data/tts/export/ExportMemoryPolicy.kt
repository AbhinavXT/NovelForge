package com.abhinavxt.novelforge.data.tts.export

/**
 * Pure memory rules for the export (design "Engine sharing and memory"). No Android types: callers read
 * ActivityManager and file sizes and pass them in, so every decision is unit-testable.
 */
object ExportMemoryPolicy {
    /** What the device reports (ActivityManager.MemoryInfo / memoryClass / isLowRamDevice). */
    data class DeviceMemory(
        val availBytes: Long,
        val memoryClassMb: Int,
        val lowRam: Boolean,
    )

    /** How many character-voice models may stay loaded next to the narrator. */
    data class CastPlan(
        val maxResidentExtras: Int,
        val oneAtATime: Boolean,
        /** False when the narrator model does not fit next to the reader's resident model; callers may wait or warn. */
        val narratorFits: Boolean = true,
    )

    /** Rough resident size of a model: ONNX weights are mapped plus runtime buffers. */
    const val RSS_FACTOR = 1.5
    const val RSS_OVERHEAD_BYTES = 40L * 1024 * 1024

    /** Memory left to the rest of the system and the app while the export runs. */
    const val RESERVE_BYTES = 350L * 1024 * 1024

    /** Upper bound of extra models resident at once, like the reader's own cast cache. */
    const val MAX_EXTRAS = 2

    /** Models at or above this file size are "heavy" (Kokoro/Matcha class); Piper voices are 15-120 MB. */
    const val HEAVY_BYTES = 150L * 1024 * 1024

    fun residentBytes(modelFileBytes: Long): Long = (modelFileBytes * RSS_FACTOR).toLong() + RSS_OVERHEAD_BYTES

    /**
     * Loads the narrator plus as many of [extraModelBytes] (file sizes of the distinct cast models, in cast order)
     * as the budget allows, at least one so a cast job always works (then models are swapped one at a time).
     * The narrator stays loaded either way.
     */
    fun planCast(
        narratorBytes: Long,
        extraModelBytes: List<Long>,
        mem: DeviceMemory,
        /**
         * File size of a model the reader keeps resident that [DeviceMemory.availBytes] does NOT already exclude
         * (0 = none). The production factory passes 0: ActivityManager's availMem is measured while the reader's model
         * is loaded, so it is already counted; subtracting it again would double-count.
         */
        readerModelBytes: Long = 0,
    ): CastPlan {
        var room = mem.availBytes - RESERVE_BYTES
        if (readerModelBytes > 0) room -= residentBytes(readerModelBytes)
        if (mem.lowRam || mem.memoryClassMb in 1..128) room /= 2
        val narratorFits = room >= residentBytes(narratorBytes)
        if (extraModelBytes.isEmpty()) return CastPlan(0, false, narratorFits)
        var budget = room - residentBytes(narratorBytes)
        var fit = 0
        for (b in extraModelBytes.sortedDescending().take(MAX_EXTRAS)) {
            // Largest first: if the biggest ones fit, any subset does.
            val need = residentBytes(b)
            if (budget >= need) { fit++; budget -= need } else break
        }
        val wanted = minOf(extraModelBytes.size, MAX_EXTRAS)
        val resident = fit.coerceAtLeast(1).coerceAtMost(wanted)
        return CastPlan(resident, oneAtATime = resident < wanted, narratorFits = narratorFits)
    }

    /**
     * Polled through [ExportMemoryGate] by the worker's stop signal, which parks the job as WAITING(LOW_MEMORY).
     *
     * True when the job should wait (WAITING(LOW_MEMORY)) before the next chapter: the reader is speaking, the export
     * model is heavy and memory is short (design: lowRam or avail < 2 x model).
     */
    fun shouldPause(readerPlaying: Boolean, modelFileBytes: Long, mem: DeviceMemory): Boolean {
        if (!readerPlaying || modelFileBytes < HEAVY_BYTES) return false
        return mem.lowRam || mem.availBytes < 2 * modelFileBytes
    }
}
