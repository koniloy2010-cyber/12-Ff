package com.example.xkb.hook

import android.media.AudioFormat
import android.media.AudioRecord
import com.example.xkb.diag.DiagRingLogger
import com.example.xkb.dsp.DspEngineFacade
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Upgraded in-process AudioRecord hook adapter for owned/authorized app processes.
 * Features:
 *  - All 3 AudioRecord.read() overloads (FloatArray, ShortArray, direct ByteBuffer).
 *  - Sliding 64-frame deduplication bitset to block duplicate AND out-of-order frame re-processing.
 *  - Per-frame overhead tracking and thread-safe init/release state transitions.
 */
class OwnedStreamHookAdapter(
    private val dspEngine: DspEngineFacade,
    private val logger: DiagRingLogger,
    private val onExecutionMeasured: ((elapsedNanos: Long, succeeded: Boolean) -> Unit)? = null,
    private val onDuplicatePrevented: (() -> Unit)? = null
) : AudioHookAdapter {

    @Volatile private var activeApi: AudioApiType = AudioApiType.AUDIO_RECORD_PCM16
    private val initialized = AtomicBoolean(false)

    // Sliding deduplication window guarded by a tiny synchronized block (zero allocations)
    private val guardLock = Any()
    private var maxGenerationSeen: Long = -1L
    private var seenWindowMask: Long = 0L

    val doubleProcessPrevented = AtomicLong(0L)
    val lastOverheadNanos = AtomicLong(0L)

    override val targetKind: HookTargetKind = HookTargetKind.OWNED_AUDIO_STREAM

    override val descriptor: AdapterDescriptor
        get() = AdapterDescriptor(
            id = ADAPTER_ID,
            name = "Owned Stream Hook Adapter",
            apiType = activeApi,
            installState = if (initialized.get()) HookInstallState.ACTIVE_OWNED_PROCESS
            else HookInstallState.NOT_INSTALLED,
            requiresVirtualHost = false,
            summary = "Authorized in-process AudioRecord hook (FloatArray / ShortArray / ByteBuffer) with sliding-window anti-double-process guard.",
            targetSymbol = "android.media.AudioRecord#read",
            priority = 100
        )

    override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean {
        val channelMask = if (channelCount == 2) AudioFormat.CHANNEL_IN_STEREO
        else AudioFormat.CHANNEL_IN_MONO
        val floatMinBuf = try {
            AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_FLOAT)
        } catch (_: Throwable) {
            AudioRecord.ERROR_BAD_VALUE
        }
        activeApi = if (floatMinBuf > 0) {
            AudioApiType.AUDIO_RECORD_FLOAT
        } else {
            AudioApiType.AUDIO_RECORD_PCM16
        }

        val ok = dspEngine.configure(sampleRate, channelCount, frameSize)
        initialized.set(ok)
        resetGenerationGuard()
        logger.log(
            "HOOK",
            "OwnedStreamHookAdapter init ok=$ok api=${activeApi.label} sr=$sampleRate ch=$channelCount frame=$frameSize"
        )
        return ok
    }

    fun resetGenerationGuard() {
        synchronized(guardLock) {
            maxGenerationSeen = -1L
            seenWindowMask = 0L
        }
    }

    /**
     * Thread-safe sliding 64-slot generation guard.
     * Rejects exact duplicates and stale out-of-order replays within the last 64 frames.
     */
    internal fun acquireGeneration(generationId: Long): Boolean {
        if (generationId < 0L) return true
        val accepted = synchronized(guardLock) {
            if (maxGenerationSeen < 0L) {
                maxGenerationSeen = generationId
                seenWindowMask = 1L
                true
            } else if (generationId > maxGenerationSeen) {
                val shift = generationId - maxGenerationSeen
                seenWindowMask = if (shift >= 64L) 1L else ((seenWindowMask shl shift.toInt()) or 1L)
                maxGenerationSeen = generationId
                true
            } else {
                val age = maxGenerationSeen - generationId
                if (age >= 64L) {
                    false
                } else {
                    val bit = 1L shl age.toInt()
                    if ((seenWindowMask and bit) != 0L) {
                        false
                    } else {
                        seenWindowMask = seenWindowMask or bit
                        true
                    }
                }
            }
        }
        if (!accepted) {
            doubleProcessPrevented.incrementAndGet()
            onDuplicatePrevented?.invoke()
        }
        return accepted
    }

    private inline fun executeMeasured(block: () -> Int): Int {
        val start = System.nanoTime()
        return try {
            val result = block()
            val elapsed = (System.nanoTime() - start).coerceAtLeast(0L)
            lastOverheadNanos.set(elapsed)
            onExecutionMeasured?.invoke(elapsed, result >= 0)
            result
        } catch (t: Throwable) {
            val elapsed = (System.nanoTime() - start).coerceAtLeast(0L)
            lastOverheadNanos.set(elapsed)
            onExecutionMeasured?.invoke(elapsed, false)
            logger.log("ERR", "OwnedStreamHookAdapter processing error: ${t.message}")
            -1
        }
    }

    override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int {
        if (!initialized.get() || frameCount <= 0) return 0
        if (!acquireGeneration(generationId)) return 0
        return executeMeasured { dspEngine.processFloat(buffer, frameCount) }
    }

    override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int {
        if (!initialized.get() || frameCount <= 0) return 0
        if (!acquireGeneration(generationId)) return 0
        return executeMeasured { dspEngine.processInt16(buffer, frameCount) }
    }

    override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int {
        if (!initialized.get() || frameCount <= 0) return 0
        if (!acquireGeneration(generationId)) return 0
        return executeMeasured { dspEngine.processDirectFloatBuffer(buffer, frameCount) }
    }

    fun readAndProcessFloat(
        record: AudioRecord,
        dest: FloatArray,
        channelCount: Int,
        generationId: Long
    ): Int {
        val read = record.read(dest, 0, dest.size, AudioRecord.READ_BLOCKING)
        if (read <= 0) return read
        val frames = read / channelCount.coerceAtLeast(1)
        interceptFloat(dest, frames, generationId)
        return read
    }

    fun readAndProcessInt16(
        record: AudioRecord,
        dest: ShortArray,
        channelCount: Int,
        generationId: Long
    ): Int {
        val read = record.read(dest, 0, dest.size)
        if (read <= 0) return read
        val frames = read / channelCount.coerceAtLeast(1)
        interceptInt16(dest, frames, generationId)
        return read
    }

    fun readAndProcessByteBuffer(
        record: AudioRecord,
        dest: ByteBuffer,
        channelCount: Int,
        bytesPerSample: Int,
        generationId: Long
    ): Int {
        dest.clear()
        val readBytes = record.read(dest, dest.capacity())
        if (readBytes <= 0) return readBytes
        dest.limit(readBytes)
        dest.position(0)
        if (bytesPerSample == 4 && dest.isDirect) {
            val frames = readBytes / (4 * channelCount.coerceAtLeast(1))
            interceptDirectFloat(dest, frames, generationId)
        }
        return readBytes
    }

    override fun release() {
        if (initialized.compareAndSet(true, false)) {
            logger.log("HOOK", "OwnedStreamHookAdapter released")
        }
        resetGenerationGuard()
    }

    companion object {
        const val ADAPTER_ID = "owned_stream_hook"
    }
}
