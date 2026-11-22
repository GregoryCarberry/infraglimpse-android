package dev.yogamonitor.ui

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal fun formatNetworkRate(value: Double?, locale: Locale = Locale.getDefault()): String {
    if (value == null || !value.isFinite() || value < 0) return "Unavailable"
    val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 6 }
    val minimum = 0.000001
    return if (value > 0 && value < minimum) {
        "<${format.format(minimum)} Mb/s"
    } else {
        "${format.format(value)} Mb/s"
    }
}

internal fun networkChartCeiling(peak: Double): Double {
    val target = (peak * 1.1).coerceIn(0.001, Double.MAX_VALUE)
    val magnitude = 10.0.pow(floor(log10(target)))
    return listOf(1, 2, 5, 10).map { it * magnitude }
        .firstOrNull { it.isFinite() && it >= target } ?: Double.MAX_VALUE
}
