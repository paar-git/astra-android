package com.paar.astra.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object BaseUrls {
    const val DEFAULT = "https://181.214.214.64"

    /**
     * Normalizes what the owner typed into an HTTPS base URL. A missing scheme means https;
     * anything that is not https (http, ftp, ...) is rejected: the token must never travel in clear text.
     */
    fun parse(input: String): HttpUrl? {
        val trimmed = input.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.host.isBlank()) return null
        if (url.query != null || url.fragment != null || url.username.isNotEmpty()) return null
        return url
    }
}
