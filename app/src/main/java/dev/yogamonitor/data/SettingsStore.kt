package dev.yogamonitor.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class RefreshInterval(val label: String, val seconds: Long?) {
    MANUAL("Manual", null), TEN_SECONDS("10 sec", 10), FIFTEEN_SECONDS("15 sec", 15), THIRTY_SECONDS("30 sec", 30),
    ONE_MINUTE("1 min", 60), FIVE_MINUTES("5 min", 300),
}

internal data class Settings(
    val baseUrl: String = "",
    val refresh: RefreshInterval = RefreshInterval.FIFTEEN_SECONDS,
    val hasToken: Boolean = false,
    val hasClientCertificate: Boolean = false,
    val nodeExporterJob: String = "",
    val nodeExporterInstance: String = "",
    val piHoleJob: String = "",
    val piHoleInstance: String = "",
) {
    val piHoleSelector: PiHoleTargetSelector?
        get() = if (piHoleJob.isBlank() || piHoleInstance.isBlank()) null else
            runCatching { PiHoleTargetSelector(piHoleJob, piHoleInstance) }.getOrNull()
    val nodeExporterSelector: PiHoleTargetSelector?
        get() = if (nodeExporterJob.isBlank() || nodeExporterInstance.isBlank()) null else
            runCatching { PiHoleTargetSelector(nodeExporterJob, nodeExporterInstance) }.getOrNull()
}

internal interface MonitorSettingsStore {
    fun read(): Settings
    suspend fun save(
        url: String,
        refresh: RefreshInterval,
        replacement: String?,
        remove: Boolean,
        nodeExporterJob: String?,
        nodeExporterInstance: String?,
        piHoleJob: String?,
        piHoleInstance: String?,
    )
    fun certificateAliasFor(url: String): String?
    suspend fun saveCertificateAlias(url: String, alias: String?)
    suspend fun tokenFor(url: String): String?
}

internal class SettingsStore(context: Context) : MonitorSettingsStore {
    private val prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)

    override fun read(): Settings = Settings(
        baseUrl = prefs.getString("base_url", "").orEmpty(),
        refresh = RefreshInterval.entries.firstOrNull { it.name == prefs.getString("refresh", null) }
            ?: RefreshInterval.FIFTEEN_SECONDS,
        hasToken = prefs.contains("token"),
        hasClientCertificate = prefs.contains("client_certificate_alias"),
        nodeExporterJob = prefs.getString("node_exporter_job", "").orEmpty(),
        nodeExporterInstance = prefs.getString("node_exporter_instance", "").orEmpty(),
        piHoleJob = prefs.getString("pihole_job", "").orEmpty(),
        piHoleInstance = prefs.getString("pihole_instance", "").orEmpty(),
    )

    override suspend fun save(
        url: String,
        refresh: RefreshInterval,
        replacement: String?,
        remove: Boolean,
        nodeExporterJob: String?,
        nodeExporterInstance: String?,
        piHoleJob: String?,
        piHoleInstance: String?,
    ) =
        withContext(Dispatchers.IO) {
            val edit = prefs.edit().putString("base_url", url).putString("refresh", refresh.name)
                .putString("pihole_job", piHoleJob.orEmpty())
                .putString("pihole_instance", piHoleInstance.orEmpty())
                .putString("node_exporter_job", nodeExporterJob.orEmpty())
                .putString("node_exporter_instance", nodeExporterInstance.orEmpty())
            val urlChanged = read().baseUrl != url
            when {
                replacement != null -> edit.putString("token", encrypt(url, replacement))
                remove || urlChanged -> edit.remove("token")
            }
            if (urlChanged) edit.remove("client_certificate_alias")
            if (!edit.commit()) throw IOException("Settings write failed")
        }

    override fun certificateAliasFor(url: String): String? =
        if (read().baseUrl == url) prefs.getString("client_certificate_alias", null) else null

    override suspend fun saveCertificateAlias(url: String, alias: String?) = withContext(Dispatchers.IO) {
        if (read().baseUrl != url) throw IOException("Grafana URL changed")
        val edit = prefs.edit().putString("client_certificate_alias", alias)
        if (!edit.commit()) throw IOException("Certificate selection write failed")
    }

    override suspend fun tokenFor(url: String): String? = withContext(Dispatchers.IO) {
        if (read().baseUrl != url) return@withContext null
        val encoded = prefs.getString("token", null) ?: return@withContext null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        if (bytes.size < 28) throw GeneralSecurityException("Invalid encrypted token")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = findKey() ?: throw KeyException("Saved token key is missing")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(url.encodeToByteArray())
        cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }

    private fun encrypt(url: String, token: String): String {
        val key = findKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .run {
                init(
                    KeyGenParameterSpec.Builder(
                        ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
                generateKey()
            }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(url.encodeToByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(token.encodeToByteArray()), Base64.NO_WRAP)
    }

    private fun findKey(): SecretKey? = KeyStore.getInstance(PROVIDER).run {
        load(null)
        getKey(ALIAS, null) as? SecretKey
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "grafana_bearer_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
