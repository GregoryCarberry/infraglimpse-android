package dev.yogamonitor.data

import java.time.Duration
import java.time.Instant

internal enum class DockerContainerState { RUNNING, STOPPED, UNKNOWN }
internal enum class DockerFreshness { FRESH, STALE, UNVERIFIED, UNAVAILABLE }
internal enum class DockerExporterAvailability { UP, DOWN, UNKNOWN }
internal enum class DockerInventoryStatus { FRESH, STALE, UNVERIFIED, UNAVAILABLE, INCOMPLETE }
internal enum class DockerInventorySelection { COMPLETE, TRUNCATED, UNKNOWN }

internal enum class DockerQueryPart {
    INVENTORY, INVENTORY_LAST_SUCCESS, CADVISOR_UP, CADVISOR_SAMPLE_TIME,
    CPU, CPU_SAMPLE_TIME, MEMORY, MEMORY_SAMPLE_TIME,
}

internal enum class DockerQueryIssue { MISSING_RESULT, QUERY_ERROR, INVALID_FRAME, DUPLICATE_ID, SERIES_LIMIT }

internal const val DOCKER_RESOURCE_MAX_AGE_SECONDS = 90L
private val inventoryMaxAge = Duration.ofSeconds(180)
private val resourceMaxAge = Duration.ofSeconds(DOCKER_RESOURCE_MAX_AGE_SECONDS)

internal data class DockerResourceReading(val value: Double, val sampleAt: Instant?, val isRetained: Boolean = false)

internal data class DockerResourceView(
    val lastObservedValue: Double?,
    val sampleAt: Instant?,
    val freshness: DockerFreshness,
    val currentValue: Double?,
    val isRetained: Boolean = false,
)

internal data class DockerContainerObservation(
    val id: String,
    val name: String,
    val state: DockerContainerState,
    val cpu: DockerResourceReading? = null,
    val memory: DockerResourceReading? = null,
)

internal data class DockerContainerView(
    val id: String,
    val name: String,
    val lastObservedState: DockerContainerState,
    val currentState: DockerContainerState?,
    val cpuPercentOfCore: DockerResourceView,
    val memoryWorkingSetMiB: DockerResourceView,
)

internal data class DockerSnapshotView(
    val evaluatedAt: Instant,
    val inventoryLastSuccessAt: Instant?,
    val inventoryStatus: DockerInventoryStatus,
    val cAdvisor: DockerExporterAvailability,
    val containers: List<DockerContainerView>,
    val knownTotalContainers: Int?,
    val selection: DockerInventorySelection,
    val isRetained: Boolean,
    val issues: Map<DockerQueryPart, Set<DockerQueryIssue>>,
    val resourceFailure: ConnectionResult?,
) {
    val displayedContainers: Int get() = containers.size
}

internal data class DockerSnapshot(
    val evaluatedAt: Instant,
    val inventoryLastSuccessAt: Instant?,
    private val observedExporter: DockerExporterAvailability,
    private val exporterSampleAt: Instant?,
    private val observations: List<DockerContainerObservation>,
    val knownTotalContainers: Int?,
    val selection: DockerInventorySelection,
    val issues: Map<DockerQueryPart, Set<DockerQueryIssue>>,
    val resourceFailure: ConnectionResult? = null,
) {
    val runningIds: List<String>
        get() = observations.filter { it.state == DockerContainerState.RUNNING }.map { it.id }

    fun inventoryStatus(now: Instant): DockerInventoryStatus {
        val inventoryIssues = issues[DockerQueryPart.INVENTORY].orEmpty()
        if (DockerQueryIssue.QUERY_ERROR in inventoryIssues || DockerQueryIssue.MISSING_RESULT in inventoryIssues) {
            return DockerInventoryStatus.UNAVAILABLE
        }
        if (knownTotalContainers == null) return DockerInventoryStatus.INCOMPLETE
        return when (freshness(inventoryLastSuccessAt, now, inventoryMaxAge)) {
            DockerFreshness.FRESH -> DockerInventoryStatus.FRESH
            DockerFreshness.STALE -> DockerInventoryStatus.STALE
            else -> DockerInventoryStatus.UNVERIFIED
        }
    }

    fun withResources(
        cpu: Map<String, DockerResourceReading>,
        memory: Map<String, DockerResourceReading>,
        resourceIssues: Map<DockerQueryPart, Set<DockerQueryIssue>>,
    ): DockerSnapshot = copy(
        observations = observations.map { it.copy(cpu = cpu[it.id], memory = memory[it.id]) },
        issues = issues + resourceIssues,
    )

    fun retainFailedResources(previous: DockerSnapshot?): DockerSnapshot {
        if (previous == null) return this
        val cpuFailed = resourceFailure != null || issues[DockerQueryPart.CPU].orEmpty().isNotEmpty()
        val memoryFailed = resourceFailure != null || issues[DockerQueryPart.MEMORY].orEmpty().isNotEmpty()
        if (!cpuFailed && !memoryFailed) return this
        val priorById = previous.observations.filter { it.state == DockerContainerState.RUNNING }.associateBy { it.id }
        return copy(observations = observations.map { entry ->
            val prior = priorById[entry.id]
            if (entry.state != DockerContainerState.RUNNING || prior == null) entry else entry.copy(
                cpu = entry.cpu ?: prior.cpu?.takeIf { cpuFailed }?.copy(isRetained = true),
                memory = entry.memory ?: prior.memory?.takeIf { memoryFailed }?.copy(isRetained = true),
            )
        })
    }

    fun view(now: Instant, retained: Boolean): DockerSnapshotView {
        val inventory = inventoryStatus(now)
        val inventoryIsCurrent = inventory == DockerInventoryStatus.FRESH && !retained && now >= evaluatedAt
        val exporter = observedExporter.takeIf { !retained && now >= evaluatedAt &&
            freshness(exporterSampleAt, now, resourceMaxAge) == DockerFreshness.FRESH
        } ?: DockerExporterAvailability.UNKNOWN
        val resourcesCanBeCurrent = inventoryIsCurrent && exporter == DockerExporterAvailability.UP
        return DockerSnapshotView(
            evaluatedAt, inventoryLastSuccessAt, inventory, exporter,
            observations.map {
                DockerContainerView(
                    it.id, it.name, it.state, it.state.takeIf { inventoryIsCurrent },
                    it.cpu.view(now, resourcesCanBeCurrent, retained),
                    it.memory.view(now, resourcesCanBeCurrent, retained),
                )
            },
            knownTotalContainers, selection, retained, issues, resourceFailure,
        )
    }
}

private fun DockerResourceReading?.view(now: Instant, canBeCurrent: Boolean, retained: Boolean): DockerResourceView {
    if (this == null) return DockerResourceView(null, null, DockerFreshness.UNAVAILABLE, null)
    val freshness = freshness(sampleAt, now, resourceMaxAge)
    val previous = retained || isRetained
    val current = value.takeIf { canBeCurrent && !previous && freshness == DockerFreshness.FRESH }
    return DockerResourceView(value, sampleAt, freshness, current, isRetained = previous)
}

private fun freshness(sampleAt: Instant?, now: Instant, maxAge: Duration): DockerFreshness {
    if (sampleAt == null || sampleAt > now) return DockerFreshness.UNVERIFIED
    return if (Duration.between(sampleAt, now) < maxAge) DockerFreshness.FRESH else DockerFreshness.STALE
}

internal sealed interface GrafanaDockerResult {
    fun view(now: Instant): DockerSnapshotView?

    data class Data(val snapshot: DockerSnapshot) : GrafanaDockerResult {
        override fun view(now: Instant) = snapshot.view(now, retained = false)
    }

    data class Failure(val reason: ConnectionResult, private val previous: DockerSnapshot? = null) : GrafanaDockerResult {
        val inventoryStatus: DockerInventoryStatus
            get() = if (reason == ConnectionResult.UNEXPECTED_RESPONSE) DockerInventoryStatus.INCOMPLETE
            else DockerInventoryStatus.UNAVAILABLE

        override fun view(now: Instant) = previous?.view(now, retained = true)?.copy(inventoryStatus = inventoryStatus)
    }
}
