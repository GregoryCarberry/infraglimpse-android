package dev.yogamonitor.data

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

internal fun parseGrafanaUrl(raw: String): HttpUrl? {
    val value = raw.trim()
    if (!value.startsWith("https://", ignoreCase = true) || '\\' in value) return null
    val authority = value.substring(8).substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isBlank() || '@' in authority) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (url.encodedQuery != null || url.encodedFragment != null) return null
    return url.toString().trimEnd('/').toHttpUrlOrNull()
}

internal fun isGrafanaToken(token: String): Boolean =
    token.isNotEmpty() && token.all { it in '!'..'~' }

internal enum class ConnectionResult {
    VERIFIED, TOKEN_REJECTED, ACCESS_DENIED, REDIRECTED, UNEXPECTED_RESPONSE,
    NETWORK_ERROR, TLS_ERROR, SERVER_IDENTITY_ERROR, CLIENT_CERTIFICATE_NOT_USED, QUERY_ERROR,
}

internal class GrafanaClient(
    client: OkHttpClient = OkHttpClient(),
    private val trustManager: () -> X509TrustManager = ::platformTrustManager,
    private val evictClientPool: (ConnectionPool) -> Unit = ConnectionPool::evictAll,
) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun checkAccess(
        baseUrl: HttpUrl, token: String, identity: ClientIdentity? = null,
    ): ConnectionResult = execute(
        baseUrl, token, identity, "api/org/", maxBytes = 16_384, onFailure = { it },
    ) { _, body ->
        val org = JSONObject(body)
        if (org.optLong("id") > 0 && org.optString("name").isNotBlank()) {
            ConnectionResult.VERIFIED
        } else {
            ConnectionResult.UNEXPECTED_RESPONSE
        }
    }

    suspend fun queryDashboard(
        baseUrl: HttpUrl, token: String, identity: ClientIdentity?, query: GrafanaDashboardQuery,
    ): GrafanaDashboardResult = execute(
        baseUrl, token, identity, "api/ds/query", query.body(), maxBytes = 262_144,
        onFailure = { GrafanaDashboardResult.Failure(it) },
    ) { status, body ->
        val result = parseDashboardResponse(body, query)
        if (status == 200 || result is GrafanaDashboardResult.Data && result.failed.isNotEmpty()) result
        else GrafanaDashboardResult.Failure(ConnectionResult.QUERY_ERROR)
    }

    suspend fun queryPiHole(
        baseUrl: HttpUrl, token: String, identity: ClientIdentity?, query: GrafanaPiHoleQuery,
    ): GrafanaPiHoleResult = execute(
        baseUrl, token, identity, "api/ds/query", query.body(), maxBytes = 65_536,
        onFailure = { GrafanaPiHoleResult.Failure(it) },
    ) { status, body ->
        val result = parseGrafanaPiHoleResponse(body, query)
        if (status == 200 || (status == 207 || status == 400) &&
            result is GrafanaPiHoleResult.Data && result.snapshot.hasUsableMetric()
        ) {
            result
        } else {
            GrafanaPiHoleResult.Failure(ConnectionResult.QUERY_ERROR)
        }
    }

    suspend fun queryDocker(
        baseUrl: HttpUrl,
        token: String,
        identity: ClientIdentity?,
        query: GrafanaDockerQuery,
        canQueryResources: () -> Boolean = { true },
    ): GrafanaDockerResult {
        val inventory = queryDockerPhase(baseUrl, token, identity, query.inventoryBody()) { body ->
            parseDockerInventory(body, query)
        }
        val snapshot = when (inventory) {
            is GrafanaDockerResult.Data -> inventory.snapshot
            is GrafanaDockerResult.Failure -> return inventory
        }
        val ids = snapshot.runningIds
        currentCoroutineContext().ensureActive()
        if (ids.isEmpty() || !canQueryResources()) return inventory
        return when (val resources = queryDockerPhase(
            baseUrl, token, identity, query.resourceBody(ids), priorIssueParts = snapshot.issues.keys,
        ) { body ->
            parseDockerResources(body, query, snapshot)
        }) {
            is GrafanaDockerResult.Data -> resources
            is GrafanaDockerResult.Failure -> GrafanaDockerResult.Data(snapshot.copy(resourceFailure = resources.reason))
        }
    }

    private suspend fun queryDockerPhase(
        baseUrl: HttpUrl,
        token: String,
        identity: ClientIdentity?,
        request: RequestBody,
        priorIssueParts: Set<DockerQueryPart> = emptySet(),
        parse: (String) -> GrafanaDockerResult,
    ): GrafanaDockerResult = execute(
        baseUrl, token, identity, "api/ds/query", request, maxBytes = 262_144,
        onFailure = { GrafanaDockerResult.Failure(it) },
    ) { status, body ->
        val result = parse(body)
        if (status == 200 || result is GrafanaDockerResult.Data &&
            result.snapshot.issues.any { (part, issues) ->
                part !in priorIssueParts && DockerQueryIssue.QUERY_ERROR in issues
            }
        ) result else GrafanaDockerResult.Failure(ConnectionResult.QUERY_ERROR)
    }

    private suspend fun <T> execute(
        baseUrl: HttpUrl,
        token: String,
        identity: ClientIdentity?,
        path: String,
        body: RequestBody? = null,
        maxBytes: Long,
        onFailure: (ConnectionResult) -> T,
        onBody: (Int, String) -> T,
    ): T = withContext(Dispatchers.IO) {
        require(baseUrl.isHttps)
        val endpoint = baseUrl.newBuilder().apply {
            if (baseUrl.pathSegments.last().isEmpty()) removePathSegment(baseUrl.pathSize - 1)
        }.addPathSegments(path).build()
        val request = Request.Builder().url(endpoint)
            .method(if (body == null) "GET" else "POST", body)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        val connection = try {
            if (identity == null) http else withClientIdentity(identity)
        } catch (_: GeneralSecurityException) {
            return@withContext onFailure(ConnectionResult.TLS_ERROR)
        }
        val call = connection.newCall(request)
        try {
            call.await { response ->
                when (response.code) {
                    200, 207, 400 -> {
                        if (response.code != 200 && body == null) {
                            return@await onFailure(ConnectionResult.UNEXPECTED_RESPONSE)
                        }
                        val bytes = response.peekBody(maxBytes + 1).bytes()
                        if (bytes.size > maxBytes) onFailure(ConnectionResult.UNEXPECTED_RESPONSE)
                        else onBody(response.code, bytes.decodeToString())
                    }
                    401 -> onFailure(ConnectionResult.TOKEN_REJECTED)
                    403 -> onFailure(ConnectionResult.ACCESS_DENIED)
                    in 300..399 -> onFailure(ConnectionResult.REDIRECTED)
                    in 400..599 -> onFailure(
                        if (body == null) ConnectionResult.UNEXPECTED_RESPONSE else ConnectionResult.QUERY_ERROR,
                    )
                    else -> onFailure(ConnectionResult.UNEXPECTED_RESPONSE)
                }
            }
        } catch (cancelled: CancellationException) {
            // Cancel here because a continuation's cancellation handler may run on the caller's thread.
            call.cancel()
            throw cancelled
        } catch (_: ClientCertificateNotUsed) {
            onFailure(ConnectionResult.CLIENT_CERTIFICATE_NOT_USED)
        } catch (_: SSLPeerUnverifiedException) {
            onFailure(ConnectionResult.SERVER_IDENTITY_ERROR)
        } catch (_: SSLException) {
            onFailure(ConnectionResult.TLS_ERROR)
        } catch (_: IOException) {
            onFailure(ConnectionResult.NETWORK_ERROR)
        } catch (_: JSONException) {
            onFailure(ConnectionResult.UNEXPECTED_RESPONSE)
        } finally {
            if (identity != null) evictClientPool(connection.connectionPool)
        }
    }

    private fun withClientIdentity(identity: ClientIdentity): OkHttpClient {
        val trust = trustManager()
        val tls = SSLContext.getInstance("TLS").apply {
            init(arrayOf(identity), arrayOf(trust), null)
        }
        return http.newBuilder()
            .connectionPool(ConnectionPool())
            .sslSocketFactory(tls.socketFactory, trust)
            .addNetworkInterceptor { chain ->
                // The TLS handshake runs before this interceptor writes the bearer header.
                if (chain.connection()?.handshake()?.localCertificates.isNullOrEmpty()) {
                    throw ClientCertificateNotUsed()
                }
                chain.proceed(chain.request())
            }
            .build()
    }

    private class ClientCertificateNotUsed : IOException()
}

private fun platformTrustManager(): X509TrustManager =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(null as KeyStore?)
        trustManagers.filterIsInstance<X509TrustManager>().single()
    }

private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use {
                    if (!continuation.isActive) return
                    read(it)
                }
            } catch (error: Exception) {
                continuation.resumeWithException(error)
                return
            }
            continuation.resume(result)
        }
    })
}
