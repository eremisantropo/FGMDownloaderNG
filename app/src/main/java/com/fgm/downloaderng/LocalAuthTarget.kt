package com.fgm.downloaderng

import java.net.URI

/** Only the normal Reel or X post URL. No playback URL or cross-provider session. */
internal data class LocalAuthTarget(val provider: AccountProvider, val url: String) {
    val origin: String get() = if (provider == AccountProvider.INSTAGRAM) "https://www.instagram.com/" else "https://x.com/"
    val login: String get() = if (provider == AccountProvider.INSTAGRAM) origin + "accounts/login/" else origin + "i/flow/login"
    val postLabel: String get() = if (provider == AccountProvider.INSTAGRAM) "Reel" else "post"
    fun ownsOrigin(raw: String): Boolean {
        val uri = DownloadPolicy.https(raw) ?: return false
        return uri.host.equals(URI(origin).host, true) && uri.port in listOf(-1, 443)
    }
    fun canNavigate(raw: String): Boolean =
        if (provider == AccountProvider.INSTAGRAM) DownloadPolicy.isInstagram(raw) else ownsOrigin(raw)
    fun matches(raw: String): Boolean = canNavigate(raw) && localAuthTarget(raw) == this
}

internal fun localAuthTarget(raw: String): LocalAuthTarget? {
    val ig = DownloadPolicy.instagramPost(raw)
    if (ig?.kind == "reel") return LocalAuthTarget(AccountProvider.INSTAGRAM, ig.url)
    val x = canonicalAccountPost(raw, AccountProvider.X) ?: return null
    return LocalAuthTarget(AccountProvider.X, x)
}
