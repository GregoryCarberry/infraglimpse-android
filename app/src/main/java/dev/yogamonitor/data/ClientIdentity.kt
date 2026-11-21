package dev.yogamonitor.data

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

internal class ClientIdentity(
    private val privateKey: PrivateKey,
    private val chain: Array<X509Certificate>,
) : X509ExtendedKeyManager() {
    fun checkValidity() {
        chain.forEach { it.checkValidity() }
    }

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? {
        if (!privateKey.algorithm.equals(keyType, ignoreCase = true)) return null
        if (!issuers.isNullOrEmpty() && chain.none { it.issuerX500Principal in issuers }) return null
        return arrayOf(TLS_ALIAS)
    }

    override fun chooseClientAlias(
        keyTypes: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?,
    ): String? = keyTypes?.firstNotNullOfOrNull { getClientAliases(it, issuers)?.first() }

    override fun chooseEngineClientAlias(
        keyTypes: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?,
    ): String? = chooseClientAlias(keyTypes, issuers, null)

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == TLS_ALIAS) chain.copyOf() else null

    override fun getPrivateKey(alias: String?): PrivateKey? =
        if (alias == TLS_ALIAS) privateKey else null

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    private companion object {
        const val TLS_ALIAS = "client"
    }
}
