package dev.yogamonitor.data

import dev.yogamonitor.metrics.MetricPoint

internal data class NetworkDirectionData(
    val points: List<MetricPoint> = emptyList(),
    val latest: MetricReading? = null,
)

internal data class NetworkData(
    val rx: NetworkDirectionData = NetworkDirectionData(),
    val tx: NetworkDirectionData = NetworkDirectionData(),
)
