package com.example

import android.app.Application
import com.example.server.ServerRuntimeManager

class LocalHostApplication : Application() {
    lateinit var runtimeManager: ServerRuntimeManager
        private set

    override fun onCreate() {
        super.onCreate()
        runtimeManager = ServerRuntimeManager(this)
    }
}
