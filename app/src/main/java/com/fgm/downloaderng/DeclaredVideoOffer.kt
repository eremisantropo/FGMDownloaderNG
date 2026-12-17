package com.fgm.downloaderng

import java.util.Locale

/** Site-declared enclosure only, tied to the exact post and its HTTPS origin. */
internal fun declaredVideoOffer(
    provider: AccountProvider, requested: String, displayed: String, sender: String, candidate: String
): String? {
    if (provider == AccountProvider.YOUTUBE || displayed != sender || candidate.length > 4096) return null
    val current = canonicalAccountPost(sender, provider) ?: return null
    if (!sameAccountPost(current, requested, provider)) return null
    val doc = DownloadPolicy.https(sender) ?: return null
    val file = DownloadPolicy.https(candidate) ?: return null
    if (!doc.host.equals(file.host, ignoreCase = true) || file.rawFragment != null) return null
    val path = file.rawPath.orEmpty().lowercase(Locale.ROOT)
    if (!path.endsWith(".mp4") && !path.endsWith(".webm")) return null
    return file.toString()
}
