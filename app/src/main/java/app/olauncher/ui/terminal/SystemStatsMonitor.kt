package app.olauncher.ui.terminal

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

data class SystemStats(
    val cpuPercent: Int,
    val gpuPercent: Int,
    val ramPercent: Int,
    val usedRamMb: Long,
    val totalRamMb: Long,
    val deviceUsage: String,
    val deviceUsagePercent: Int
)

class SystemStatsMonitor(
    private val context: Context,
    private val window: Window?,
    private val onStatsUpdated: (SystemStats) -> Unit
) {
    companion object {
        private const val TAG = "SystemStatsMonitor"
        private const val UPDATE_INTERVAL_MS = 1500L
    }

    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scheduler: ScheduledExecutorService? = null

    // GPU FrameMetrics tracking
    private var frameMetricsListener: Window.OnFrameMetricsAvailableListener? = null
    @Volatile private var latestGpuMetricPercent: Int = -1
    private var smoothedGpuPercent: Float = 5f

    // CPU core count & min/max frequency cache
    private val cpuCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val cpuMaxFreqs = LongArray(cpuCores)
    private val cpuMinFreqs = LongArray(cpuCores)
    private val cpuCurFiles = arrayOfNulls<File>(cpuCores)
    private val memInfo = ActivityManager.MemoryInfo()
    private var resolvedGpuFile: File? = null
    private var gpuPathProbed: Boolean = false

    @Volatile private var cpuFreqsInitialized = false

    private fun initCpuFreqsIfNeeded() {
        if (cpuFreqsInitialized) return
        cpuFreqsInitialized = true
        for (i in 0 until cpuCores) {
            cpuMaxFreqs[i] = readFreq("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            cpuMinFreqs[i] = readFreq("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_min_freq")
            val curFile = File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq")
            if (curFile.exists() && curFile.canRead()) {
                cpuCurFiles[i] = curFile
            }
        }
    }

    fun start() {
        if (scheduler != null && !scheduler!!.isShutdown) return

        startFrameMetrics()

        scheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay({
                try {
                    initCpuFreqsIfNeeded()
                    val stats = sampleStats()
                    mainHandler.post {
                        onStatsUpdated(stats)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error sampling stats: ${e.message}")
                }
            }, 100L, UPDATE_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
    }

    fun stop() {
        stopFrameMetrics()
        try {
            scheduler?.shutdownNow()
            scheduler = null
        } catch (e: Exception) {
            // Ignore
        }
    }

    private var lastUsageQueryTime: Long = 0L
    private var cachedDeviceUsage: String = "--"
    private var cachedDeviceUsagePercent: Int = 0

    private fun isUsagePermissionGranted(): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            }
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            false
        }
    }

    private fun sampleDeviceUsage(): Pair<String, Int> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastUsageQueryTime < 15000L && cachedDeviceUsage != "--") {
            return Pair(cachedDeviceUsage, cachedDeviceUsagePercent)
        }
        lastUsageQueryTime = now

        if (!isUsagePermissionGranted()) {
            cachedDeviceUsage = "--"
            cachedDeviceUsagePercent = 0
            return Pair(cachedDeviceUsage, cachedDeviceUsagePercent)
        }

        try {
            val calendar = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val startTime = calendar.timeInMillis
            val endTime = System.currentTimeMillis()

            var timeSpent = 0L
            try {
                val eventLogWrapper = app.olauncher.helper.usageStats.EventLogWrapper(context)
                timeSpent = eventLogWrapper.aggregateSimpleUsageStats(
                    eventLogWrapper.aggregateForegroundStats(
                        eventLogWrapper.getForegroundStatsByTimestamps(startTime, endTime)
                    )
                )
            } catch (e: Exception) {
                Log.w(TAG, "EventLogWrapper failed: ${e.message}")
            }

            if (timeSpent <= 0L) {
                try {
                    val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
                    val stats = usm?.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, startTime, endTime)
                    timeSpent = stats?.filter { it.lastTimeUsed >= startTime }?.sumOf { it.totalTimeInForeground } ?: 0L
                } catch (e: Exception) {
                    // Ignore
                }
            }

            cachedDeviceUsagePercent = if (timeSpent > 0L) {
                // Scale based on 8-hour target baseline (8h = 100%)
                ((timeSpent * 100L) / (8 * 3600 * 1000L)).toInt().coerceIn(1, 100)
            } else 0

            cachedDeviceUsage = when {
                timeSpent <= 0L -> "<1m"
                else -> {
                    val totalMinutes = timeSpent / (1000 * 60)
                    val hours = totalMinutes / 60
                    val mins = totalMinutes % 60
                    if (hours > 0) "${hours}h${mins}m" else "${mins}m"
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error calculating device usage: ${e.message}")
            cachedDeviceUsage = "--"
            cachedDeviceUsagePercent = 0
        }
        return Pair(cachedDeviceUsage, cachedDeviceUsagePercent)
    }

    private fun sampleStats(): SystemStats {
        val ram = sampleRam()
        val cpu = sampleCpu()
        val gpu = sampleGpu()
        val (usageStr, usagePercent) = sampleDeviceUsage()
        return SystemStats(
            cpuPercent = cpu,
            gpuPercent = gpu,
            ramPercent = ram.first,
            usedRamMb = ram.second,
            totalRamMb = ram.third,
            deviceUsage = usageStr,
            deviceUsagePercent = usagePercent
        )
    }

    private fun sampleRam(): Triple<Int, Long, Long> {
        val am = activityManager ?: return Triple(0, 0L, 0L)
        am.getMemoryInfo(memInfo)
        val total = memInfo.totalMem
        val avail = memInfo.availMem
        val used = (total - avail).coerceAtLeast(0L)
        val percent = if (total > 0) ((used * 100) / total).toInt() else 0
        val usedMb = used / (1024L * 1024L)
        val totalMb = total / (1024L * 1024L)
        return Triple(percent, usedMb, totalMb)
    }

    private fun sampleCpu(): Int {
        var totalLoadSum = 0f
        var validCores = 0

        for (i in 0 until cpuCores) {
            val file = cpuCurFiles[i] ?: continue
            val cur = try { file.readText().trim().toLongOrNull() ?: 0L } catch (e: Exception) { 0L }
            val max = cpuMaxFreqs[i]
            val min = cpuMinFreqs[i]

            if (cur > 0 && max > min) {
                val coreLoad = ((cur - min).toFloat() / (max - min).toFloat()) * 100f
                totalLoadSum += coreLoad.coerceIn(0f, 100f)
                validCores++
            }
        }

        if (validCores > 0) {
            val avg = (totalLoadSum / validCores).toInt()
            return avg.coerceIn(1, 100)
        }

        return 12
    }

    private fun sampleGpu(): Int {
        // 1. Try reading sysfs GPU load if available
        val sysfsLoad = readGpuSysfs()
        if (sysfsLoad >= 0) {
            return sysfsLoad.coerceIn(0, 100)
        }

        // 2. Use FrameMetrics hardware render load if available
        val metric = latestGpuMetricPercent
        if (metric >= 0) {
            smoothedGpuPercent = (0.7f * smoothedGpuPercent) + (0.3f * metric.toFloat())
            latestGpuMetricPercent = (metric * 0.7f).toInt()
            return smoothedGpuPercent.toInt().coerceIn(0, 100)
        }

        return 4
    }

    private fun readGpuSysfs(): Int {
        if (!gpuPathProbed) {
            gpuPathProbed = true
            val paths = arrayOf(
                "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/class/kgsl/kgsl-3d0/gpubusy",
                "/sys/devices/platform/soc/5900000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_busy_percentage",
                "/sys/class/misc/mali0/device/utilization",
                "/sys/devices/platform/mali-utgard.0/gpu_utilization"
            )
            for (path in paths) {
                try {
                    val file = File(path)
                    if (file.exists() && file.canRead()) {
                        resolvedGpuFile = file
                        break
                    }
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
        val file = resolvedGpuFile ?: return -1
        return try {
            val line = file.readText().trim()
            line.replace("%", "").trim().toIntOrNull() ?: -1
        } catch (e: Exception) {
            -1
        }
    }

    private fun startFrameMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && window != null) {
            try {
                val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
                    val gpuNs = frameMetrics.getMetric(FrameMetrics.GPU_DURATION)
                    val totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
                    val targetNs = 16_666_666L // 60fps frame interval
                    val effectiveNs = if (gpuNs > 0) gpuNs else (totalNs / 2).coerceAtLeast(100_000L)
                    val pct = ((effectiveNs.toFloat() / targetNs.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    latestGpuMetricPercent = pct
                }
                frameMetricsListener = listener
                window.addOnFrameMetricsAvailableListener(listener, mainHandler)
            } catch (e: Exception) {
                Log.w(TAG, "FrameMetrics listener registration failed: ${e.message}")
            }
        }
    }

    private fun stopFrameMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && window != null) {
            val listener = frameMetricsListener
            if (listener != null) {
                try {
                    window.removeOnFrameMetricsAvailableListener(listener)
                    frameMetricsListener = null
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
    }

    private fun readFreq(path: String): Long {
        return try {
            val file = File(path)
            if (file.exists() && file.canRead()) {
                file.readText().trim().toLongOrNull() ?: 0L
            } else {
                0L
            }
        } catch (e: Exception) {
            0L
        }
    }
}
