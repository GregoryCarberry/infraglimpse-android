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
) {
    internal fun hasUsableMetric(): Boolean = listOf(enabled, queriesToday, adsPercentageToday, exporterUp)
        .any { it.status == PiHoleMetricStatus.CURRENT || it.status == PiHoleMetricStatus.STALE }

    /** Re-evaluate clock-dependent freshness without changing source provenance. */
    internal fun at(now: Instant, maxAge: Duration): PiHoleSnapshot = copy(
        enabled = enabled.at(now, evaluatedAt, maxAge),
        queriesToday = queriesToday.at(now, evaluatedAt, maxAge),
        adsPercentageToday = adsPercentageToday.at(now, evaluatedAt, maxAge),
        exporterUp = exporterUp.at(now, evaluatedAt, maxAge),
    )
}

internal sealed interface GrafanaPiHoleResult {
    data class Data(val snapshot: PiHoleSnapshot) : GrafanaPiHoleResult
    data class Failure(val reason: ConnectionResult) : GrafanaPiHoleResult
}

/** Keeps the last complete/partial result separate from a failed refresh. */
internal data class PiHoleState(
    val current: PiHoleSnapshot? = null,
    val previous: PiHoleSnapshot? = null,
    val error: ConnectionResult? = null,
    val loading: Boolean = false,
) {
    internal fun currentAt(now: Instant, maxAge: Duration): PiHoleSnapshot? = current?.at(now, maxAge)

    internal fun previousAt(now: Instant, maxAge: Duration): PiHoleSnapshot? = previous?.at(now, maxAge)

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
    require(!maxAge.isZero && !maxAge.isNegative) { "Pi-hole freshness duration must be positive" }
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

private fun <T> PiHoleMetric<T>.at(now: Instant, evaluatedAt: Instant, maxAge: Duration): PiHoleMetric<T> {
    if (status == PiHoleMetricStatus.UNAVAILABLE || status == PiHoleMetricStatus.UNVERIFIED) return this
    val sample = sampleAt ?: return copy(value = null, status = PiHoleMetricStatus.UNVERIFIED)
    if (sample.isAfter(evaluatedAt) || sample.isAfter(now)) return copy(value = null, status = PiHoleMetricStatus.UNVERIFIED)
    return copy(status = if (Duration.between(sample, now) >= maxAge) PiHoleMetricStatus.STALE else PiHoleMetricStatus.CURRENT)
}
