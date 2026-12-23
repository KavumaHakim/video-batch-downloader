package io.github.kavumahakim.vbd

import android.app.Application

class VbdApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        SongInfo.lyricsDir = java.io.File(filesDir, "lyrics")
        Downloads.init(this)
        Streams.init(this)
        MusicStore.init(this)
        Follows.init(this)
        Engine.start(this)
        AppUpdate.schedule(this)
    }
}
