package com.fgm.downloaderng

import java.net.URI
import java.util.Locale

internal enum class LabRequestContext(val text: String) {
    ACTIVE_TAB("tab Gecko del post"),
    PROFILE_PROBE("runtime Gecko, stesso profilo ma non contesto del tab"),
    ANONYMOUS_SEGMENT("segmento richiesto senza sessione")
}

internal enum class LabHttpEvidence(val text: String) {
    UNAUTHENTICATED("sessione non disponibile per questa richiesta"),
    SESSION_EXPIRED("il server dichiara la sessione scaduta"),
    MEDIA_URL_EXPIRED("il server dichiara scaduto l’URL multimediale"),
    SERVER_REFUSED("richiesta rifiutata; il codice non identifica il motivo"),
    RATE_LIMITED("limite temporaneo di richieste"),
    OTHER("risposta non completa o non utilizzabile")
}

/** Inspect only bounded evidence. Never echo headers, redirect targets or response text into the log. */
internal fun labHttpEvidence(
    status: Int, authHeader: String? = null, contentType: String? = null,
    errorBody: String? = null, redirectsToLogin: Boolean = false
): LabHttpEvidence {
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    val error = if (mime in setOf("application/json", "application/problem+json", "application/xml", "text/xml")) {
        errorBody.orEmpty().take(4096).lowercase(Locale.ROOT)
    } else ""
    val header = authHeader.orEmpty().take(1024).lowercase(Locale.ROOT)
    val sessionExpired = listOf("session_expired", "sessionexpired", "session has expired", "session expired")
    val urlExpired = listOf("requestexpired", "signatureexpired", "signedurl_expired", "url_expired", "request has expired")
    return when {
        status == 429 -> LabHttpEvidence.RATE_LIMITED
        status in setOf(400, 401, 403, 410) && urlExpired.any(error::contains) -> LabHttpEvidence.MEDIA_URL_EXPIRED
        status in setOf(401, 403) && sessionExpired.any { error.contains(it) || header.contains(it) } ->
            LabHttpEvidence.SESSION_EXPIRED
        status == 401 || redirectsToLogin -> LabHttpEvidence.UNAUTHENTICATED
        status == 403 -> LabHttpEvidence.SERVER_REFUSED
        else -> LabHttpEvidence.OTHER
    }
}

internal fun isLoginRedirect(from: URI, location: String?): Boolean {
    val target = location?.let { runCatching { from.resolve(it).toString() }.getOrNull() } ?: return false
    val isAccountOrigin = DownloadPolicy.accountUrl(target, true) != null || DownloadPolicy.accountUrl(target, false) != null
    if (!isAccountOrigin) return false
    val path = DownloadPolicy.https(target)?.path.orEmpty().trimEnd('/')
    return path == "/accounts/login" || path == "/i/flow/login" || path == "/login"
}
