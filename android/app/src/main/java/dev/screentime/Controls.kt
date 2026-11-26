package dev.screentime

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Controls(app:TimeApp, version:Int, selectedPackage:String?, ruleLaunch:Int, appNames:Map<String,String>) {
    val activity=LocalContext.current
    val prefs=remember{controlPrefs(app)}
    var stamp by remember{mutableIntStateOf(0)}
    val sync=remember{DeviceSync(app)}
    val scope=rememberCoroutineScope()
    var msg by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var showSettings by remember(ruleLaunch){mutableStateOf(selectedPackage != null)}
    var showPair by remember{mutableStateOf(false)}
    var confirmLocalDisconnect by remember{mutableStateOf(false)}
    var hasPermissions by remember(version){mutableStateOf(accessibilityActive(app))}
    val cfg=remember(stamp){JSONObject(prefs.getString("policy","{}")?:"{}")}
    fun saveConfig():Boolean { val ok=prefs.edit().putString("policy",cfg.toString()).commit(); stamp++; if(!ok)msg="保存失败"; return ok }
    fun run(task:suspend ()->Unit){scope.launch{busy=true;msg="";try{task();stamp++}catch(e:CancellationException){throw e}catch(e:Exception){msg=if(e is IllegalArgumentException)e.message?:"请检查输入" else "操作没有完成，请检查连接或绑定码"}finally{busy=false}}}
    DisposableEffect(Unit){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if(key in setOf("sync_status","pause","remote_stop","remote_version"))stamp++ }
        prefs.registerOnSharedPreferenceChangeListener(listener);onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
    Card(shape=RoundedCornerShape(16.dp), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("限制与同步", style=MaterialTheme.typography.titleMedium)
            Text("本机规则离线生效；网页指令需联网同步。", style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                TextButton(onClick={showSettings=!showSettings}){Text(if(showSettings)"收起本机限制" else "本机限制")}
                TextButton(onClick={showPair=!showPair}){Text(if(showPair)"收起网页绑定" else "网页绑定")}
            }
            if(msg.isNotEmpty()) Text(msg, color=MaterialTheme.colorScheme.primary)
        }
    }
    if(showSettings) Card(shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("本机限制",style=MaterialTheme.typography.titleMedium)
        Text("只在你主动启用后依据前台应用包名执行，不读取内容或键盘。普通模式不是系统锁机；电话、系统设置、桌面及识别到的系统应用不阻止。")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            var enabled by remember(stamp){mutableStateOf(prefs.getBoolean("enabled",false))}
            Switch(enabled,{ value -> if(prefs.edit().putBoolean("enabled",value).commit()){enabled=value;stamp++}else msg="保存失败"})
            Text(if(enabled)"已允许本机限制" else "未启用本机限制")
        }
        TextButton(onClick={activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}){Text(if(hasPermissions)"查看无障碍权限" else "打开设置，手动开启无障碍")}
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={prefs.edit().putLong("pause",System.currentTimeMillis()+15*60_000).apply();msg="本机限制暂停 15 分钟"}){Text("暂停 15 分钟")}
            TextButton(onClick={prefs.edit().remove("pause").apply();msg="已恢复规则"}){Text("恢复规则")}
        }
        val rules=cfg.optJSONArray("rules")?:JSONArray()
        for(i in 0 until rules.length()) {
            val r=rules.getJSONObject(i)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Text("${if(r.isNull("pkg")) "整个设备" else r.getString("pkg")} · ${mapOf("DAY" to "每日","WEEK" to "每周","MONTH" to "每月")[r.getString("period")]} · ${r.optInt("limitMinutes").takeIf{it>0}?.let{"$it 分钟"}?:"定时"}",Modifier.weight(1f))
                TextButton(onClick={rules.remove(i);cfg.put("rules",rules);saveConfig()}){Text("删除")}
            }
        }
        var pkg by remember(ruleLaunch){mutableStateOf(selectedPackage.orEmpty())};var mins by remember{mutableStateOf("")};var period by remember{mutableStateOf("DAY")}
        var from by remember{mutableStateOf("")};var until by remember{mutableStateOf("")}
        val packagePattern=Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        OutlinedTextField(pkg,{pkg=it},label={Text("应用包名（留空为整个设备）")},singleLine=true,modifier=Modifier.fillMaxWidth())
        appNames[pkg.trim()]?.let { Text(it, style=MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("DAY" to "日","WEEK" to "周","MONTH" to "月").forEach{(v,l)->FilterChip(v==period,{period=v},{Text(l)})}}
        OutlinedTextField(mins,{mins=it},label={Text("上限分钟数（仅定时可留空）")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true,modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(from,{from=it},label={Text("开始 HH:mm")},singleLine=true,modifier=Modifier.weight(1f))
            OutlinedTextField(until,{until=it},label={Text("结束 HH:mm")},singleLine=true,modifier=Modifier.weight(1f))
        }
        TextButton(onClick={
            val n=mins.toIntOrNull();fun hhmm(s:String)=runCatching { java.time.LocalTime.parse(s).let { it.hour*60+it.minute } }.getOrNull()
            val a=hhmm(from);val b=hhmm(until)
            if((pkg.isNotBlank()&&!packagePattern.matches(pkg.trim()))||(mins.isNotBlank()&&(n==null||n !in 1..44640))||
                ((from.isNotBlank()||until.isNotBlank())&&(a==null||b==null||a==b))||(n==null&&a==null)||rules.length()>=256)msg="请检查包名、分钟数和时段"
            else{
                val r=JSONObject().put("id",UUID.randomUUID().toString()).put("pkg",pkg.trim().ifBlank{null}?:JSONObject.NULL).put("period",period)
                    .put("limitMinutes",n?:JSONObject.NULL).put("enabled",true)
                if(a!=null&&b!=null)r.put("from",a).put("until",b)
                rules.put(r);cfg.put("rules",rules);if(saveConfig()){pkg="";mins="";from="";until="";msg="已添加本机规则"}
            }
        }){Text("保存本机规则")}
        Text("临时额度与解除", style=MaterialTheme.typography.titleSmall)
        Text("按上面填写的包名调整；包名留空时只增加设备额度。单个应用解除不影响设备规则。")
        fun grant(minutes:Int, release:Boolean){
            val target=pkg.trim().ifBlank{null}
            if ((release && target==null)||(target!=null&&!packagePattern.matches(target))) {
                msg="请填写有效的应用包名";return
            }
            val now=System.currentTimeMillis()
            val current=JSONArray(prefs.getString("overrides","[]"))
            val next=JSONArray()
            for(i in 0 until current.length()) {
                val row=current.getJSONObject(i)
                if(row.getLong("expires")>now && !(row.optNullableStringForGrant()==target && row.optBoolean("release")==release)) next.put(row)
            }
            val duration=if(release)30 else minutes
            next.put(JSONObject().put("id",UUID.randomUUID().toString()).put("pkg",target?:JSONObject.NULL)
                .put("expires",now+duration*60_000L).put("minutes",minutes).put("release",release))
            msg=if(prefs.edit().putString("overrides",next.toString()).commit()) {
                if(release)"已临时解除单应用规则 30 分钟" else "已增加 $minutes 分钟额度，有效期 $duration 分钟"
            } else "保存失败"
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)){
            listOf(15,30,60).forEach { n -> TextButton(onClick={grant(n,false)}){Text("增加 $n 分钟")} }
        }
        TextButton(onClick={grant(0,true)},enabled=pkg.isNotBlank()){Text("解除该应用规则 30 分钟")}
        var whitelist by remember(stamp){mutableStateOf(cfg.optJSONArray("whitelist")?.let{a->(0 until a.length()).joinToString(" "){a.getString(it)}}?:"")}
        OutlinedTextField(whitelist,{whitelist=it},label={Text("白名单包名，以空格分隔")},modifier=Modifier.fillMaxWidth())
        TextButton(onClick={val items=whitelist.trim().split(Regex("[ ,]+" )).filter{it.isNotEmpty()};if(items.size>200||items.any{!packagePattern.matches(it)})msg="请检查白名单包名" else{cfg.put("whitelist",JSONArray(items));if(saveConfig())msg="已保存白名单"}}){Text("保存白名单")}
        if(msg.isNotEmpty())Text(msg, color=MaterialTheme.colorScheme.primary)
        }
    }
    if(showPair) Card(shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("网页绑定",style=MaterialTheme.typography.titleMedium)
        Text("绑定后，所选服务器会收到应用名称、包名、最多近 90 天的已有用量、权限状态与近期限制记录，并可向本机发送规则和限制指令。不会上传应用内容。仅在你授权的设备和信任的服务器上使用。")
        val bound=remember(stamp){sync.paired()}
        if(bound){
            val status=remember(stamp){prefs.getString("sync_status","等待同步")?:"等待同步"}
            Text(status)
            Button(onClick={run{val done=sync.sync();msg=if(done)"当前同步检查已完成" else "同步没有完成，本机规则继续有效"}},enabled=!busy){Text("立即同步")}
            TextButton(onClick={run{sync.detach();msg="已请求解除服务器绑定"}},enabled=!busy){Text("解除绑定")}
            TextButton(onClick={confirmLocalDisconnect=true},enabled=!busy){Text("断线时仅断开本机")}
        }else{
            var url by remember{mutableStateOf("")};var code by remember{mutableStateOf("")};var name by remember{mutableStateOf("")};var consent by remember{mutableStateOf(false)}
            OutlinedTextField(url,{url=it},label={Text("服务器 HTTPS 地址")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(name,{name=it},label={Text("本机名称")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(code,{code=it},label={Text("网页一次性绑定码")},singleLine=true,modifier=Modifier.fillMaxWidth())
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){Checkbox(consent,{consent=it});Text("我同意上传上述用量数据并接收策略。")}
            Button(onClick={run{sync.pair(url,code.trim(),name.trim());code="";msg="绑定成功，等待同步"}},enabled=!busy&&consent){Text("同意并绑定")}
        }
        if(msg.isNotEmpty())Text(msg, color=MaterialTheme.colorScheme.primary)
        }
    }
    }
    if(confirmLocalDisconnect)AlertDialog(onDismissRequest={confirmLocalDisconnect=false},title={Text("只断开本机？")},text={Text("会立即删除本机保存的远程规则与令牌。旧设备在服务器上仍需解绑；本机规则仍有效。")},confirmButton={TextButton(onClick={confirmLocalDisconnect=false;run{sync.disconnectLocal()}}){Text("断开本机")}},dismissButton={TextButton(onClick={confirmLocalDisconnect=false}){Text("取消")}})
}

private fun JSONObject.optNullableStringForGrant():String? = if (isNull("pkg")) null else getString("pkg")
