package com.albanianproviders

import android.os.SystemClock
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI

internal class ProviderDomain(provider: String, fallback: String) {
    private val configUrl =
        "https://raw.githubusercontent.com/jurim007/cs-007-extension/main/$provider/domain.txt"
    private val lock = Mutex()
    private var domain = fallback
    private var nextCheck = 0L

    suspend fun current(): String = lock.withLock {
        if (SystemClock.elapsedRealtime() >= nextCheck) {
            val updated = try {
                val response = app.get(configUrl, timeout = 4)
                if (response.code == 200) {
                    val uri = URI(response.text.trim().trimEnd('/'))
                    uri.toString().takeIf {
                        uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                            uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null
                    }
                } else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (updated != null) domain = updated
            nextCheck = SystemClock.elapsedRealtime() + if (updated == null) 60_000L else 900_000L
        }
        domain
    }
}

// Catalog and episode links saved by Cloudstream can still contain a previous host.
internal fun catalogUrl(domain: String, url: String): String {
    val uri = URI(url)
    return domain + "/" + uri.rawPath.orEmpty().trimStart('/') +
        (uri.rawQuery?.let { "?$it" } ?: "")
}
