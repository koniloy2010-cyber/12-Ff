package com.example.xkb.hook

import com.example.xkb.diag.DiagRingLogger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe modular hook registration and lifecycle manager.
 * Prevents duplicate hook IDs, enforces hardware-derived slot caps,
 * mirrors registrations into the native C++ runtime when loaded,
 * tracks per-hook execution overhead, and supports clean shutdown/removal.
 */
class HookRegistry(
    private val logger: DiagRingLogger,
    maxSlots: Int = 16
) {
    private class Entry(
        val id: String,
        val adapter: AudioHookAdapter,
        val priority: Int,
        val enabled: AtomicBoolean = AtomicBoolean(true),
        val callCount: AtomicLong = AtomicLong(0L),
        val failureCount: AtomicLong = AtomicLong(0L),
        val totalNanos: AtomicLong = AtomicLong(0L),
        val lastNanos: AtomicLong = AtomicLong(0L),
        val peakNanos: AtomicLong = AtomicLong(0L),
        val doubleProcessPrevented: AtomicLong = AtomicLong(0L)
    )

    private val maxHookSlots = AtomicInteger(maxSlots.coerceIn(4, 32))
    private val entries = ConcurrentHashMap<String, Entry>()
    private val lock = Any()

    fun setMaxSlots(limit: Int) {
        maxHookSlots.set(limit.coerceIn(4, 32))
    }

    fun getMaxSlots(): Int = maxHookSlots.get()

    fun register(adapter: AudioHookAdapter, priority: Int = adapter.descriptor.priority): HookRegistrationStatus {
        val id = adapter.descriptor.id.trim()
        if (id.isEmpty()) return HookRegistrationStatus.INVALID_ARGUMENT

        synchronized(lock) {
            if (entries.containsKey(id)) {
                logger.log("REGISTRY", "Rejected duplicate hook registration id=$id")
                return HookRegistrationStatus.DUPLICATE_ID
            }
            if (entries.size >= maxHookSlots.get()) {
                logger.log("REGISTRY", "Registry full (${entries.size}/${maxHookSlots.get()}); rejected id=$id")
                return HookRegistrationStatus.REGISTRY_FULL
            }

            entries[id] = Entry(id = id, adapter = adapter, priority = priority)

            // Mirror to native C++ runtime registry when available (non-fatal if absent)
            if (NativeHookRuntimeBridge.isNativeLoaded() && NativeHookRuntimeBridge.isRuntimeInitialized()) {
                val nativeCode = NativeHookRuntimeBridge.registerHookSafe(
                    id = id,
                    targetSymbol = adapter.descriptor.targetSymbol.ifBlank { adapter.descriptor.apiType.name },
                    kind = adapter.targetKind,
                    priority = priority
                )
                if (nativeCode != 0) {
                    logger.log("REGISTRY", "Native mirror register id=$id returned code=$nativeCode")
                }
            }

            logger.log("REGISTRY", "Registered hook id=$id kind=${adapter.targetKind} priority=$priority")
            return HookRegistrationStatus.OK
        }
    }

    fun unregister(id: String): HookRegistrationStatus {
        if (id.isBlank()) return HookRegistrationStatus.INVALID_ARGUMENT
        val removed = synchronized(lock) { entries.remove(id) } ?: return HookRegistrationStatus.NOT_FOUND

        runCatching { removed.adapter.release() }
            .onFailure { logger.log("ERR", "Exception releasing hook id=$id: ${it.message}") }

        if (NativeHookRuntimeBridge.isNativeLoaded() && NativeHookRuntimeBridge.isRuntimeInitialized()) {
            NativeHookRuntimeBridge.unregisterHookSafe(id)
        }
        logger.log("REGISTRY", "Unregistered hook id=$id")
        return HookRegistrationStatus.OK
    }

    fun setEnabled(id: String, enabled: Boolean): HookRegistrationStatus {
        val entry = entries[id] ?: return HookRegistrationStatus.NOT_FOUND
        entry.enabled.set(enabled)
        if (NativeHookRuntimeBridge.isNativeLoaded() && NativeHookRuntimeBridge.isRuntimeInitialized()) {
            NativeHookRuntimeBridge.setHookEnabledSafe(id, enabled)
        }
        logger.log("REGISTRY", "Hook id=$id enabled=$enabled")
        return HookRegistrationStatus.OK
    }

    fun isEnabled(id: String): Boolean = entries[id]?.enabled?.get() == true

    fun getAdapter(id: String): AudioHookAdapter? = entries[id]?.adapter

    fun contains(id: String): Boolean = entries.containsKey(id)

    fun count(): Int = entries.size

    fun listSorted(): List<AudioHookAdapter> =
        entries.values.sortedByDescending { it.priority }.map { it.adapter }

    fun listDescriptors(): List<AdapterDescriptor> =
        entries.values.sortedByDescending { it.priority }.map { entry ->
            val d = entry.adapter.descriptor
            if (entry.enabled.get()) d else d.copy(installState = HookInstallState.DISABLED)
        }

    fun listHookInfo(): List<RegisteredHookInfo> =
        entries.values.sortedByDescending { it.priority }.map { entry ->
            val calls = entry.callCount.get()
            val total = entry.totalNanos.get()
            val desc = entry.adapter.descriptor
            RegisteredHookInfo(
                id = entry.id,
                name = desc.name,
                kind = entry.adapter.targetKind,
                targetSymbol = desc.targetSymbol,
                priority = entry.priority,
                enabled = entry.enabled.get(),
                installState = if (entry.enabled.get()) desc.installState else HookInstallState.DISABLED,
                metrics = HookMetricsSnapshot(
                    callCount = calls,
                    failureCount = entry.failureCount.get(),
                    lastOverheadNanos = entry.lastNanos.get(),
                    peakOverheadNanos = entry.peakNanos.get(),
                    avgOverheadNanos = if (calls > 0L) total / calls else 0L,
                    doubleProcessPrevented = entry.doubleProcessPrevented.get()
                )
            )
        }

    fun recordExecution(id: String, elapsedNanos: Long, succeeded: Boolean) {
        val entry = entries[id] ?: return
        val safeNanos = elapsedNanos.coerceAtLeast(0L)
        entry.callCount.incrementAndGet()
        entry.totalNanos.addAndGet(safeNanos)
        entry.lastNanos.set(safeNanos)
        while (true) {
            val prev = entry.peakNanos.get()
            if (safeNanos <= prev || entry.peakNanos.compareAndSet(prev, safeNanos)) break
        }
        if (!succeeded) {
            entry.failureCount.incrementAndGet()
        }
    }

    fun recordDoubleProcessPrevented(id: String) {
        entries[id]?.doubleProcessPrevented?.incrementAndGet()
    }

    fun releaseAll(clearEntries: Boolean = false) {
        synchronized(lock) {
            val snapshot = entries.values.sortedBy { it.priority }
            for (entry in snapshot) {
                runCatching { entry.adapter.release() }
                    .onFailure { logger.log("ERR", "Release error for hook ${entry.id}: ${it.message}") }
                if (clearEntries && NativeHookRuntimeBridge.isNativeLoaded() && NativeHookRuntimeBridge.isRuntimeInitialized()) {
                    NativeHookRuntimeBridge.unregisterHookSafe(entry.id)
                }
            }
            if (clearEntries) {
                entries.clear()
                logger.log("REGISTRY", "All hooks unregistered and released")
            }
        }
    }
}
