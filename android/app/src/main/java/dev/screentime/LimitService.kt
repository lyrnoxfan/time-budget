package dev.screentime

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import dev.screentime.core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

/** Only receives package identifiers. It cannot read window trees or input. */
class LimitService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var foreground: String? = null
    private var loop: Job? = null
    private var panel: ScrollView? = null
    private var text: TextView? = null
    private val win by lazy { getSystemService(WindowManager::class.java) }
    override fun onServiceConnected() {
        super.onServiceConnected()
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                try { evaluate() } catch (e: CancellationException) { throw e } catch (_: Exception) { clearPanel() }
                delay(3_000)
            }
        }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && (pkg != packageName || event.className?.toString()?.endsWith("MainActivity") == true)) {
            foreground = pkg
            // Keep the operating system and the user's controls immediately reachable.
            if (exempt(pkg)) clearPanel()
        }
    }
    private fun exempt(pkg: String): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(packageManager)?.packageName
        val dial = getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        val info = runCatching { packageManager.getApplicationInfo(pkg,0) }.getOrNull()
        val emergency = pkg.contains("emergency",ignoreCase=true) || pkg == "com.android.phone" || pkg == "com.android.server.telecom"
        val system = info == null || info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
        return pkg == packageName || pkg == home || pkg == dial || pkg == "android" || emergency || system
    }
    private suspend fun evaluate() {
        val pkg = foreground ?: return clearPanel()
        val app = application as TimeApp
        val local = controlPrefs(this)
        val now = ZonedDateTime.now()
        if (!local.getBoolean("enabled",false) || !getSystemService(PowerManager::class.java).isInteractive ||
            !app.usage.permitted() || exempt(pkg) || local.getLong("pause",0) > now.toInstant().toEpochMilli()) return clearPanel()
        val policy = effectivePolicy(this)
        if (policy.rules.isEmpty() && policy.stopUntil == null) return clearPanel()
        // A transient event-query failure must not clear an already reached limit or a schedule.
        // Use only persisted samples; never fill a missing interval with guessed usage.
        try { app.usage.collect() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        if (!app.usage.permitted()) return clearPanel()
        val last=now.toLocalDate()
        val first=minOf(periodStart(last,Period.WEEK),periodStart(last,Period.MONTH))
        val slices=app.usage.read(first,last)
        val overrides=readOverrides(local.getString("overrides",null)) + readOverrides(local.getString("remote_overrides",null))
        if (foreground != pkg || !local.getBoolean("enabled",false)) return clearPanel()
        val decision=PolicyEngine.decide(pkg, now, policy, overrides) { target, period ->
            val from=periodStart(last,period).toString()
            slices.asSequence().filter { it.pkg == (target ?: Usage.DEVICE) && it.day >= from }.sumOf { it.ms }
        }
        if(decision == null) clearPanel() else {
            val newPanel=panel==null
            showPanel(decision)
            if (newPanel) {
                val dao=app.db.usage()
                dao.addLimit(LimitRecord(java.util.UUID.randomUUID().toString(),now.toInstant().toEpochMilli(),pkg,decision.reason))
                dao.expireLimits(now.minusDays(30).toInstant().toEpochMilli())
            }
        }
    }
    private fun showPanel(decision: Decision) {
        val message=if (decision.reason.contains("上限")) "${decision.reason}\n已记录 ${decision.usedMs/60_000} 分钟 · 剩余 ${decision.remainingMs/60_000} 分钟" else decision.reason
        text?.let { it.text=message; return }
        fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
        val box=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER
            setPadding(dp(28),dp(48),dp(28),dp(48))
        }
        box.addView(TextView(this).apply {
            text="TIME BUDGET / 留一点空白"; textSize=12f; letterSpacing=.12f
            setTextColor(0xFF617469.toInt()); gravity=Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text="已触发使用限制"; textSize=30f; setTypeface(typeface,android.graphics.Typeface.BOLD)
            setTextColor(0xFF193A2D.toInt()); gravity=Gravity.CENTER
            setPadding(0,dp(18),0,dp(12))
        })
        val title=TextView(this).apply {
            text=message; textSize=18f; setTextColor(0xFF456550.toInt()); gravity=Gravity.CENTER
            setPadding(0,0,0,dp(24))
        }
        box.addView(title)
        fun action(label:String,primary:Boolean=false,work:()->Unit) {
            box.addView(Button(this).apply {
                text=label; textSize=16f; isAllCaps=false; minHeight=dp(52)
                setTextColor(if(primary)0xFFFFFFFF.toInt() else 0xFF245C43.toInt())
                backgroundTintList=android.content.res.ColorStateList.valueOf(if(primary)0xFF245C43.toInt() else 0xFFE3ECE3.toInt())
                setOnClickListener{work()}
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        }
        action("返回桌面",true) { clearPanel(); foreground=null; performGlobalAction(GLOBAL_ACTION_HOME) }
        action("在本机暂停限制 15 分钟") {
            controlPrefs(this@LimitService).edit().putLong("pause",System.currentTimeMillis()+900_000).apply(); clearPanel()
        }
        action("打开无障碍设置") {
            clearPanel(); foreground=null; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        box.addView(TextView(this).apply {
            text="普通模式不是系统锁机。你始终可以在本机暂停限制，或在系统设置中关闭服务。"
            textSize=13f; setTextColor(0xFF617469.toInt()); gravity=Gravity.CENTER
            setPadding(0,dp(24),0,0)
        })
        val scroll=ScrollView(this).apply {
            isFillViewport=true; setBackgroundColor(0xFFF2F5F0.toInt())
            addView(box,android.widget.FrameLayout.LayoutParams(-1,-2))
        }
        val params=WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT)
        win.addView(scroll,params); panel=scroll; text=title
    }
    private fun clearPanel() { panel?.let { runCatching { win.removeView(it) } }; panel=null; text=null }
    override fun onInterrupt() { clearPanel() }
    override fun onDestroy() { scope.cancel(); clearPanel(); super.onDestroy() }
}

fun controlPrefs(context: Context) = context.getSharedPreferences("local-controls",Context.MODE_PRIVATE)
fun readPolicy(raw: String?): Policy {
    val obj=JSONObject(raw ?: "{}")
    val rows=obj.optJSONArray("rules") ?: JSONArray()
    val rules=(0 until rows.length()).map { i -> rows.getJSONObject(i).let { r ->
        val days=r.optJSONArray("days") ?: JSONArray()
        Rule(r.getString("id"),r.optNullableString("pkg"),Period.valueOf(r.optString("period","DAY")),r.optNullableInt("limitMinutes"),
            r.optBoolean("enabled",true),(0 until days.length()).map { days.getInt(it) }.toSet(),r.optNullableInt("from"),r.optNullableInt("until"),r.optNullableString("date"))
    } }
    val allowed=obj.optJSONArray("whitelist") ?: JSONArray()
    return Policy(rules,(0 until allowed.length()).map { allowed.getString(it) }.toSet(),if(obj.isNull("stopUntil")) null else obj.getLong("stopUntil"))
}
fun readOverrides(raw:String?):List<Grant> {
    val rows=JSONArray(raw ?: "[]")
    return (0 until rows.length()).map { i -> rows.getJSONObject(i).let { r ->
        Grant(r.getString("id"),r.optNullableString("pkg"),r.getLong("expires"),r.optInt("minutes"),r.optBoolean("release"))
    } }
}
private fun JSONObject.optNullableString(key:String) = if(isNull(key)) null else getString(key)
private fun JSONObject.optNullableInt(key:String) = if(isNull(key)) null else getInt(key)

fun effectivePolicy(context:Context):Policy {
    val p=controlPrefs(context)
    val local=readPolicy(p.getString("policy",null))
    val remote=readPolicy(p.getString("remote_policy",null))
    return Policy(local.rules+remote.rules,local.whitelist+remote.whitelist,
        maxOf(local.stopUntil ?: 0, remote.stopUntil ?: 0,p.getLong("remote_stop",0)).takeIf { it > 0 })
}
