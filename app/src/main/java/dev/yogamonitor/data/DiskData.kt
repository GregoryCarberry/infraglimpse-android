package dev.yogamonitor.data

import dev.yogamonitor.metrics.MetricPoint
import java.time.Instant

internal data class DiskData(
    val points: List<MetricPoint> = emptyList(),
    val total: MetricReading? = null,
    val free: MetricReading? = null,
    val available: MetricReading? = null,
) {
    val totalGiB: Double? get() = total?.value?.div(BYTES_PER_GIB)
    val availableGiB: Double? get() = available?.value?.div(BYTES_PER_GIB)
    val usedGiB: Double? get() = total?.let { diskUsed(it.value, free.valueAt(it.evaluatedAt)) }?.div(BYTES_PER_GIB)

    val utilisation: MetricReading?
        get() {
            val size = total ?: return null
            val time = size.evaluatedAt
            val percent = diskUtilisation(size.value, free.valueAt(time), available.valueAt(time)) ?: return null
            return MetricReading(percent, time, size.sampleAt)
        }
}

internal fun diskHistory(
    size: List<MetricPoint>,
    free: List<MetricPoint>,
    available: List<MetricPoint>,
): List<MetricPoint> {
    val sizes = size.associateBy { it.time }
    val freeSpace = free.associateBy { it.time }
    val availableSpace = available.associateBy { it.time }
    val times = (sizes.keys + freeSpace.keys + availableSpace.keys).sorted()
    return times.map { time ->
        MetricPoint(time, diskUtilisation(sizes[time]?.value, freeSpace[time]?.value, availableSpace[time]?.value))
    }
}

private fun MetricReading?.valueAt(time: Instant): Double? = this?.takeIf { it.evaluatedAt == time }?.value

private fun diskUsed(size: Double?, free: Double?): Double? {
    if (size == null || !size.isFinite() || size <= 0 || free == null || free !in 0.0..size) return null
    return size - free
}

private fun diskUtilisation(size: Double?, free: Double?, available: Double?): Double? {
    if (free == null || available == null || available !in 0.0..free) return null
    val used = diskUsed(size, free) ?: return null
    val denominator = used + available
    return if (denominator > 0) used / denominator * 100 else null
}
