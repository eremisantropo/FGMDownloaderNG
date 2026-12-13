package com.fgm.downloaderng

import android.app.Application
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.ffmpeg.FFmpeg

class FGMApp : Application() {
    companion object {
        @Volatile var engineReady = false
        @Volatile var engineError = ""
    }

    override fun onCreate() {
        super.onCreate()
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
            engineReady = true
        } catch (e: Exception) {
            engineError = e.message ?: e.javaClass.simpleName
            Log.e("FGMDownloaderNG", "Errore motore", e)
        }
    }
}
