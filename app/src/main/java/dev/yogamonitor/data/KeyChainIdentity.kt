package dev.yogamonitor.data

import android.content.Context
import android.security.KeyChain
import android.security.KeyChainException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun loadKeyChainIdentity(context: Context, alias: String): ClientIdentity? =
    withContext(Dispatchers.IO) {
        try {
            val key = KeyChain.getPrivateKey(context, alias) ?: return@withContext null
            val chain = KeyChain.getCertificateChain(context, alias) ?: return@withContext null
            if (chain.isEmpty()) return@withContext null
            ClientIdentity(key, chain).also { it.checkValidity() }
        } catch (_: KeyChainException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
