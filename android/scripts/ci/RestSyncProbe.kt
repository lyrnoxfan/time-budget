package dev.screentime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.*
import org.json.JSONObject

// CI-only receiver in a disposable trust-configured APK, never in shipped source sets.
// Unlike am instrument, a broadcast does not force-stop the accessibility process.
class RestSyncProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            val report = JSONObject()
            try {
                runBlocking {
                    val app = context.applicationContext as TimeApp
                    val p = controlPrefs(app)
                    val sync = DeviceSync(app)
                    when (intent.getStringExtra("phase")) {
                        "pair" -> {
                            check(p.edit().remove("policy").putBoolean("enabled", true).commit())
                            sync.pair("https://127.0.0.1:9443", checkNotNull(intent.getStringExtra("code")), "Android API ${android.os.Build.VERSION.SDK_INT} REST emulator")
                            check(sync.paired())
                        }
                        "sync" -> {
                            val ready = withTimeoutOrNull(15_000) {
                                while (!accessibilityActive(app)) delay(250)
                                true
                            } == true
                            report.put("accessibilityReady",ready).put("usageReady",app.usage.permitted())
                                .put("localEnabled",p.getBoolean("enabled",false))
                            check(ready && app.usage.permitted() && p.getBoolean("enabled",false))
                            check(sync.paired() && sync.sync() && sync.paired())
                        }
                        else -> error("Unknown test phase")
                    }
                    report.put("policyVersion",p.getInt("remote_version",0).toString())
                    report.put("localStop",(p.getLong("remote_stop",0)>System.currentTimeMillis()).toString())
                    report.put("probe","ok")
                }
            } catch (e: Exception) {
                // Allowlisted diagnostics only: no HTTP bodies, tokens or pairing codes.
                report.put("probe",e.javaClass.simpleName)
            } finally {
                val tmp = java.io.File(context.filesDir,"ci-result.tmp")
                tmp.writeText(report.toString())
                tmp.renameTo(java.io.File(context.filesDir,"ci-result.json"))
                pending.finish()
            }
        }.start()
    }
}
