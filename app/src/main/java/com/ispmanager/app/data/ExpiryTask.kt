package com.ispmanager.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object ExpiryTask {
    private const val path = "/system/scheduler"
    private val lock = Mutex()
    fun name(id:String,user:String) = "aram-exp-" + UUID.nameUUIDFromBytes("$id:$user".toByteArray())
    fun source(id:String,user:String):String {
        require(id.matches(Regex("[*][0-9a-fA-F]+")) && user.matches(Regex("[A-Za-z0-9_@.+-]{1,64}"))) { "Unsupported subscriber name" }
        val task = name(id,user)
        return """
            :local account [/ppp secret find where name="$user"]
            :if ([:len ${'$'}account] != 1) do={ :error "Subscriber missing" }
            :if ([:tostr [:pick ${'$'}account 0]] != "$id") do={ :error "Subscriber changed" }
            :local job [/system scheduler find where name="$task"]
            :if ([/ppp secret get ${'$'}account disabled] = false) do={
              /ppp secret set ${'$'}account disabled=yes
              /system scheduler set ${'$'}job comment="$task-fired | ARAM-TEK | Modified by App | Subscription Expiry | ${LocalDate.now()}"
              :foreach link in=[/ppp active find where name="$user"] do={ /ppp active remove ${'$'}link }
            }
            /system scheduler disable ${'$'}job
        """.trimIndent()
    }

    suspend fun inspect(api: RouterApi):Map<String,String> {
        val raw = JSONArray(api.call("GET","$path?.proplist=name,comment"))
        return (0 until raw.length()).map { raw.getJSONObject(it) }.filter { it.optString("name").startsWith("aram-exp-") }
            .associate { it.getString("name") to AppStamp.original(it.optString("comment")) }
    }

    suspend fun change(api:RouterApi,session:Session,conn:RouterConn,s:Subscriber,end:LocalDate?,expected:String?,allowed:()->Boolean) = lock.withLock {
        require(conn.useHttps && !conn.certFingerprint.isNullOrBlank())
        val binding = JSONObject(requireNotNull(session.binding))
        val identity = api.identity()
        check(binding.getString("local")==conn.id && identity.first==binding.getString("serial")) { "Router identity mismatch" }
        val task = name(s.id,s.username)
        val raw = JSONArray(api.call("GET","$path?.proplist=.id,name,comment"))
        val matches = (0 until raw.length()).map { raw.getJSONObject(it) }.filter { it.optString("name")==task }
        val old = matches.singleOrNull()
        val tag = old?.let { AppStamp.original(it.optString("comment")) }
        check(matches.size<=1 && tag==expected && (tag==null || tag=="$task-fired" ||
            tag.startsWith("$task-") && runCatching { LocalDate.parse(tag.removePrefix("$task-")) }.isSuccess)) { "Refresh before saving again" }
        val disabled = api.billingState(s.id,s.username)
        val fields = end?.let {
            val clock = JSONObject(api.call("GET","/system/clock"))
            check(clock.getString("date")==LocalDate.now().toString() && it >= LocalDate.now()) { "Check router date and subscription" }
            JSONObject().put("start-date",it.plusDays(1).toString()).put("start-time","00:00:05")
                .put("interval","1d").put("policy","read,write,test")
                .put("on-event",source(s.id,s.username)).put("disabled","no")
                .put("comment",AppStamp.mark("$task-$it","Subscription Expiry",old!=null))
        }
        check(allowed())
        check(api.billingState(s.id,s.username)==disabled)
        check(inspect(api)[task]==tag) { "Refresh before saving again" }
        if (old==null) api.call("PUT",path,requireNotNull(fields).put("name",task))
        else if (fields==null) api.call("DELETE","$path/"+old.getString(".id"))
        else api.call("PATCH","$path/"+old.getString(".id"),fields)
        check(inspect(api)[task]==end?.let { "$task-$it" }) { "Check scheduler status" }
        if (end!=null) {
            val detail=JSONArray(api.call("GET","$path?name=$task&.proplist=start-date,disabled,name"))
            check(detail.length()==1 && detail.getJSONObject(0).getString("name")==task &&
                detail.getJSONObject(0).getString("start-date")==end.plusDays(1).toString() &&
                detail.getJSONObject(0).optString("disabled")=="false") { "Check scheduler status" }
        }
        if (end!=null && tag=="$task-fired" && disabled && allowed() && api.billingState(s.id,s.username))
            api.patchSecret(s.id,mapOf("disabled" to "false"))
    }
}
