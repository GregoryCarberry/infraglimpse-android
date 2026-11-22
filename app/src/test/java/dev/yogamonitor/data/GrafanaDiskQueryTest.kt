package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import java.time.Duration
import java.time.Instant
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaDiskQueryTest {
    private val now = Instant.parse("2026-01-02T12:00:00Z")
    private val end = now.toEpochMilli()
    private val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, now)

    @Test
    fun requestsRootExt4GaugesAndMatchingScrapeTime() {
        val root = """{job="node_exporter",instance="10.10.10.10:9100",device="/dev/sda1",mountpoint="/",fstype="ext4"}"""
        val size = "node_filesystem_size_bytes$root"
        val free = "node_filesystem_free_bytes$root"
        val avail = "node_filesystem_avail_bytes$root"
        val expected = mapOf(
            "K" to size, "L" to free, "M" to avail,
            "N" to size, "O" to free, "P" to avail,
            "Q" to "(timestamp($size) == timestamp($free)) == timestamp($avail)",
        )
        for (range in HistoryRange.entries) {
            val query = GrafanaDashboardQuery(range, now)
            val buffer = Buffer()
            query.body().writeTo(buffer)
            val targets = JSONObject(buffer.readUtf8()).getJSONArray("queries")
            val diskTargets = (0 until targets.length()).map(targets::getJSONObject)
                .filter { it.getString("refId") in expected }
            assertEquals(expected.keys, diskTargets.map { it.getString("refId") }.toSet())
            for (target in diskTargets) {
                val ref = target.getString("refId")
                val historical = ref in setOf("K", "L", "M")
                assertEquals(expected.getValue(ref), target.getString("expr"))
                assertEquals("afknuv48one9sc", target.getJSONObject("datasource").getString("uid"))
                assertEquals(historical, target.getBoolean("range"))
                assertEquals(!historical, target.getBoolean("instant"))
                assertEquals(if (historical) query.step.toMillis() else 15_000L, target.getLong("intervalMs"))
            }
        }
    }

    @Test
    fun computesGiBAndDfPercentageWithReservedBlocks() {
        val result = parse(
            "N" to instant(gib(454)), "O" to instant(gib(435)), "P" to instant(gib(412)),
            "Q" to instant((end - 7_250) / 1_000.0),
        ).disk
        assertEquals(454.0, requireNotNull(result.totalGiB), 0.0)
        assertEquals(19.0, requireNotNull(result.usedGiB), 0.0)
        assertEquals(412.0, requireNotNull(result.availableGiB), 0.0)
        val utilisation = requireNotNull(result.utilisation)
        assertEquals(100.0 * 19 / 431, utilisation.value, 1e-10)
        assertEquals(Duration.ofMillis(7_250), utilisation.sampleAge(now))
        assertFalse(utilisation.isStale(now.plusSeconds(37)))
        assertTrue(utilisation.isStale(now.plusSeconds(38)))
    }

    @Test
    fun keepsRealZeroAndHandlesAnEmptyDenominatorOrInvalidValues() {
        val empty = parse("N" to instant(100), "O" to instant(100), "P" to instant(50)).disk
        assertEquals(0.0, requireNotNull(empty.utilisation).value, 0.0)
        val reserved = parse("N" to instant(100), "O" to instant(100), "P" to instant(0)).disk
        assertEquals(0.0, requireNotNull(reserved.availableGiB), 0.0)
        assertNull(reserved.utilisation)
        val full = parse("N" to instant(100), "O" to instant(0), "P" to instant(0)).disk
        assertEquals(100.0, requireNotNull(full.utilisation).value, 0.0)

        val invalidSize = parse("N" to instant(0), "O" to instant(0), "P" to instant(0)).disk
        assertNull(invalidSize.usedGiB)
        assertNull(invalidSize.utilisation)
        val tooMuchFree = parse("N" to instant(50), "O" to instant(100), "P" to instant(0)).disk
        assertNull(tooMuchFree.usedGiB)
        assertNull(tooMuchFree.utilisation)
        val tooMuchAvailable = parse("N" to instant(100), "O" to instant(40), "P" to instant(50)).disk
        assertNotNull(tooMuchAvailable.usedGiB)
        assertNull(tooMuchAvailable.utilisation)
        val negative = parse("P" to instant(-1)).disk
        assertNull(negative.availableGiB)
    }

    @Test
    fun keepsValidCapacityWhenAnotherInputIsMissingAndRejectsDifferentEvaluations() {
        val missing = parse("N" to instant(100), "O" to instant(null), "P" to instant(25)).disk
        assertNotNull(missing.totalGiB)
        assertNotNull(missing.availableGiB)
        assertNull(missing.usedGiB)
        assertNull(missing.utilisation)

        val differentTimes = parse(
            "N" to instant(100), "O" to frame(listOf(end - 15_000), listOf(40)), "P" to instant(25),
        ).disk
        assertNull(differentTimes.usedGiB)
        assertNull(differentTimes.utilisation)
        val unknownAge = parse(
            "N" to instant(100), "O" to instant(40), "P" to instant(25),
            "Q" to frame(listOf(end - 15_000), listOf((end - 20_000) / 1000)),
        ).disk.utilisation
        assertNotNull(unknownAge)
        assertNull(unknownAge?.sampleAge(now))
    }

    @Test
    fun rejectsCapacityFromAnotherFilesystemOrWithoutIdentity() {
        val wrong = labels().put("device", "/dev/sdb1")
        val result = parse(
            "N" to instant(100), "O" to frame(listOf(end), listOf(40), wrong),
            "P" to frame(listOf(end), listOf(25), null),
        )
        assertEquals(setOf(GrafanaQueryPart.DISK_FREE, GrafanaQueryPart.DISK_AVAILABLE), result.failed)
        assertNull(result.disk.usedGiB)
        assertNull(result.disk.utilisation)
    }

    @Test
    fun joinsHistoryByEvaluationTimeAndPreservesGaps() {
        val times = listOf(end - 45_000, end - 30_000, end - 15_000, end)
        val history = parse(
            "K" to frame(times, listOf(100, 100, 100, 100)),
            "L" to frame(listOf(times[0], times[2], times[3]), listOf(95, 90, 100)),
            "M" to frame(times, listOf(45, 50, null, 40)),
        ).disk.points
        assertEquals(times, history.map { it.time.toEpochMilli() })
        assertEquals(listOf(10.0, null, null, 0.0), history.map { it.value })
    }

    @Test
    fun isolatesDiskApiFailureFromCpuAndRam() {
        val result = parse(
            "B" to frame(listOf(end), listOf(27), null),
            "G" to frame(listOf(end), listOf(59), null),
            "N" to instant(100), "O" to """{"status":400,"error":"fixture failure"}""",
        )
        assertEquals(27.0, result.cpu.latest?.value)
        assertEquals(59.0, result.ram.utilisation?.value)
        assertEquals(setOf(GrafanaQueryPart.DISK_FREE), result.failed)
        assertNotNull(result.disk.totalGiB)
        assertNull(result.disk.usedGiB)
        assertNull(result.disk.utilisation)
        assertFalse(result.allReturnedFailed(MetricGroup.DISK))
        assertEquals(
            GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR),
            parseDashboardResponse("""{"results":{"O":{"status":400}}}""", query),
        )
    }

    private fun parse(vararg entries: Pair<String, String>): GrafanaDashboardResult.Data {
        val body = entries.joinToString(",") { (ref, result) -> "\"$ref\":$result" }
        return parseDashboardResponse("""{"results":{$body}}""", query) as GrafanaDashboardResult.Data
    }

    private fun instant(value: Number?): String = frame(listOf(end), listOf(value))

    private fun frame(times: List<Long>, values: List<Number?>, labels: JSONObject? = labels()): String {
        val labelField = labels?.let { ""","labels":$it""" }.orEmpty()
        return """{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"$labelField}]},
            "data":{"values":[$times,$values]}}]}"""
    }

    private fun labels(): JSONObject = JSONObject(
        """{"job":"node_exporter","instance":"10.10.10.10:9100","device":"/dev/sda1","mountpoint":"/","fstype":"ext4"}""",
    )

    private fun gib(value: Long): Long = value * 1_073_741_824L
}
