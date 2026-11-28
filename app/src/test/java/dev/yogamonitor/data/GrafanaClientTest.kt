package dev.yogamonitor.data

import dev.yogamonitor.metrics.HistoryRange
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GrafanaClientTest {
    @Test
    fun acceptsHttpsHostsPortsAndSubpaths() {
        assertEquals("https://grafana.example.com/", parseGrafanaUrl(" https://grafana.example.com/ ").toString())
        assertEquals("https://192.0.2.10:8443/grafana", parseGrafanaUrl("https://192.0.2.10:8443/grafana/").toString())
    }

    @Test
    fun rejectsCleartextAndAmbiguousAddresses() {
        listOf(
            "http://grafana.example.com", "grafana.example.com", "https:///grafana.example.com",
            "https://person@grafana.example.com", "https://@grafana.example.com",
            "https://grafana.example.com?a=1", "https://grafana.example.com#anchor",
        ).forEach { assertNull(it, parseGrafanaUrl(it)) }
        assertTrue(isGrafanaToken("fixture-token"))
        assertTrue(!isGrafanaToken("fixture\nheader"))
    }

    @Test
    fun probesGrafanaUnderConfiguredSubpathWithBearerHeader() = withServer { server, client ->
        server.enqueue(MockResponse().setBody("""{"id":1,"name":"Fixture org"}"""))
        val result = client.checkAccess(server.url("/grafana/"), "fixture-token")
        assertEquals(ConnectionResult.VERIFIED, result)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/grafana/api/org/", request.path)
        assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
    }

    @Test
    fun refusesRedirectsAndHandlesAccessFailures() = withServer { server, client ->
        val responses = listOf(
            MockResponse().setResponseCode(302).setHeader("Location", server.url("/login")) to ConnectionResult.REDIRECTED,
            MockResponse().setResponseCode(401) to ConnectionResult.TOKEN_REJECTED,
            MockResponse().setResponseCode(403) to ConnectionResult.ACCESS_DENIED,
            MockResponse().setBody("<html>Sign in</html>") to ConnectionResult.UNEXPECTED_RESPONSE,
        )
        responses.forEach { (response, expected) ->
            server.enqueue(response)
            assertEquals(expected, client.checkAccess(server.url("/"), "fixture-token"))
        }
        assertEquals(responses.size, server.requestCount)
    }

    @Test
    fun sendsClientCertificateAndBearerToProtectedGrafana() = withMutualTls { server, client, identity, credential ->
        server.enqueue(MockResponse().setBody("""{"id":1,"name":"Fixture org"}"""))
        val result = client.checkAccess(server.url("/"), "fixture-token", identity)
        assertEquals(ConnectionResult.VERIFIED, result)
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("/api/org/", request.path)
        assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
        assertEquals(credential.certificate, request.handshake?.peerCertificates?.firstOrNull())
    }

    @Test
    fun preservesStructuredPiHolePartialResponsesButRejectsMalformedErrors() = withServer { server, client ->
        val query = GrafanaPiHoleQuery(
            Instant.parse("2026-01-02T12:00:00Z"),
            PiHoleTargetSelector("fixture", "fixture:9100"),
            java.time.Duration.ofSeconds(45),
        )
        server.enqueue(MockResponse().setResponseCode(207).setBody(piHolePartialBody(query)))
        server.enqueue(MockResponse().setResponseCode(400).setBody(piHolePartialBody(query)))
        server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":\"malformed fixture\"}"))
        assertTrue(client.queryPiHole(server.url("/"), "fixture-token", null, query) is GrafanaPiHoleResult.Data)
        assertTrue(client.queryPiHole(server.url("/"), "fixture-token", null, query) is GrafanaPiHoleResult.Data)
        assertEquals(
            GrafanaPiHoleResult.Failure(ConnectionResult.QUERY_ERROR),
            client.queryPiHole(server.url("/"), "fixture-token", null, query),
        )
    }

    @Test
    fun sendsPiHoleQueryThroughBearerAndMutualTlsTransport() = withMutualTls { server, client, identity, credential ->
        val query = GrafanaPiHoleQuery(
            Instant.parse("2026-01-02T12:00:00Z"),
            PiHoleTargetSelector("fixture", "fixture:9100"),
            java.time.Duration.ofSeconds(45),
        )
        server.enqueue(MockResponse().setBody(piHolePartialBody(query)))
        assertTrue(client.queryPiHole(server.url("/"), "fixture-token", identity, query) is GrafanaPiHoleResult.Data)
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
        assertEquals(credential.certificate, request.handshake?.peerCertificates?.firstOrNull())
    }

    @Test
    fun cancelsPiHoleCallThroughTheSharedTransport() = withMutualTls { server, client, identity, _ ->
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val query = GrafanaPiHoleQuery(
            Instant.parse("2026-01-02T12:00:00Z"),
            PiHoleTargetSelector("fixture", "fixture:9100"),
            java.time.Duration.ofSeconds(45),
        )
        val refresh = launch { client.queryPiHole(server.url("/"), "fixture-token", identity, query) }
        try {
            withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
        } finally {
            refresh.cancelAndJoin()
        }
    }

    @Test
    fun sendsBothDockerPhasesThroughMutualTlsAndPreservesPartialData() =
        withMutualTls { server, client, identity, credential ->
            val query = GrafanaDockerQuery(Instant.parse("2026-01-02T12:00:00Z"))
            val running = "a".repeat(64)
            val stopped = "b".repeat(64)
            server.enqueue(MockResponse().setBody(dockerInventory(query, running, stopped)))
            val labels = """"job":"cadvisor_docker","instance":"cadvisor:8080","id":"/system.slice/docker-$running.scope""""
            val memory = dockerFrame(query, labels, 22)
            val time = dockerFrame(query, labels, query.evaluatedAt.epochSecond)
            server.enqueue(MockResponse().setResponseCode(400).setBody(
                """{"results":{"CPU":{"status":400,"error":"fixture"},"CPU_SAMPLE_TIME":{"frames":[]},"MEMORY":{"frames":[$memory]},"MEMORY_SAMPLE_TIME":{"frames":[$time]}}}""",
            ))
            val result = client.queryDocker(server.url("/grafana/"), "fixture-token", identity, query)
                as GrafanaDockerResult.Data
            val view = result.snapshot.view(query.evaluatedAt, retained = false)
            assertEquals(setOf(DockerQueryIssue.QUERY_ERROR), view.issues[DockerQueryPart.CPU])
            assertEquals(22.0, view.containers.single { it.id == running }.memoryWorkingSetMiB.currentValue)
            assertEquals(2, view.displayedContainers)
            for (phase in listOf("INVENTORY", "CPU")) {
                val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("POST", request.method)
                assertEquals("/grafana/api/ds/query", request.path)
                assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
                assertEquals(credential.certificate, request.handshake?.peerCertificates?.firstOrNull())
                val targets = JSONObject(request.body.readUtf8()).getJSONArray("queries")
                assertEquals(4, targets.length())
                assertEquals(phase, targets.getJSONObject(0).getString("refId"))
                assertTrue((0 until targets.length()).all { targets.getJSONObject(it).getBoolean("instant") })
                if (phase == "CPU") {
                    assertTrue(targets.toString().contains(running))
                    assertFalse(targets.toString().contains(stopped))
                }
            }
        }

    @Test
    fun distinguishesOversizedInventoryAndResourceResponses() = withMutualTls { server, client, identity, _ ->
        val query = GrafanaDockerQuery(Instant.parse("2026-01-02T12:00:00Z"))
        val url = server.url("/")
        server.enqueue(MockResponse().setBody(dockerInventory(query, "a".repeat(64), "b".repeat(64))))
        server.enqueue(MockResponse().setBody("""{"results":{}}""" + " ".repeat(262_144)))
        val partial = client.queryDocker(url, "fixture-token", identity, query) as GrafanaDockerResult.Data
        assertEquals(ConnectionResult.UNEXPECTED_RESPONSE, partial.snapshot.resourceFailure)
        assertEquals(DockerInventoryStatus.FRESH, partial.snapshot.inventoryStatus(query.evaluatedAt))
        assertEquals(2, partial.snapshot.view(query.evaluatedAt, retained = false).displayedContainers)

        server.enqueue(MockResponse().setBody("""{"results":{}}""" + " ".repeat(262_144)))
        assertEquals(
            GrafanaDockerResult.Failure(ConnectionResult.UNEXPECTED_RESPONSE),
            client.queryDocker(url, "fixture-token", identity, query),
        )
        assertEquals(3, server.requestCount)
    }

    private fun dockerInventory(query: GrafanaDockerQuery, running: String, stopped: String): String {
        val node = """"job":"node_exporter","instance":"10.10.10.10:9100""""
        val cadvisor = """"job":"cadvisor_docker","instance":"cadvisor:8080""""
        val live = dockerFrame(query, """$node,"container_id":"$running","name":"live","state":"running"""", 1)
        val stoppedFrame = dockerFrame(query, """$node,"container_id":"$stopped","name":"stopped","state":"exited"""", 1)
        val success = dockerFrame(query, node, query.evaluatedAt.epochSecond)
        val up = dockerFrame(query, cadvisor, 1)
        val time = dockerFrame(query, cadvisor, query.evaluatedAt.epochSecond)
        return """{"results":{"INVENTORY":{"frames":[$live,$stoppedFrame]},"INVENTORY_LAST_SUCCESS":{"frames":[$success]},"CADVISOR_UP":{"frames":[$up]},"CADVISOR_SAMPLE_TIME":{"frames":[$time]}}}"""
    }

    private fun dockerFrame(query: GrafanaDockerQuery, labels: String, value: Number): String =
        """{"schema":{"fields":[{"type":"time"},{"type":"number","labels":{$labels}}]},"data":{"values":[[${query.evaluatedAt.toEpochMilli()}],[$value]]}}"""

    @Test
    fun postsCpuAndRamThroughTheSameMutualTlsTransport() = withMutualTls { server, client, identity, credential ->
        val end = Instant.parse("2026-01-02T12:00:00Z")
        server.enqueue(MockResponse().setBody(
            """{"results":{"A":{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"}]},"data":{"values":[[${end.toEpochMilli()}],[42.5]]}}]},"G":{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"}]},"data":{"values":[[${end.toEpochMilli()}],[59]]}}]}}}""",
        ))
        val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, end)
        val result = client.queryDashboard(server.url("/grafana/"), "fixture-token", identity, query)
        result as GrafanaDashboardResult.Data
        assertEquals(42.5, result.cpu.points.single().value)
        assertEquals(59.0, result.ram.utilisation?.value)
        assertEquals(1, server.requestCount)
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/grafana/api/ds/query", request.path)
        assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
        assertEquals(credential.certificate, request.handshake?.peerCertificates?.firstOrNull())
        val targets = JSONObject(request.body.readUtf8()).getJSONArray("queries")
        assertEquals(23, targets.length())
        assertEquals("R", targets.getJSONObject(17).getString("refId"))
        assertEquals("G", targets.getJSONObject(6).getString("refId"))
        val target = targets.getJSONObject(0)
        assertEquals("afknuv48one9sc", target.getJSONObject("datasource").getString("uid"))
        assertEquals(
            """100 * (1 - avg(irate(node_cpu_seconds_total{job="node_exporter",instance="10.10.10.10:9100",mode="idle"}[1m])))""",
            target.getString("expr"),
        )
    }

    @Test
    fun keepsTheAverageWhenGrafanaReportsAPartialQueryFailure() = withMutualTls { server, client, identity, _ ->
        val end = Instant.parse("2026-01-02T12:00:00Z")
        val body = """{"results":{"B":{"status":400,"error":"fixture error"},
            "C":{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"}]},
            "data":{"values":[[${end.toEpochMilli()}],[12.5]]}}]}}}"""
        val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, end)
        for (status in listOf(207, 400)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            val result = client.queryDashboard(server.url("/"), "fixture-token", identity, query)
            result as GrafanaDashboardResult.Data
            assertEquals(MetricReading(12.5, end), result.cpu.average)
            assertEquals(setOf(GrafanaQueryPart.CPU_LATEST), result.failed)
        }
    }

    @Test
    fun keepsCpuAndRamWhenGrafanaReturnsHttp400ForAPartialDiskFailure() =
        withMutualTls { server, client, identity, _ ->
            val end = Instant.parse("2026-01-02T12:00:00Z")
            val frame = """{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number"}]},
                "data":{"values":[[${end.toEpochMilli()}],[42.5]]}}]}"""
            server.enqueue(MockResponse().setResponseCode(400).setBody(
                """{"results":{"B":$frame,"G":$frame,"O":{"status":400,"error":"fixture disk failure"}}}""",
            ))
            val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, end)
            val result = client.queryDashboard(server.url("/"), "fixture-token", identity, query)
                as GrafanaDashboardResult.Data
            assertEquals(42.5, result.cpu.latest?.value)
            assertEquals(42.5, result.ram.utilisation?.value)
            assertEquals(setOf(GrafanaQueryPart.DISK_FREE), result.failed)
        }

    @Test
    fun keepsValidTxOnAPartialRxFailureOverMutualTls() = withMutualTls { server, client, identity, credential ->
        val end = Instant.parse("2026-01-02T12:00:00Z")
        val labels = JSONObject(ETHERNET_LABELS)
        val resultJson = """{"results":{"T":{"status":400,"error":"fixture RX failure"},
            "U":{"status":200,"frames":[{"schema":{"fields":[{"type":"time"},{"type":"number","labels":$labels}]},
            "data":{"values":[[${end.toEpochMilli()}],[0.075]]}}]}}}"""
        server.enqueue(MockResponse().setResponseCode(400).setBody(resultJson))
        val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, end)
        val result = client.queryDashboard(server.url("/"), "fixture-token", identity, query)
            as GrafanaDashboardResult.Data
        assertEquals(0.075, result.network.tx.latest?.value)
        assertNull(result.network.rx.latest)
        assertEquals(setOf(GrafanaQueryPart.NETWORK_RX_LATEST), result.failed)
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals(1, server.requestCount)
        assertEquals("/api/ds/query", request.path)
        assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
        assertEquals(credential.certificate, request.handshake?.peerCertificates?.firstOrNull())
    }

    @Test
    fun refusesBearerWhenServerDoesNotNegotiateTheSelectedCertificate() =
        withMutualTls(requireClientAuth = false) { server, client, identity, _ ->
            assertEquals(
                ConnectionResult.CLIENT_CERTIFICATE_NOT_USED,
                client.checkAccess(server.url("/"), "fixture-token", identity),
            )
            assertEquals(0, server.requestCount)
        }

    @Test
    fun mutualTlsStillChecksServerTrustAndHostname() = withMutualTls { server, client, identity, _ ->
        assertEquals(
            ConnectionResult.TLS_ERROR,
            GrafanaClient().checkAccess(server.url("/"), "fixture-token", identity),
        )
        assertEquals(
            ConnectionResult.SERVER_IDENTITY_ERROR,
            client.checkAccess(server.url("/").newBuilder().host("127.0.0.1").build(), "fixture-token", identity),
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun evictsIdleTlsConnectionsOffTheCallerThreadAfterSuccessAndParseFailure() {
        val caller = Thread.currentThread()
        val cleanup = mutableListOf<Pair<Thread, Int>>()
        withMutualTls(evictClientPool = { pool ->
            cleanup += Thread.currentThread() to pool.idleConnectionCount()
            pool.evictAll()
        }) { server, client, identity, _ ->
            server.enqueue(MockResponse().setBody("""{"id":1,"name":"Fixture org"}"""))
            server.enqueue(MockResponse().setBody("{"))
            val url = server.url("/")
            assertEquals(ConnectionResult.VERIFIED, client.checkAccess(url, "fixture-token", identity))
            assertEquals(ConnectionResult.UNEXPECTED_RESPONSE, client.checkAccess(url, "fixture-token", identity))
        }
        assertEquals(listOf(1, 1), cleanup.map { it.second })
        assertTrue("Idle TLS cleanup ran on the caller thread", cleanup.none { it.first === caller })
    }

    @Test
    fun cancelsCpuCallAndEvictsItsPoolOffTheCallerThread() {
        val caller = Thread.currentThread()
        val cancellationThreads = mutableListOf<Thread>()
        val evictionThreads = mutableListOf<Thread>()
        val listener = object : EventListener() {
            override fun canceled(call: Call) {
                cancellationThreads += Thread.currentThread()
            }
        }
        withMutualTls(eventListener = listener, evictClientPool = { pool ->
            evictionThreads += Thread.currentThread()
            pool.evictAll()
        }) { server, client, identity, _ ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val refresh = launch {
                val query = GrafanaDashboardQuery(HistoryRange.FIFTEEN_MINUTES, Instant.now())
                client.queryDashboard(server.url("/"), "fixture-token", identity, query)
            }
            try {
                val request = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
                assertEquals("/api/ds/query", request?.path)
            } finally {
                refresh.cancelAndJoin()
            }
        }
        assertTrue("CPU call cancellation ran on the caller thread", cancellationThreads.single() !== caller)
        assertTrue("CPU pool eviction ran on the caller thread", evictionThreads.single() !== caller)
    }

    @Test
    fun detectsExpiredAndNotYetValidClientCertificates() {
        val now = System.currentTimeMillis()
        val expired = HeldCertificate.Builder().validityInterval(now - 120_000, now - 60_000).build()
        val future = HeldCertificate.Builder().validityInterval(now + 60_000, now + 120_000).build()
        assertThrows(CertificateExpiredException::class.java) {
            ClientIdentity(expired.keyPair.private, arrayOf(expired.certificate)).checkValidity()
        }
        assertThrows(CertificateNotYetValidException::class.java) {
            ClientIdentity(future.keyPair.private, arrayOf(future.certificate)).checkValidity()
        }
    }

    private fun withMutualTls(
        requireClientAuth: Boolean = true,
        eventListener: EventListener = EventListener.NONE,
        evictClientPool: (ConnectionPool) -> Unit = ConnectionPool::evictAll,
        test: suspend CoroutineScope.(MockWebServer, GrafanaClient, ClientIdentity, HeldCertificate) -> Unit,
    ) {
        val serverCertificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val clientCa = HeldCertificate.Builder().certificateAuthority(0).build()
        val credential = HeldCertificate.Builder().signedBy(clientCa).build()
        val identity = ClientIdentity(credential.keyPair.private, arrayOf(credential.certificate, clientCa.certificate))
        val serverTls = HandshakeCertificates.Builder().heldCertificate(serverCertificate)
            .addTrustedCertificate(clientCa.certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(serverCertificate.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            if (requireClientAuth) server.requireClientAuth()
            server.start()
            val client = GrafanaClient(
                client = OkHttpClient.Builder().eventListener(eventListener).build(),
                trustManager = { clientTls.trustManager },
                evictClientPool = evictClientPool,
            )
            runBlocking { test(server, client, identity, credential) }
        }
    }

    private fun withServer(test: suspend (MockWebServer, GrafanaClient) -> Unit) {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = GrafanaClient(
            OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build(),
        )
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start()
            runBlocking { test(server, client) }
        }
    }

    private fun piHolePartialBody(query: GrafanaPiHoleQuery): String {
        fun frame(value: Double): JSONObject = JSONObject()
            .put("schema", JSONObject().put("fields", org.json.JSONArray()
                .put(JSONObject().put("name", "Time").put("type", "time"))
                .put(JSONObject().put("name", "Value").put("type", "number")
                    .put("labels", JSONObject().put("job", query.target.job).put("instance", query.target.instance)))))
            .put("data", JSONObject().put("values", org.json.JSONArray()
                .put(org.json.JSONArray().put(query.evaluatedAt.toEpochMilli()))
                .put(org.json.JSONArray().put(value))))
        return JSONObject().put("results", JSONObject()
            .put(PiHoleQueryPart.STATUS.ref, JSONObject().put("frames", org.json.JSONArray().put(frame(1.0))))
            .put(PiHoleQueryPart.STATUS_TIME.ref, JSONObject().put("frames", org.json.JSONArray().put(frame(query.evaluatedAt.epochSecond.toDouble())))))
            .toString()
    }
}
