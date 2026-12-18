package com.example

import android.app.Application
import com.example.data.AccessManager

class MovieApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AccessManager.initFirebaseListener(this)
    }
}
