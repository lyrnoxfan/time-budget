package dev.screentime

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import kotlinx.coroutines.runBlocking

// Copied into a dedicated CI-only debug APK; never shipped with the app.
class RestSyncProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) {
        args = arguments ?: Bundle()
        super.onCreate(arguments)
        start()
    }
    override fun onStart() {
        val report = Bundle()
        val ok = runCatching {
            val app = targetContext.applicationContext as TimeApp
            val p = controlPrefs(app)
            val sync = DeviceSync(app)
            when (args.getString("phase")) {
                "pair" -> runBlocking {
                    check(p.edit().remove("policy").putBoolean("enabled", true).commit())
                    sync.pair("https://127.0.0.1:9443", checkNotNull(args.getString("code")), "Android 35 REST emulator")
                    check(sync.paired())
                }
                "sync" -> runBlocking { check(sync.sync()) { "sync returned false" } }
                else -> error("Unknown test phase")
            }
            report.putString("policyVersion", p.getInt("remote_version", 0).toString())
            report.putString("localStop", (p.getLong("remote_stop", 0) > System.currentTimeMillis()).toString())
        }
        val failure = ok.exceptionOrNull()
        // Never print a payload, pairing code, bearer, or exception containing HTTP details.
        report.putString("probe", if (failure == null) "ok" else failure.javaClass.simpleName)
        finish(if (failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }
}
