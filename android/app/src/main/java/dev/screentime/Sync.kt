package dev.screentime

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.accessibility.AccessibilityManager
import androidx.work.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dev.screentime.core.Usage
import dev.screentime.core.CommandClock
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val lock = Mutex()
private val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).build()
private val media="application/json; charset=utf-8".toMediaType()
private class ApiFailure(val code:Int):Exception("服务器返回 $code")
private fun request(base:String,path:String,verb:String="GET",body:JSONObject?=null,token:String?=null):String {
    val builder=Request.Builder().url("$base/api/v1/$path").method(verb,body?.toString()?.toRequestBody(media))
    if(token!=null) builder.header("Authorization","Bearer $token")
    return http.newCall(builder.build()).execute().use { response ->
        if(!response.isSuccessful) throw ApiFailure(response.code)
        response.body?.string() ?: error("服务器响应为空")
    }
}
fun accessibilityActive(context:Context):Boolean = context.getSystemService(AccessibilityManager::class.java)
    .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
    .any { it.resolveInfo?.serviceInfo?.packageName==context.packageName && it.resolveInfo?.serviceInfo?.name==LimitService::class.java.name }
private object DeviceSecret {
    private const val ALIAS="time-budget-pairing"
    private fun key(): SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        val g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }
    fun encrypt(value:String):String {
        val c=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key()) }
        return Base64.encodeToString(c.iv+c.doFinal(value.encodeToByteArray()),Base64.NO_WRAP)
    }
    fun decrypt(value:String):String {
        val a=Base64.decode(value,Base64.NO_WRAP)
        val c=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,a.copyOfRange(0,12))) }
        return c.doFinal(a.copyOfRange(12,a.size)).decodeToString()
    }
}
class DeviceSync(private val app:TimeApp) {
    private val p=controlPrefs(app)
    fun paired()=p.contains("remote_id")
    suspend fun pair(raw:String,code:String,name:String) = withContext(Dispatchers.IO) { lock.withLock {
        if(paired()) error("请先解除当前本机绑定")
        val url=runCatching { raw.trim().toHttpUrl() }.getOrNull()
        require(url!=null&&url.isHttps&&url.encodedPath=="/"&&url.username.isEmpty()&&url.password.isEmpty()&&url.query==null&&url.fragment==null) { "请输入服务器 HTTPS 根地址" }
        require(code.matches(Regex("[A-Za-z0-9_-]{16}"))&&name.length in 1..80) { "请检查绑定码和设备名" }
        val base=url.toString().removeSuffix("/")
        val r=JSONObject(request(base,"devices/pair","POST",JSONObject().put("code",code).put("name",name)
            .put("model",Build.MODEL.take(100)).put("android",Build.VERSION.RELEASE.take(30))))
        check(p.edit().putString("remote_base",base).putString("remote_id",r.getString("id"))
            .putString("remote_secret",DeviceSecret.encrypt(r.getString("token"))).putString("sync_status","已绑定，等待同步").commit())
        enableFirebase(app); startSync(app); scheduleNow(app)
    } }
    suspend fun detach() = withContext(Dispatchers.IO) { lock.withLock {
        if(!paired())return@withLock
        val base=p.getString("remote_base",null) ?: error("缺少服务器地址")
        val token=DeviceSecret.decrypt(p.getString("remote_secret",null) ?: error("缺少绑定凭证"))
        val id=p.getString("remote_id",null) ?: error("缺少设备标识")
        try { request(base,"devices/$id/detach","POST",JSONObject(),token) } catch(e:ApiFailure) { if(e.code !in listOf(401,404))throw e }
        clearRemote("已解绑")
    } }
    suspend fun disconnectLocal() = withContext(Dispatchers.IO) { lock.withLock { clearRemote("仅本机已断开；请在网页撤销旧设备凭证") } }
    private fun clearRemote(message:String) {
        val edit=p.edit();p.all.keys.filter{it.startsWith("remote_")||it.startsWith("cmd_")}.forEach{edit.remove(it)}
        check(edit.putString("sync_status",message).commit())
    }
    suspend fun sync():Boolean = withContext(Dispatchers.IO) { lock.withLock {
        val base=p.getString("remote_base",null) ?: return@withLock true
        val id=p.getString("remote_id",null) ?: return@withLock true
        try {
            val token=DeviceSecret.decrypt(p.getString("remote_secret",null) ?: error("缺少令牌"))
            fun get(s:String)=request(base,"devices/$id/$s",token=token)
            fun post(s:String,b:JSONObject)=JSONObject(request(base,"devices/$id/$s","POST",b,token))
            fun updatePolicy(){
                val q=JSONObject(get("policy"));val v=q.getInt("version");val raw=q.getJSONObject("policy").toString()
                if(v>p.getInt("remote_version",0)) { readPolicy(raw);check(p.edit().putInt("remote_version",v).putString("remote_policy",raw).commit()) }
            }
            suspend fun heartbeat():JSONObject {
                val push=if(FirebaseApp.getApps(app).isNotEmpty()) runCatching { withTimeout(4000) { firebaseToken() } }.getOrNull() else null
                return post("heartbeat",JSONObject().put("applied",p.getInt("remote_version",0)).put("usageAccess",app.usage.permitted())
                    .put("accessibility",accessibilityActive(app)).put("push",push?:JSONObject.NULL)
                    .put("zone",java.time.ZoneId.systemDefault().id).put("restriction",when {
                        !p.getBoolean("enabled",false)||!accessibilityActive(app)||!app.usage.permitted()->"disabled"
                        p.getLong("pause",0)>System.currentTimeMillis()->"paused"
                        effectivePolicy(app).stopUntil?.let{it>System.currentTimeMillis()}==true->"stopped"
                        else->"rules_ready"
                    }))
            }
            updatePolicy()
            val elapsed=SystemClock.elapsedRealtime()
            val serverNow=heartbeat().getLong("serverNow")
            val clock=CommandClock(serverNow,elapsed)
            val commands=JSONArray(get("commands"))
            val floor=serverNow-172800000
            val swept=p.edit();p.all.filter { (k,v)-> k.startsWith("cmd_")&&v is String&&runCatching{JSONObject(v).getLong("at")<floor}.getOrDefault(false) }.keys.forEach{swept.remove(it)};swept.apply()
            for(i in 0 until commands.length()) {
                val cmd=commands.getJSONObject(i);val cid=cmd.getString("id");val expiry=cmd.getLong("expires");
                if(clock.expired(expiry,SystemClock.elapsedRealtime()))continue
                fun ack(status:String,result:String?=null) {
                    request(base,"commands/$cid/ack","POST",JSONObject().put("status",status).apply { if(result!=null)put("result",result) },token)
                }
                if(cmd.getString("status")=="pending") {
                    try { ack("delivered") } catch(e:ApiFailure) { if(e.code==409)continue else throw e }
                }
                val key="cmd_$cid"
                var known=p.getString(key,null)?.let(::JSONObject)
                if(known==null){
                    val monotonic=SystemClock.elapsedRealtime()
                    if(clock.expired(expiry,monotonic))continue
                    val serverEstimate=clock.estimate(monotonic)
                    val edit=p.edit(); val timestamp=System.currentTimeMillis();val args=cmd.getJSONObject("args")
                    var completed=true
                    fun addGrant(minutes:Int,pkg:String?,release:Boolean,lifespan:Long){
                        val arr=JSONArray(p.getString("remote_overrides","[]"));val next=JSONArray()
                        for(j in 0 until arr.length()){val v=arr.getJSONObject(j);if(v.getLong("expires")>timestamp)next.put(v)}
                        next.put(JSONObject().put("id",cid).put("pkg",pkg?:JSONObject.NULL).put("expires",timestamp+lifespan).put("minutes",minutes).put("release",release));edit.putString("remote_overrides",next.toString())
                    }
                    val live=p.getBoolean("enabled",false)&&accessibilityActive(app)&&app.usage.permitted()
                    val result=when(cmd.getString("kind")) {
                        "stop"->if(live){edit.putLong("remote_stop",timestamp+3600000);"已保存一小时暂停规则；只限制可管理应用，不是系统锁屏"}else{completed=false;"本机未开启限制或权限缺失"}
                        "resume"->{edit.remove("remote_stop");"已解除指令暂停；已同步或本机设置的规则仍有效"}
                        "extend"->if(live){val n=args.getInt("minutes");addGrant(n,null,false,n*60000L);"设备额度增加 $n 分钟，授权有效期 $n 分钟"}else{completed=false;"本机未开启限制或权限缺失"}
                        "release_app"->if(live){addGrant(0,args.getString("pkg"),true,1800000);"已解除该应用的单独规则 30 分钟；设备级规则仍有效"}else{completed=false;"本机未开启限制或权限缺失"}
                        "sync"->"已载入策略 v${p.getInt("remote_version",0)}"
                        else->{completed=false;"不支持的指令"}
                    }
                    known=JSONObject().put("at",serverEstimate).put("status",if(completed)"executed" else "failed").put("result",result)
                    check(edit.putString(key,known.toString()).commit())
                } else {
                    // A failed SharedPreferences commit may still update process-local memory.
                    // Force a new disk write before acknowledging that an existing effect survived.
                    check(p.edit().putString("cmd_durable_checkpoint",java.util.UUID.randomUUID().toString()).commit())
                }
                try{ack(known.getString("status"),known.getString("result"))}catch(e:ApiFailure){if(e.code!=409)throw e}
            }
            if(commands.length()>0) heartbeat()
            if(app.usage.permitted()) {
                app.usage.collect()
                val now=LocalDate.now();val revision=maxOf(System.currentTimeMillis(),p.getLong("remote_revision",0)+1)
                check(p.edit().putLong("remote_revision",revision).commit())
                val dao=app.db.usage()
                dao.expireLimits(System.currentTimeMillis()-30*86400000L)
                repeat(4) {
                    val records=dao.pendingLimits()
                    if(records.isNotEmpty()) {
                        val events=JSONArray(records.map { row -> JSONObject().put("id",row.id).put("at",row.at).put("pkg",row.pkg).put("reason",row.reason) })
                        post("enforcements",JSONObject().put("events",events));dao.deleteLimits(records.map{it.id})
                    }
                }
                val launcher=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val labels=app.packageManager.queryIntentActivities(launcher,0).associate{ it.activityInfo.packageName to it.loadLabel(app.packageManager).toString().take(160) }
                labels.entries.toList().chunked(250).ifEmpty { listOf(emptyList()) }.forEachIndexed { index,batch -> post("apps",JSONObject().put("replace",index==0).put("apps",JSONArray(batch.map { (pkg,label) -> JSONObject().put("pkg",pkg).put("label",label) }))) }
                val synced=p.getString("remote_usage_day",null)?.let {runCatching{LocalDate.parse(it)}.getOrNull()}
                val retained=dao.oldestDay()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val first= minOf(retained ?: synced ?: now.minusDays(89), now.minusDays(2))
                val rows=app.usage.read(first,now).groupBy{it.day}
                for(chunk in rows.entries.chunked(7)) {
                    val a=JSONArray()
                    chunk.forEach { (day,rows) ->
                        val hours=LongArray(24);rows.filter{it.pkg==Usage.DEVICE}.forEach{hours[it.hour]+=it.ms}
                        val screen=rows.filter{it.pkg==Usage.SCREEN}
                        val apps=JSONArray();rows.filter{!it.pkg.startsWith('@')}.groupBy{it.pkg}.values.sortedByDescending{it.sumOf{r->r.ms}}.take(180).forEach { group ->
                            val pkg=group.first().pkg; apps.put(JSONObject().put("pkg",pkg).put("label",labels[pkg]?.ifBlank{pkg}?:pkg).put("ms",group.sumOf{it.ms}).put("entries",group.sumOf{it.entries}))
                        }
                        a.put(JSONObject().put("day",day).put("deviceMs",hours.sum()).put("screenMs",if(screen.isEmpty())JSONObject.NULL else screen.sumOf{it.ms})
                            .put("coverageMs",rows.filter{it.pkg==Usage.COVERAGE}.sumOf{it.ms}).put("hours",JSONArray(hours.toList())).put("apps",apps))
                    }
                    post("usage",JSONObject().put("revision",revision).put("snapshots",a))
                }
                p.edit().putString("remote_usage_day",now.toString()).apply()
            }
            p.edit().putString("sync_status","已同步").putLong("remote_seen",System.currentTimeMillis()).apply();true
        } catch(e:CancellationException){throw e}
          catch(e:ApiFailure){
              if(e.code in listOf(401,404)) {
                  // Only a device heartbeat/auth failure justifies removing the pairing.
                  val verification=runCatching { request(base,"devices/$id/policy",token=DeviceSecret.decrypt(p.getString("remote_secret",null)?:"")) }.exceptionOrNull()
                  if(verification is ApiFailure&&verification.code in listOf(401,404)){clearRemote("服务器已撤销绑定");return@withLock true}
              }
              p.edit().putString("sync_status","同步失败（HTTP ${e.code}），本机规则仍可用").apply();false
          } catch(_:Exception){p.edit().putString("sync_status","同步未完成，本机规则仍可用").apply();false}
    } }
}
private suspend fun firebaseToken():String = FirebaseMessaging.getInstance().token.await()
private val network=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
fun scheduleNow(context:Context) = WorkManager.getInstance(context).enqueueUniqueWork("time-sync-now",ExistingWorkPolicy.KEEP,
    OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build())
fun startSync(context:Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork("time-sync-periodic",ExistingPeriodicWorkPolicy.KEEP,
    PeriodicWorkRequestBuilder<SyncWorker>(15,TimeUnit.MINUTES).setConstraints(network).build())
class SyncWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p) {
    override suspend fun doWork()=if(DeviceSync(applicationContext as TimeApp).sync())Result.success() else Result.retry()
}
class WakeService: FirebaseMessagingService() {
    override fun onMessageReceived(message:RemoteMessage) { if(message.data["type"]=="sync"&&DeviceSync(application as TimeApp).paired())scheduleNow(this) }
    override fun onNewToken(token:String) { if(DeviceSync(application as TimeApp).paired())scheduleNow(this) }
}
fun enableFirebase(context:Context){
    val id=context.getString(R.string.firebase_app_id);val api=context.getString(R.string.firebase_api_key)
    val project=context.getString(R.string.firebase_project_id);val sender=context.getString(R.string.firebase_sender_id)
    if(listOf(id,api,project,sender).all{it.isNotBlank()}&&FirebaseApp.getApps(context).isEmpty())
        FirebaseApp.initializeApp(context,FirebaseOptions.Builder().setApplicationId(id).setApiKey(api).setProjectId(project).setGcmSenderId(sender).build())
}
