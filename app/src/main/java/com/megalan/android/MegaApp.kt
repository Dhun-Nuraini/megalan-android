package com.megalan.android

import android.app.Application
import android.util.Log
import java.io.File

/**
 * Last line of defence against the app closing by itself: an exception on a background thread is written to
 * crash.log instead of killing the app. (Main-thread errors are logged too, then handled as usual.)
 */
class MegaApp : Application() {
    override fun onCreate() {
        super.onCreate(); Updates.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Log.e("MegaLAN", "Uncaught on ${thread.name}", error)
            runCatching { File(filesDir, "crash.log").appendText("${System.currentTimeMillis()} ${thread.name}\n${Log.getStackTraceString(error)}\n") }
            if (thread.name == "main") {
                // Shown on the next start so the cause can be copied and reported instead of the app just vanishing.
                runCatching { getSharedPreferences("crash", MODE_PRIVATE).edit().putString("pending", Log.getStackTraceString(error).take(6000)).commit() }
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
