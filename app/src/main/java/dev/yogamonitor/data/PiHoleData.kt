package dev.yogamonitor.data

import java.time.Duration
import java.time.Instant

internal enum class PiHoleMetricStatus { CURRENT, STALE, UNAVAILABLE, UNVERIFIED }

internal data class PiHoleMetric<T>(
    val value: T?,
    val sampleAt: Instant?,
    val status: PiHoleMetricStatus,
)

internal data class PiHoleSnapshot(
    val evaluatedAt: Instant,
    val enabled: PiHoleMetric<Boolean>,
    val queriesToday: PiHoleMetric<Double>,
    val adsPercentageToday: PiHoleMetric<Double>,
    val exporterUp: PiHoleMetric<Boolean>,
)

internal sealed interface GrafanaPiHoleResult {
    data class Data(val snapshot: PiHoleSnapshot) : GrafanaPiHoleResult
    data class Failure(val reason: ConnectionResult) : GrafanaPiHoleResult
}

/** Keeps the last complete/partial result separate from a failed refresh. */
internal data class PiHoleState(
    val current: PiHoleSnapshot? = null,
    val previous: PiHoleSnapshot? = null,
    val error: ConnectionResult? = null,
) {
    fun updated(result: GrafanaPiHoleResult): PiHoleState = when (result) {
        is GrafanaPiHoleResult.Data -> copy(
            current = result.snapshot,
            previous = current ?: previous,
            error = null,
        )
        is GrafanaPiHoleResult.Failure -> copy(
            current = null,
            previous = current ?: previous,
            error = result.reason,
        )
    }
}

internal fun classifyPiHoleMetric(
    value: Double?,
    sampleAt: Instant?,
    evaluatedAt: Instant,
    now: Instant,
    maxAge: Duration,
    valid: (Double) -> Boolean,
): PiHoleMetric<Double> {
    if (value == null || !value.isFinite() || !valid(value)) {
        return PiHoleMetric(null, sampleAt, PiHoleMetricStatus.UNVERIFIED)
    }
    if (sampleAt == null || sampleAt.isAfter(evaluatedAt) || sampleAt.isAfter(now)) {
        return PiHoleMetric(null, sampleAt, PiHoleMetricStatus.UNVERIFIED)
    }
    val age = Duration.between(sampleAt, now)
    return if (age >= maxAge) {
        PiHoleMetric(value, sampleAt, PiHoleMetricStatus.STALE)
    } else {
        PiHoleMetric(value, sampleAt, PiHoleMetricStatus.CURRENT)
    }
}
