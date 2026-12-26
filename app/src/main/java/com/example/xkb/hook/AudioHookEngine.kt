package com.example.xkb.hook

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import com.example.xkb.compat.FreeFireCompatibilityModule
import com.example.xkb.compat.FreeFireCompatibilityReport
import com.example.xkb.diag.DiagRingLogger
import com.example.xkb.dsp.DspBackendType
import com.example.xkb.dsp.DspEngineFacade
import com.example.xkb.dsp.DspParams
import com.example.xkb.dsp.NativeDspBridge
import com.example.xkb.hardware.HardwareCapabilityReport
import com.example.xkb.hardware.HardwareOptimizer
import com.example.xkb.hardware.OptimizationProfile
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Replacement Modular Advanced Hook Engine (v2.0).
 * Replaces the legacy monolithic Hook Engine with:
 *  - Thread-safe HookRegistry preventing duplicate registration and enabling clean removal.
 *  - HardwareOptimizer & thermal-aware adaptation across Android 10–16 (API 29–36).
 *  - NativeHookRuntimeBridge integration for ARM64/ARMv7 symbol probing and native telemetry.
 *  - Game-decoupled FreeFireCompatibilityModule (no hardcoded single-version assumptions).
 *  - Explicit lifecycle state machine with idempotent initialization and clean recovery/shutdown.
 *
 * Strictly zero anti-cheat bypasses, zero stealth injection, zero network calls, zero disk recording.
 */
class AudioHookEngine(
    private val context: Context,
    private val logger: DiagRingLogger = DiagRingLogger(capacity = 80),
    hostBridge: VirtualizationHostBridge = DefaultNoHostBridge,
    private val config: HookEngineConfig = HookEngineConfig()
) {
    val dspEngine = DspEngineFacade(preferNative = config.preferNativeBackend)
    val hardwareOptimizer = HardwareOptimizer(context = context, logger = logger)
    val registry = HookRegistry(logger = logger, maxSlots = config.maxRegisteredHooks)

    private val ownedAdapter = OwnedStreamHookAdapter(
        dspEngine = dspEngine,
        logger = logger,
        onExecutionMeasured = { nanos, ok ->
            registry.recordExecution(OwnedStreamHookAdapter.ADAPTER_ID, nanos, ok)
        },
        onDuplicatePrevented = {
            registry.recordDoubleProcessPrevented(OwnedStreamHookAdapter.ADAPTER_ID)
        }
    )

    private val aaudioProbe = AaudioRuntimeProbeAdapter { dspEngine.probeNativeApis() }
    private val openSlProbe = OpenSlEsRuntimeProbeAdapter { dspEngine.probeNativeApis() }
    private val hostAdapter = AuthorizedHostBoundaryAdapter(
        targetPackageProvider = { targetPackageRef.get() },
        hostBridge = hostBridge
    )
    private val sandboxAdapter = SandboxIsolationBoundaryAdapter(
        targetPackageProvider = { targetPackageRef.get() }
    )

    private val lifecycleRef = AtomicReference(HookEngineLifecycle.IDLE)
    private val targetPackageRef = AtomicReference(config.targetPackageName)
    private val paramsRef = AtomicReference(DspParams())
    private val initGuard = Any()

    private val initialized = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val dspEnabled = AtomicBoolean(true)
    private val usingTestTone = AtomicBoolean(false)
    private val frameGeneration = AtomicLong(0L)
    private val consecutiveErrors = AtomicLong(0L)

    @Volatile private var activeProfile: OptimizationProfile = hardwareOptimizer.currentProfile()
    @Volatile private var compatReport: FreeFireCompatibilityReport? = null
    @Volatile private var configuredSampleRate: Int = config.defaultSampleRateHz
    @Volatile private var configuredChannels: Int = 1
    @Volatile private var configuredFrameSize: Int = config.defaultFrameSize
    @Volatile private var lastError: String? = null
    @Volatile private var workerThread: Thread? = null

    init {
        initializeEngine()
    }

    /**
     * Idempotent engine initialization. Safe to call multiple times without creating
     * duplicate hooks or conflicting native runtime instances.
     */
    fun initializeEngine(): Boolean {
        synchronized(initGuard) {
            if (initialized.get()) {
                return true
            }
            lifecycleRef.set(HookEngineLifecycle.INITIALIZING)

            // 1. Hardware detection & safe profile selection
            activeProfile = hardwareOptimizer.refreshAndOptimize()
            registry.setMaxSlots(activeProfile.maxRegisteredHooks)
            configuredSampleRate = activeProfile.recommendedSampleRateHz
            configuredFrameSize = activeProfile.recommendedFrameSize

            if (config.enableThermalAdaptation) {
                hardwareOptimizer.startThermalMonitoring { updated ->
                    activeProfile = updated
                    registry.setMaxSlots(updated.maxRegisteredHooks)
                }
            }

            // 2. Native hook runtime initialization (graceful fallback if NDK .so absent)
            if (NativeHookRuntimeBridge.isNativeLoaded()) {
                val rc = NativeHookRuntimeBridge.initRuntimeSafe()
                logger.log("NATIVE", "Native runtime init rc=$rc")
            } else {
                logger.log("WARN", "Native .so not loaded; using Kotlin hook & DSP runtime fallback")
            }

            // 3. Register modular default adapters into HookRegistry (duplicate-safe)
            registry.register(ownedAdapter, priority = 100)
            registry.register(aaudioProbe, priority = 40)
            registry.register(openSlProbe, priority = 30)
            registry.register(hostAdapter, priority = 20)
            registry.register(sandboxAdapter, priority = 10)

            // 4. Separate Free Fire compatibility inspection (no hardcoded version offsets)
            val report = FreeFireCompatibilityModule.inspect(context, hardwareOptimizer.lastReport())
            compatReport = report
            targetPackageRef.set(report.primaryTargetPackage)
            logger.log("COMPAT", "Free Fire compat=${report.status} target=${report.primaryTargetPackage} abi=${report.primaryAbi}")

            // 5. Probe documented native audio symbols
            val probe = dspEngine.probeNativeApis()
            logger.log("PROBE", probe.detail)

            initialized.set(true)
            val nextState = if (NativeDspBridge.isLoaded) HookEngineLifecycle.READY else HookEngineLifecycle.DEGRADED
            lifecycleRef.set(nextState)
            logger.log("INIT", "Modular HookEngine v2 ready state=$nextState backend=${dspEngine.activeBackend.label} mode=${activeProfile.mode.name}")
            return true
        }
    }

    fun registerExtension(adapter: AudioHookAdapter, priority: Int = adapter.descriptor.priority): HookRegistrationStatus {
        if (!initialized.get()) return HookRegistrationStatus.ENGINE_NOT_READY
        return registry.register(adapter, priority)
    }

    fun unregisterExtension(hookId: String): HookRegistrationStatus {
        if (hookId == OwnedStreamHookAdapter.ADAPTER_ID) {
            return HookRegistrationStatus.INVALID_ARGUMENT
        }
        return registry.unregister(hookId)
    }

    fun setHookEnabled(hookId: String, enabled: Boolean): HookRegistrationStatus =
        registry.setEnabled(hookId, enabled)

    fun getRegisteredHooks(): List<RegisteredHookInfo> = registry.listHookInfo()

    fun getHardwareReport(): HardwareCapabilityReport? = hardwareOptimizer.lastReport()

    fun getOptimizationProfile(): OptimizationProfile = activeProfile

    fun getFreeFireCompatibilityReport(): FreeFireCompatibilityReport? = compatReport

    fun getLifecycleState(): HookEngineLifecycle = lifecycleRef.get()

    fun detectOptimalSampleRate(): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val reported = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        return if (reported != null && reported in 16000..48000) reported else 48000
    }

    fun getParams(): DspParams = paramsRef.get()

    fun updateParameters(newParams: DspParams) {
        val clamped = newParams.clamped()
        paramsRef.set(clamped)
        dspEngine.updateParameters(clamped.copy(bypass = clamped.bypass || !dspEnabled.get()))
    }

    fun setDspEnabled(enabled: Boolean) {
        dspEnabled.set(enabled)
        val p = paramsRef.get()
        dspEngine.updateParameters(p.copy(bypass = p.bypass || !enabled))
        logger.log("DSP", "DSP enabled=$enabled")
    }

    fun isRunning(): Boolean = running.get()

    fun start(
        sampleRate: Int = configuredSampleRate,
        channelCount: Int = 1,
        frameSize: Int = activeProfile.recommendedFrameSize,
        useTestTone: Boolean = false
    ): Boolean {
        if (!initialized.get()) {
            initializeEngine()
        }
        if (running.get()) {
            logger.log("WARN", "Start ignored: engine already running")
            return true
        }

        val sr = sampleRate.coerceIn(16000, 48000)
        val ch = channelCount.coerceIn(1, 2)
        val fs = frameSize.coerceIn(128, 1024)
        configuredSampleRate = sr
        configuredChannels = ch
        configuredFrameSize = fs
        usingTestTone.set(useTestTone)
        lastError = null
        consecutiveErrors.set(0L)

        val adapterOk = ownedAdapter.initialize(sr, ch, fs)
        if (!adapterOk) {
            lastError = "OwnedStreamHookAdapter initialization failed for sr=$sr ch=$ch frame=$fs"
            lifecycleRef.set(HookEngineLifecycle.ERROR)
            logger.log("ERR", lastError!!)
            return false
        }

        dspEngine.reset()
        dspEngine.updateParameters(paramsRef.get().copy(bypass = paramsRef.get().bypass || !dspEnabled.get()))
        running.set(true)
        frameGeneration.set(0L)
        lifecycleRef.set(HookEngineLifecycle.RUNNING)

        val threadPriority = (Process.THREAD_PRIORITY_AUDIO + activeProfile.threadPriorityOffset)
            .coerceIn(Process.THREAD_PRIORITY_URGENT_AUDIO, Process.THREAD_PRIORITY_BACKGROUND)

        val thread = Thread(
            {
                runCatching { Process.setThreadPriority(threadPriority) }
                if (useTestTone) {
                    runOwnedTestToneLoop(sr, ch, fs)
                } else {
                    runOwnedAudioRecordLoop(sr, ch, fs)
                }
            },
            "XkbHookEngineWorker"
        ).apply {
            isDaemon = true
        }
        workerThread = thread
        thread.start()
        logger.log(
            "START",
            "HookEngine started mode=${if (useTestTone) "TEST_TONE" else "LIVE_MIC"} sr=$sr ch=$ch fs=$fs profile=${activeProfile.mode.name}"
        )
        return true
    }

    fun stop() {
        if (!running.getAndSet(false)) {
            ownedAdapter.release()
            if (initialized.get() && lifecycleRef.get() == HookEngineLifecycle.RUNNING) {
                lifecycleRef.set(if (NativeDspBridge.isLoaded) HookEngineLifecycle.READY else HookEngineLifecycle.DEGRADED)
            }
            return
        }
        lifecycleRef.set(HookEngineLifecycle.STOPPING)
        workerThread?.interrupt()
        try {
            workerThread?.join(400L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        workerThread = null
        ownedAdapter.release()
        lifecycleRef.set(if (NativeDspBridge.isLoaded) HookEngineLifecycle.READY else HookEngineLifecycle.DEGRADED)
        logger.log("STOP", "HookEngine stopped cleanly")
    }

    /**
     * Full teardown & recovery reset: stops worker, unregisters all hooks, stops thermal
     * monitoring, and shuts down native runtime safely.
     */
    fun shutdown() {
        stop()
        synchronized(initGuard) {
            hardwareOptimizer.stopThermalMonitoring()
            registry.releaseAll(clearEntries = true)
            if (NativeHookRuntimeBridge.isNativeLoaded()) {
                NativeHookRuntimeBridge.shutdownRuntimeSafe()
            }
            initialized.set(false)
            lifecycleRef.set(HookEngineLifecycle.SHUTDOWN)
            logger.log("SHUTDOWN", "HookEngine v2 shut down cleanly")
        }
    }

    @SuppressLint("MissingPermission")
    private fun runOwnedAudioRecordLoop(sampleRate: Int, channels: Int, frameSize: Int) {
        val inChannelMask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val outChannelMask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val preferFloat = ownedAdapter.descriptor.apiType == AudioApiType.AUDIO_RECORD_FLOAT
        val encoding = if (preferFloat) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT

        val minRecBytes = AudioRecord.getMinBufferSize(sampleRate, inChannelMask, encoding)
        if (minRecBytes <= 0) {
            failLoop("AudioRecord.getMinBufferSize returned $minRecBytes for sr=$sampleRate")
            return
        }

        val recBufferBytes = max(minRecBytes, frameSize * channels * (if (preferFloat) 4 else 2) * 2)
        var recorder: AudioRecord? = null
        var track: AudioTrack? = null

        try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                inChannelMask,
                encoding,
                recBufferBytes
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                failLoop("AudioRecord failed to initialize (check RECORD_AUDIO permission)")
                return
            }

            val minTrackBytes = AudioTrack.getMinBufferSize(sampleRate, outChannelMask, encoding)
            if (minTrackBytes > 0) {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(outChannelMask)
                            .setEncoding(encoding)
                            .build()
                    )
                    .setBufferSizeInBytes(max(minTrackBytes, recBufferBytes))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }

            val floatBuf = if (preferFloat) FloatArray(frameSize * channels) else FloatArray(0)
            val shortBuf = if (!preferFloat) ShortArray(frameSize * channels) else ShortArray(0)

            recorder.startRecording()
            if (track?.state == AudioTrack.STATE_INITIALIZED) {
                track.play()
            }
            logger.log("AUDIO", "OwnedStreamHook loop active (${if (preferFloat) "FLOAT" else "PCM16"})")

            while (running.get() && !Thread.currentThread().isInterrupted) {
                val gen = frameGeneration.incrementAndGet()
                val read = if (preferFloat) {
                    ownedAdapter.readAndProcessFloat(recorder, floatBuf, channels, gen)
                } else {
                    ownedAdapter.readAndProcessInt16(recorder, shortBuf, channels, gen)
                }
                if (read > 0) {
                    consecutiveErrors.set(0L)
                    if (track?.state == AudioTrack.STATE_INITIALIZED) {
                        if (preferFloat) {
                            track.write(floatBuf, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                        } else {
                            track.write(shortBuf, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                        }
                    }
                } else if (read < 0) {
                    val errs = consecutiveErrors.incrementAndGet()
                    if (errs >= 3L) {
                        failLoop("AudioRecord.read error code=$read after $errs retries")
                        break
                    }
                }
            }
        } catch (se: SecurityException) {
            failLoop("SecurityException: RECORD_AUDIO permission missing or revoked")
        } catch (t: Throwable) {
            failLoop("Audio loop failure: ${t.message ?: t::class.java.simpleName}")
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            runCatching { track?.stop() }
            runCatching { track?.release() }
            running.set(false)
        }
    }

    private fun runOwnedTestToneLoop(sampleRate: Int, channels: Int, frameSize: Int) {
        val floatBuf = FloatArray(frameSize * channels)
        val outChannelMask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        var track: AudioTrack? = null
        try {
            val minTrackBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                outChannelMask,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minTrackBytes > 0) {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(outChannelMask)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .build()
                    )
                    .setBufferSizeInBytes(max(minTrackBytes, frameSize * channels * 4 * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.play()
                }
            }
        } catch (_: Throwable) {
            track = null
        }

        val frameDurationMs = max(2L, (frameSize * 1000L) / sampleRate)
        var phase = 0.0
        val step = (2.0 * PI * 260.0) / sampleRate

        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                for (f in 0 until frameSize) {
                    val sample = (sin(phase) * 0.18 + sin(phase * 2.0) * 0.06).toFloat()
                    phase += step
                    if (phase >= 2.0 * PI) phase -= 2.0 * PI
                    val base = f * channels
                    for (ch in 0 until channels) {
                        floatBuf[base + ch] = sample
                    }
                }
                val gen = frameGeneration.incrementAndGet()
                ownedAdapter.interceptFloat(floatBuf, frameSize, gen)

                if (track?.state == AudioTrack.STATE_INITIALIZED) {
                    track.write(floatBuf, 0, floatBuf.size, AudioTrack.WRITE_BLOCKING)
                } else {
                    Thread.sleep(frameDurationMs)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            failLoop("Test tone loop error: ${t.message}")
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            running.set(false)
        }
    }

    private fun failLoop(reason: String) {
        lastError = reason
        lifecycleRef.set(HookEngineLifecycle.ERROR)
        logger.log("ERR", reason)
    }

    fun getStatusSnapshot(): EngineStatusSnapshot {
        val t = dspEngine.getTelemetry()
        val adapterDescriptors = registry.listDescriptors()
        val gameHooked = hostAdapter.descriptor.installState == HookInstallState.ACTIVE_OWNED_PROCESS
        val cpuArch = hardwareOptimizer.lastReport()?.cpu?.primaryArch?.abiName ?: "unknown"

        return EngineStatusSnapshot(
            initialized = initialized.get(),
            processingActive = running.get(),
            dspEnabled = dspEnabled.get(),
            usingTestTone = usingTestTone.get(),
            ownPackageName = context.packageName,
            ownPid = Process.myPid(),
            targetPackageName = targetPackageRef.get(),
            targetImoHooked = gameHooked,
            targetGameHooked = gameHooked,
            lifecycleState = lifecycleRef.get(),
            performanceMode = activeProfile.mode.name,
            cpuArch = cpuArch,
            registeredHookCount = registry.count(),
            activeAdapterId = ownedAdapter.descriptor.id,
            activeAdapterStatus = ownedAdapter.descriptor.installState,
            supportedAudioApi = ownedAdapter.descriptor.apiType,
            dspBackend = dspEngine.activeBackend,
            nativeLibraryLoaded = NativeDspBridge.isLoaded,
            nativeRuntimeInitialized = NativeHookRuntimeBridge.isRuntimeInitialized(),
            framesProcessed = t.framesProcessed,
            lastLatencyMicros = t.lastLatencyMicros,
            peakLatencyMicros = t.peakLatencyMicros,
            inputRms = t.inputRms,
            outputRms = t.outputRms,
            limiterGainReductionDb = t.limiterGainReductionDb,
            clippedSamplesPrevented = t.clippedSamplesPrevented,
            sampleRate = if (running.get()) configuredSampleRate else t.sampleRate,
            channelCount = if (running.get()) configuredChannels else t.channelCount,
            frameSize = configuredFrameSize,
            doubleProcessPreventedCount = ownedAdapter.doubleProcessPrevented.get(),
            lastError = lastError,
            adapters = adapterDescriptors
        )
    }

    fun getStatusJson(): String {
        val s = getStatusSnapshot()
        val root = JSONObject()
        root.put("initialized", s.initialized)
        root.put("processingActive", s.processingActive)
        root.put("dspEnabled", s.dspEnabled)
        root.put("usingTestTone", s.usingTestTone)
        root.put("ownPackageName", s.ownPackageName)
        root.put("ownPid", s.ownPid)
        root.put("targetPackageName", s.targetPackageName)
        root.put("targetImoHooked", s.targetImoHooked)
        root.put("targetGameHooked", s.targetGameHooked)
        root.put("lifecycleState", s.lifecycleState.name)
        root.put("performanceMode", s.performanceMode)
        root.put("cpuArch", s.cpuArch)
        root.put("registeredHookCount", s.registeredHookCount)
        root.put("activeAdapterId", s.activeAdapterId)
        root.put("activeAdapterStatus", s.activeAdapterStatus.name)
        root.put("supportedAudioApi", s.supportedAudioApi.name)
        root.put("dspBackend", s.dspBackend.name)
        root.put("nativeLibraryLoaded", s.nativeLibraryLoaded)
        root.put("nativeRuntimeInitialized", s.nativeRuntimeInitialized)
        root.put("framesProcessed", s.framesProcessed)
        root.put("lastLatencyMicros", s.lastLatencyMicros)
        root.put("peakLatencyMicros", s.peakLatencyMicros)
        root.put("inputRms", s.inputRms.toDouble())
        root.put("outputRms", s.outputRms.toDouble())
        root.put("limiterGainReductionDb", s.limiterGainReductionDb.toDouble())
        root.put("clippedSamplesPrevented", s.clippedSamplesPrevented)
        root.put("sampleRate", s.sampleRate)
        root.put("channelCount", s.channelCount)
        root.put("frameSize", s.frameSize)
        root.put("doubleProcessPreventedCount", s.doubleProcessPreventedCount)
        root.put("lastError", s.lastError ?: JSONObject.NULL)
        val arr = JSONArray()
        s.adapters.forEach { a ->
            val obj = JSONObject()
            obj.put("id", a.id)
            obj.put("name", a.name)
            obj.put("apiType", a.apiType.name)
            obj.put("installState", a.installState.name)
            obj.put("requiresVirtualHost", a.requiresVirtualHost)
            obj.put("summary", a.summary)
            obj.put("targetSymbol", a.targetSymbol)
            obj.put("priority", a.priority)
            arr.put(obj)
        }
        root.put("adapters", arr)
        return root.toString()
    }

    fun getDiagnosticsLog(): String = logger.dumpText()

    fun getLogLines(): List<String> = logger.snapshot()

    fun getOwnedAdapterForTest(): OwnedStreamHookAdapter = ownedAdapter

    companion object {
        fun parseStatusJson(json: String): EngineStatusSnapshot {
            val o = JSONObject(json)
            val adaptersArr = o.optJSONArray("adapters")
            val parsedAdapters = mutableListOf<AdapterDescriptor>()
            if (adaptersArr != null) {
                for (i in 0 until adaptersArr.length()) {
                    val a = adaptersArr.getJSONObject(i)
                    parsedAdapters.add(
                        AdapterDescriptor(
                            id = a.optString("id"),
                            name = a.optString("name"),
                            apiType = runCatching {
                                AudioApiType.valueOf(a.optString("apiType"))
                            }.getOrDefault(AudioApiType.UNSUPPORTED),
                            installState = runCatching {
                                HookInstallState.valueOf(a.optString("installState"))
                            }.getOrDefault(HookInstallState.NOT_INSTALLED),
                            requiresVirtualHost = a.optBoolean("requiresVirtualHost"),
                            summary = a.optString("summary"),
                            targetSymbol = a.optString("targetSymbol"),
                            priority = a.optInt("priority", 0)
                        )
                    )
                }
            }
            val gameHooked = o.optBoolean("targetGameHooked", o.optBoolean("targetImoHooked"))
            return EngineStatusSnapshot(
                initialized = o.optBoolean("initialized"),
                processingActive = o.optBoolean("processingActive"),
                dspEnabled = o.optBoolean("dspEnabled", true),
                usingTestTone = o.optBoolean("usingTestTone"),
                ownPackageName = o.optString("ownPackageName"),
                ownPid = o.optInt("ownPid"),
                targetPackageName = o.optString("targetPackageName", EngineStatusSnapshot.TARGET_FREE_FIRE_PACKAGE),
                targetImoHooked = gameHooked,
                targetGameHooked = gameHooked,
                lifecycleState = runCatching {
                    HookEngineLifecycle.valueOf(o.optString("lifecycleState"))
                }.getOrDefault(HookEngineLifecycle.IDLE),
                performanceMode = o.optString("performanceMode", "BALANCED"),
                cpuArch = o.optString("cpuArch", "unknown"),
                registeredHookCount = o.optInt("registeredHookCount", parsedAdapters.size),
                activeAdapterId = o.optString("activeAdapterId", "none"),
                activeAdapterStatus = runCatching {
                    HookInstallState.valueOf(o.optString("activeAdapterStatus"))
                }.getOrDefault(HookInstallState.NOT_INSTALLED),
                supportedAudioApi = runCatching {
                    AudioApiType.valueOf(o.optString("supportedAudioApi"))
                }.getOrDefault(AudioApiType.UNSUPPORTED),
                dspBackend = runCatching {
                    DspBackendType.valueOf(o.optString("dspBackend"))
                }.getOrDefault(DspBackendType.KOTLIN_FALLBACK),
                nativeLibraryLoaded = o.optBoolean("nativeLibraryLoaded"),
                nativeRuntimeInitialized = o.optBoolean("nativeRuntimeInitialized"),
                framesProcessed = o.optLong("framesProcessed"),
                lastLatencyMicros = o.optLong("lastLatencyMicros"),
                peakLatencyMicros = o.optLong("peakLatencyMicros"),
                inputRms = o.optDouble("inputRms", 0.0).toFloat(),
                outputRms = o.optDouble("outputRms", 0.0).toFloat(),
                limiterGainReductionDb = o.optDouble("limiterGainReductionDb", 0.0).toFloat(),
                clippedSamplesPrevented = o.optLong("clippedSamplesPrevented"),
                sampleRate = o.optInt("sampleRate", 48000),
                channelCount = o.optInt("channelCount", 1),
                frameSize = o.optInt("frameSize", 256),
                doubleProcessPreventedCount = o.optLong("doubleProcessPreventedCount"),
                lastError = if (o.isNull("lastError")) null else o.optString("lastError"),
                adapters = parsedAdapters
            )
        }
    }
}
