package com.fgm.downloaderng

import android.os.SystemClock

/** A click authorizes one local save for one post, not for other page resources. */
internal class TabSaveGate(
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val lifetimeMs: Long = 90_000
) {
    private var target: String? = null
    private var deadline: Long = 0

    fun arm(postKey: String) {
        target = postKey
        deadline = now() + lifetimeMs
    }

    fun isArmedFor(postKey: String?): Boolean =
        postKey != null && target == postKey && now() < deadline

    fun consume(postKey: String?): Boolean {
        if (!isArmedFor(postKey)) return false
        clear()
        return true
    }

    fun clear() { target = null; deadline = 0 }
}

internal fun xSaveKey(post: XPost?) = post?.let { "x:${it.id}" }
internal fun reelSaveKey(post: DownloadPolicy.InstagramPost?) = post?.takeIf { it.kind == "reel" }?.let { "reel:${it.code}" }
