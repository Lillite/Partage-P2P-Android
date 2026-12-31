package fr.lillite.partage

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.io.File

/** Opens the app again once its process has ended; runs in a process of its own, where nothing of the app starts. */
class RestartActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var tries = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        waitForTheEnd(intent.getIntExtra(PID, 0))
    }

    private fun waitForTheEnd(pid: Int) {
        if (pid > 0 && File("/proc/$pid").exists() && tries++ < TRIES) {
            main.postDelayed({ waitForTheEnd(pid) }, STEP_MS)
            return
        }
        packageManager.getLaunchIntentForPackage(packageName)?.component?.let { startActivity(Intent.makeRestartActivityTask(it)) }
        finish()
        Runtime.getRuntime().exit(0)
    }

    companion object {
        const val PROCESS = ":relance"
        private const val PID = "pid"
        private const val STEP_MS = 100L
        private const val TRIES = 80

        fun intent(context: Context): Intent = Intent(context, RestartActivity::class.java).putExtra(PID, Process.myPid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
