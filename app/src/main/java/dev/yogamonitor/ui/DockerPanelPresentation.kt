package dev.yogamonitor.ui

import dev.yogamonitor.data.DockerContainerState
import dev.yogamonitor.data.DockerExporterAvailability
import dev.yogamonitor.data.DockerFreshness
import dev.yogamonitor.data.DockerInventorySelection
import dev.yogamonitor.data.DockerInventoryStatus
import dev.yogamonitor.data.DockerQueryIssue
import dev.yogamonitor.data.DockerQueryPart
import dev.yogamonitor.data.DockerResourceView
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale

internal data class DockerPanelPresentation(
    val status: String?,
    val statusIsWarning: Boolean,
    val loading: String?,
    val error: String?,
    val counts: String?,
    val stateCounts: String?,
    val notices: List<String>,
    val emptyMessage: String?,
    val inventorySourceUpdatedAt: Instant?,
    val lastSuccessfulInventoryAt: Instant?,
    val rows: List<DockerPanelRow>,
)

internal data class DockerPanelRow(
    val name: String,
    val state: String,
    val cpu: DockerPanelReading,
    val memory: DockerPanelReading,
)

internal data class DockerPanelReading(val value: String, val status: String?, val statusIsWarning: Boolean = false)

internal fun dockerPanelPresentation(
    state: DockerState,
    now: Instant,
    locale: Locale = Locale.getDefault(),
): DockerPanelPresentation {
    val view = state.view(now)
    val inventory = view?.inventoryStatus ?: state.inventoryStatus(now)
    val previous = view?.isRetained == true
    val displayed = view?.displayedContainers ?: 0
    val knownTotal = view?.knownTotalContainers
    val inventoryLabel = when (inventory) {
        DockerInventoryStatus.FRESH -> "Inventory current"
        DockerInventoryStatus.STALE -> "Inventory stale"
        DockerInventoryStatus.UNVERIFIED -> "Inventory freshness unverified"
        DockerInventoryStatus.UNAVAILABLE -> "Inventory unavailable"
        DockerInventoryStatus.INCOMPLETE -> "Inventory incomplete"
        null -> if (state.loading) null else "No inventory received yet"
    }
    val counts = view?.let {
        when {
            knownTotal == null -> "Total unknown · $displayed displayed"
            previous || inventory != DockerInventoryStatus.FRESH -> "$knownTotal last known · $displayed displayed"
            else -> "$knownTotal known · $displayed displayed"
        }
    }
    val states = view?.takeIf {
        !previous && inventory == DockerInventoryStatus.FRESH &&
            it.selection == DockerInventorySelection.COMPLETE && knownTotal == displayed
    }?.containers?.map { it.currentState }
    val stateCounts = states?.takeIf { null !in it }?.let {
        val running = it.count { value -> value == DockerContainerState.RUNNING }
        val stopped = it.count { value -> value == DockerContainerState.STOPPED }
        val unknown = it.size - running - stopped
        "$running running · $stopped stopped" + if (unknown > 0) " · $unknown unknown" else ""
    }
    val notices = buildList {
        if (view?.selection == DockerInventorySelection.TRUNCATED) {
            add("Container list truncated.")
        }
        if (inventory == DockerInventoryStatus.INCOMPLETE && state.error == null) {
            add("Grafana returned an incomplete or invalid inventory.")
        }
        if (view?.resourceFailure != null) {
            add("Container resource refresh failed.")
        }
        if (view != null && !previous && view.containers.any { it.currentState == DockerContainerState.RUNNING }) {
            when (view.cAdvisor) {
                DockerExporterAvailability.DOWN -> add("cAdvisor is unavailable.")
                DockerExporterAvailability.UNKNOWN -> add("cAdvisor availability unverified.")
                DockerExporterAvailability.UP -> Unit
            }
        }
        val issues = view?.issues.orEmpty()
        for ((part, label) in listOf(DockerQueryPart.CPU to "CPU", DockerQueryPart.MEMORY to "Memory")) {
            val partIssues = issues[part].orEmpty()
            if (DockerQueryIssue.QUERY_ERROR in partIssues) add("$label query failed.")
            else if (partIssues.isNotEmpty()) add("$label query returned incomplete results.")
        }
        if (DockerQueryPart.CPU_SAMPLE_TIME in issues) add("CPU source timestamps are incomplete.")
        if (DockerQueryPart.MEMORY_SAMPLE_TIME in issues) add("Memory source timestamps are incomplete.")
    }
    val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    val rows = view?.containers.orEmpty().sortedWith(
        compareBy({ it.name.lowercase(Locale.ROOT) }, { it.name }, { it.id }),
    ).map { container ->
        val observed = when (container.currentState ?: container.lastObservedState) {
            DockerContainerState.RUNNING -> "Running"
            DockerContainerState.STOPPED -> "Stopped"
            DockerContainerState.UNKNOWN -> "State unknown"
        }
        DockerPanelRow(
            container.name,
            if (container.currentState == null) "$observed · last observed" else observed,
            container.cpuPercentOfCore.present(format, "%"),
            container.memoryWorkingSetMiB.present(format, " MiB"),
        )
    }
    val emptyMessage = when {
        knownTotal != 0 || view?.selection != DockerInventorySelection.COMPLETE -> null
        inventory == DockerInventoryStatus.FRESH && !previous -> "No containers in the current inventory."
        else -> "No containers in the last inventory."
    }
    return DockerPanelPresentation(
        status = if (previous) "$inventoryLabel · Previous data" else inventoryLabel,
        statusIsWarning = previous || inventory == DockerInventoryStatus.STALE,
        loading = if (!state.loading) null else if (view == null) "Loading Docker…" else "Refreshing Docker…",
        error = state.error,
        counts = counts,
        stateCounts = stateCounts,
        notices = notices,
        emptyMessage = emptyMessage,
        inventorySourceUpdatedAt = view?.inventoryLastSuccessAt?.takeUnless { it > now },
        lastSuccessfulInventoryAt = state.lastSuccessfulInventoryAt?.takeUnless { it > now },
        rows = rows,
    )
}

private fun DockerResourceView.present(format: NumberFormat, unit: String): DockerPanelReading {
    val value = currentValue ?: lastObservedValue ?: return DockerPanelReading("—", "Unavailable")
    val numeric = if (value > 0 && value < 0.1) "<${format.format(0.1)}" else format.format(value)
    val status = when (freshness) {
        DockerFreshness.STALE -> if (isRetained) "Previous · stale" else "Stale"
        DockerFreshness.UNVERIFIED -> if (isRetained) "Previous · source time unverified" else "Source time unverified"
        DockerFreshness.UNAVAILABLE -> "Unavailable"
        DockerFreshness.FRESH -> when {
            isRetained -> "Previous reading"
            currentValue == null -> "Current reading unverified"
            else -> null
        }
    }
    return DockerPanelReading("$numeric$unit", status, statusIsWarning = isRetained || freshness == DockerFreshness.STALE)
}
