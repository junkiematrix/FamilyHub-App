package com.familyhub.app

import android.app.Application
import android.util.Log
import com.familyhub.app.data.remote.RemoteLogger
import com.familyhub.app.util.NotificationHelper
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class FamilyHubApp : Application() {

    override fun onCreate() {
        super.onCreate()
        RemoteLogger.init(this)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val stack = Log.getStackTraceString(throwable)
            Log.e("FamilyHubCrash", "FATAL CRASH in thread ${thread.name}: $stack")
            try {
                RemoteLogger.logCrash(throwable)
                Thread.sleep(700)
            } catch (ignored: Throwable) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        NotificationHelper.createChannels(this)
    }
}
