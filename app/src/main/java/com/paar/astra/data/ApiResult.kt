package com.paar.astra.data

/** Outcome of one VPS call. Failures carry a category the UI turns into a localized message. */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>

    data class Failure(
        val kind: Kind,
        val code: Int = 0,
        /** Short server-provided reason (never contains the token). */
        val detail: String? = null,
    ) : ApiResult<Nothing>

    enum class Kind {
        /** 401/403 on an authenticated call: the device token was revoked. */
        Unauthorized,
        /** 404/501: the endpoint isn't deployed on this VPS yet. */
        NotAvailable,
        /** Any other HTTP error. */
        Http,
        /** Any other connection failure. */
        Network,
        /** No internet / server unreachable (DNS, refused, timeout). */
        NoInternet,
        /** HTTPS failed because this device's date/time is wrong; detail = "deviceMillis|serverMillis". */
        ClockWrong,
        /** HTTPS failed: this system doesn't trust the server's certificate. */
        TlsUntrusted,
        /** The server answered 2xx with a body we could not read. */
        BadResponse;

        /** Connection problems: retry later rather than give up. */
        val isConnectivity: Boolean get() = this == Network || this == NoInternet || this == ClockWrong || this == TlsUntrusted
    }
}

inline fun <T, R> ApiResult<T>.map(transform: (T) -> R): ApiResult<R> = when (this) {
    is ApiResult.Ok -> ApiResult.Ok(transform(value))
    is ApiResult.Failure -> this
}

fun <T> ApiResult<T>.getOrNull(): T? = (this as? ApiResult.Ok)?.value
