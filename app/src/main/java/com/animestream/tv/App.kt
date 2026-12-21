package com.animestream.tv

import android.app.Application
import com.animestream.tv.data.WatchStore

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        WatchStore.init(this)
    }
}
