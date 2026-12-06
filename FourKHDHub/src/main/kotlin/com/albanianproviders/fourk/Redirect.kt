package com.albanianproviders.fourk

import android.util.Base64
import com.lagradost.api.Log
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.base64Decode
import org.json.JSONObject

private val REDIRECT_REGEX =
    Regex("s\\('o','([A-Za-z0-9+/=]+)'|ck\\('_wp_http_\\d+','([^']+)'")

suspend fun getRedirectLinks(url: String): String {
    val html = runCatching {
        app.get(url).text
    }.getOrElse {
        Log.e("Error", "Failed to load redirect page: ${it.message}")
        return ""
    }

    // Faster than buildString + forEach
    val combined = StringBuilder(128)
    for (m in REDIRECT_REGEX.findAll(html)) {
        m.groups[1]?.value?.let(combined::append)
            ?: m.groups[2]?.value?.let(combined::append)
    }

    if (combined.isEmpty()) return ""

    return runCatching {
        val decoded = base64Decode(
            pen(
                base64Decode(
                    base64Decode(combined.toString())
                )
            )
        )

        val json = JSONObject(decoded)

        val encodedUrl = base64Decode(json.optString("o"))
        if (encodedUrl.isNotBlank()) return@runCatching encodedUrl.trim()

        val data = encode(json.optString("data"))
        val wp = json.optString("blog_url")
        if (wp.isBlank() || data.isBlank()) return@runCatching ""

        app.get("$wp?re=$data")
            .document
            .text()
            .trim()
    }.getOrElse {
        Log.e("Error", "Error processing redirect: ${it.message}")
        url
    }
}

fun encode(value: String): String =
    if (value.isEmpty()) "" else String(Base64.decode(value, Base64.DEFAULT))

fun pen(value: String): String {
    val out = StringBuilder(value.length)
    for (c in value) {
        out.append(
            when (c) {
                in 'A'..'Z' -> ((c - 'A' + 13) % 26 + 'A'.code).toChar()
                in 'a'..'z' -> ((c - 'a' + 13) % 26 + 'a'.code).toChar()
                else -> c
            }
        )
    }
    return out.toString()
}


