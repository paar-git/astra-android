package com.paar.astra.data

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLException
import kotlin.math.abs

/**
 * Why a call to the VPS failed, in words the owner can act on in the car: no internet, the
 * head unit's clock is wrong (very common on car units, and fatal for HTTPS), or the system
 * doesn't trust the server's certificate. Everything else stays a plain network error.
 */
object NetDiagnosis {

    /** Classifies a failed call's exception (walks the cause chain). */
    fun classify(e: Throwable): ApiResult.Kind {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        return when {
            chain.any { it is CertificateNotYetValidException || it is CertificateExpiredException } -> ApiResult.Kind.ClockWrong
            chain.any { it is CertPathValidatorException } -> ApiResult.Kind.TlsUntrusted
            chain.any { it is SSLException } -> ApiResult.Kind.TlsUntrusted
            chain.any { it is UnknownHostException || it is NoRouteToHostException || it is ConnectException } -> ApiResult.Kind.NoInternet
            chain.any { it is SocketTimeoutException } -> ApiResult.Kind.NoInternet
            else -> ApiResult.Kind.Network
        }
    }

    private val httpDate: SimpleDateFormat
        get() = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }

    /** Parses an HTTP `Date:` header value; null if it isn't one. */
    fun parseHttpDate(value: String): Long? = try {
        httpDate.parse(value.trim())?.time
    } catch (e: Exception) {
        null
    }

    /**
     * The real time according to the server, read from the `Date:` header of a plain HTTP HEAD
     * on port 80 over a raw socket. Nothing is sent but "HEAD /", so no secret ever travels in
     * clear text; it is only used to tell the owner his car's clock is off.
     */
    fun serverTime(host: String, timeoutMs: Int = 5000): Long? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, 80), timeoutMs)
            s.soTimeout = timeoutMs
            s.getOutputStream().write("HEAD / HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            generateSequence { reader.readLine() }
                .take(40)
                .takeWhile { it.isNotEmpty() }
                .firstOrNull { it.startsWith("Date:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.let(::parseHttpDate)
        }
    } catch (e: Exception) {
        null
    }

    /** More than this apart and HTTPS certificates (valid ~6 days) can't be checked correctly. */
    const val MAX_SKEW_MS = 60 * 60 * 1000L

    fun clockIsWrong(device: Long, server: Long): Boolean = abs(device - server) > MAX_SKEW_MS

    fun day(millis: Long): String =
        SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()).format(java.util.Date(millis))
}
