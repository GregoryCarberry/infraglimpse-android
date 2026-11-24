package dev.yogamonitor.ui

import dev.yogamonitor.data.DockerContainerState
import dev.yogamonitor.data.DockerContainerView
import dev.yogamonitor.data.DockerExporterAvailability
import dev.yogamonitor.data.DockerFreshness
import dev.yogamonitor.data.DockerInventorySelection
import dev.yogamonitor.data.DockerInventoryStatus
import dev.yogamonitor.data.DockerQueryIssue
import dev.yogamonitor.data.DockerQueryPart
import dev.yogamonitor.data.DockerResourceView
import dev.yogamonitor.data.DockerSnapshotView
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale

internal data class DockerPanelPresentation(
    val status: String,
    val statusIsWarning: Boolean,
    val refreshStatus: RefreshStatus,
    val error: String?,
    val counts: String?,
    val stateCounts: String?,
    val completeness: String?,
    val notices: List<String>,
    val emptyMessage: String?,
    val inventorySourceUpdatedAt: Instant?,
    val lastSuccessfulInventoryAt: Instant?,
    val rows: List<DockerPanelRow>,
)

internal data class DockerPanelRow(
    val id: String,
    val name: String,
    val state: String,
    val cpu: DockerPanelReading,
    val memory: DockerPanelReading,
) {
    val contentDescription: String
        get() = "$name. $state. CPU per core: ${cpu.description}. Memory working set: ${memory.description}."
}

internal data class DockerPanelReading(val value: String, val status: String?, val statusIsWarning: Boolean = false) {
    val description: String get() = when (value) {
        "—" -> "Unavailable"
        else -> if (status == null) value else "$value · $status"
    }
}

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
    val inventoryLabel = inventory.label()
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
    val completeness = when (view?.selection) {
        DockerInventorySelection.COMPLETE -> if (previous || inventory != DockerInventoryStatus.FRESH) {
            "Last reported list complete"
        } else {
            "Complete inventory"
        }
        DockerInventorySelection.TRUNCATED -> "Container list truncated"
        DockerInventorySelection.UNKNOWN -> "Inventory completeness unverified"
        null -> null
    }
    val format = dockerNumberFormat(locale)
    val rows = view?.containers.orEmpty().sortedWith(
        compareBy({ it.name.lowercase(Locale.ROOT) }, { it.name }, { it.id }),
    ).map { it.present(format) }
    val emptyMessage = when {
        knownTotal != 0 || view?.selection != DockerInventorySelection.COMPLETE -> null
        inventory == DockerInventoryStatus.FRESH && !previous -> "No containers in the current inventory."
        else -> "No containers in the last inventory."
    }
    return DockerPanelPresentation(
        status = if (previous) "$inventoryLabel · Previous data" else inventoryLabel,
        statusIsWarning = previous || inventory == DockerInventoryStatus.STALE,
        refreshStatus = dockerRefreshStatus(view, inventory, state.error != null),
        error = state.error,
        counts = counts,
        stateCounts = stateCounts,
        completeness = completeness,
        notices = dockerNotices(view, inventory, state.error),
        emptyMessage = emptyMessage,
        inventorySourceUpdatedAt = view?.inventoryLastSuccessAt?.takeUnless { it > now },
        lastSuccessfulInventoryAt = state.lastSuccessfulInventoryAt?.takeUnless { it > now },
        rows = rows,
    )
}

internal fun DockerInventoryStatus?.label(): String = when (this) {
    DockerInventoryStatus.FRESH -> "Inventory current"
    DockerInventoryStatus.STALE -> "Inventory stale"
    DockerInventoryStatus.UNVERIFIED -> "Inventory freshness unverified"
    DockerInventoryStatus.UNAVAILABLE -> "Inventory unavailable"
    DockerInventoryStatus.INCOMPLETE -> "Inventory incomplete"
    null -> "No inventory received yet"
}

internal fun dockerNotices(view: DockerSnapshotView?, inventory: DockerInventoryStatus?, error: String?): List<String> =
    buildList {
        if (inventory == DockerInventoryStatus.INCOMPLETE && error == null) {
            add("Grafana returned an incomplete or invalid inventory.")
        }
        if (view?.resourceFailure != null) {
            add("Container resource refresh failed.")
        }
        if (view != null && !view.isRetained && view.containers.any { it.currentState == DockerContainerState.RUNNING }) {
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

internal fun dockerNumberFormat(locale: Locale): NumberFormat =
    NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }

internal fun DockerContainerView.present(format: NumberFormat): DockerPanelRow {
    val observed = when (currentState ?: lastObservedState) {
        DockerContainerState.RUNNING -> "Running"
        DockerContainerState.STOPPED -> "Stopped"
        DockerContainerState.UNKNOWN -> "State unknown"
    }
    return DockerPanelRow(
        id,
        name,
        if (currentState == null) "$observed · last observed" else observed,
        cpuPercentOfCore.present(format, "%"),
        memoryWorkingSetMiB.present(format, " MiB"),
    )
}

private fun dockerRefreshStatus(
    view: DockerSnapshotView?,
    inventory: DockerInventoryStatus?,
    failed: Boolean,
): RefreshStatus {
    if (view?.isRetained == true) return RefreshStatus.PREVIOUS
    if (inventory == null) return RefreshStatus.WAITING
    val unavailable = if (failed) RefreshStatus.ERROR else RefreshStatus.UNAVAILABLE
    if (view == null) return unavailable
    val complete = view.selection == DockerInventorySelection.COMPLETE && view.knownTotalContainers == view.displayedContainers
    val knownEmpty = complete && view.knownTotalContainers == 0 &&
        (inventory == DockerInventoryStatus.FRESH || inventory == DockerInventoryStatus.STALE)
    if (view.containers.isEmpty() && !knownEmpty) return unavailable
    when (inventory) {
        DockerInventoryStatus.STALE -> return RefreshStatus.STALE
        DockerInventoryStatus.UNVERIFIED -> return RefreshStatus.UNVERIFIED
        DockerInventoryStatus.UNAVAILABLE, DockerInventoryStatus.INCOMPLETE -> return RefreshStatus.PARTIAL
        DockerInventoryStatus.FRESH -> Unit
    }

    val running = view.containers.filter { it.currentState == DockerContainerState.RUNNING }
    val resources = running.flatMap { listOf(it.cpuPercentOfCore, it.memoryWorkingSetMiB) }
    if (resources.any { it.freshness == DockerFreshness.STALE }) return RefreshStatus.STALE
    val unknownState = view.containers.any { it.currentState == null || it.currentState == DockerContainerState.UNKNOWN }
    if (!complete || failed || unknownState) return RefreshStatus.PARTIAL
    if (running.isNotEmpty()) {
        val resourceQueryFailed = view.resourceFailure != null || view.issues.keys.any { it in resourceQueries }
        if (resourceQueryFailed || resources.any { it.currentValue == null }) return RefreshStatus.PARTIAL
    }
    return RefreshStatus.CURRENT
}

private val resourceQueries = setOf(
    DockerQueryPart.CPU, DockerQueryPart.CPU_SAMPLE_TIME,
    DockerQueryPart.MEMORY, DockerQueryPart.MEMORY_SAMPLE_TIME,
)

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
