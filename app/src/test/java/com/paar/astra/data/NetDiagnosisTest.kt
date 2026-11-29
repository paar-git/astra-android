package com.paar.astra.data

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetDiagnosisTest {
    private fun ssl(cause: Throwable) = SSLHandshakeException("handshake").apply { initCause(cause) }

    @Test
    fun classifiesTheCausesTheOwnerCanFix() {
        assertEquals(ApiResult.Kind.ClockWrong, NetDiagnosis.classify(ssl(CertificateNotYetValidException("nyv"))))
        assertEquals(ApiResult.Kind.ClockWrong, NetDiagnosis.classify(ssl(CertificateExpiredException("exp"))))
        assertEquals(ApiResult.Kind.TlsUntrusted, NetDiagnosis.classify(ssl(CertPathValidatorException("Trust anchor for certification path not found."))))
        assertEquals(ApiResult.Kind.TlsUntrusted, NetDiagnosis.classify(SSLHandshakeException("bad")))
        assertEquals(ApiResult.Kind.NoInternet, NetDiagnosis.classify(UnknownHostException("x")))
        assertEquals(ApiResult.Kind.NoInternet, NetDiagnosis.classify(ConnectException("refused")))
        assertEquals(ApiResult.Kind.NoInternet, NetDiagnosis.classify(SocketTimeoutException("t")))
        assertEquals(ApiResult.Kind.Network, NetDiagnosis.classify(java.io.IOException("other")))
        assertTrue(ApiResult.Kind.ClockWrong.isConnectivity && ApiResult.Kind.NoInternet.isConnectivity)
        assertFalse(ApiResult.Kind.Unauthorized.isConnectivity)
    }

    @Test
    fun readsTheServerDateAndSpotsAWrongClock() {
        val t = NetDiagnosis.parseHttpDate("Sun, 29 Nov 2026 16:05:00 GMT")!!
        assertEquals(1795968300000L, t)
        assertNull(NetDiagnosis.parseHttpDate("not a date"))
        assertTrue(NetDiagnosis.clockIsWrong(t - 3 * 24 * 3600_000L, t))
        assertFalse(NetDiagnosis.clockIsWrong(t + 5 * 60_000L, t))
    }
}
