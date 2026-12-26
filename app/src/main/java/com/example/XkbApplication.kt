package com.example

import android.app.Application
import com.example.data.repository.SettingsRepository
import com.example.xkb.audio.AudioCompatibilityEngine

class XkbApplication : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    val audioCompatibilityEngine: AudioCompatibilityEngine by lazy {
        AudioCompatibilityEngine(this)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
    }

    companion object {
        lateinit var instance: XkbApplication
            private set
    }
}
