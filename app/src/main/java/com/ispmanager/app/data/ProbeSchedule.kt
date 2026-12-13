package com.ispmanager.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class ProbeSchedule(private val connection:RouterConn, private val session:Session) {
    companion object {
        private val lock=Mutex()
        private const val name="aramtek-health"
        private const val path="/system/scheduler"
        private const val tag="aram44-monitor"
    }
    private val api=RouterApi(connection)
    private val binding=JSONObject(requireNotNull(session.binding))
    private val id=binding.getInt("router")
    private val auth=requireNotNull(session.token)
    init { require(binding.getString("local")==connection.id) }
    suspend fun history():JSONObject = withContext(Dispatchers.IO) { ServerApi.health(auth,id,"history") }

    private suspend fun task():JSONObject? {
        val rows=JSONArray(api.call("GET","$path?.proplist=.id,name,comment,disabled,interval"))
        val matches=(0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optString("name")==name }
        require(matches.size<=1 && matches.all {AppStamp.original(it.optString("comment"))==tag}) { "Scheduler name already in use" }
        return matches.singleOrNull()
    }

    suspend fun update(target:String,stop:Boolean,allowed:()->Boolean):String = lock.withLock {
        check(connection.useHttps && !connection.certFingerprint.isNullOrEmpty()) { "Set up pinned HTTPS first" }
        val serial=api.identity().first
        check(serial==binding.getString("serial")) { "Router identity mismatch" }
        val old=task()
        val backup="health-"+UUID.randomUUID().toString().take(12)
        if(old!=null || !stop) {
            api.createBackup(backup)
            check(withTimeoutOrNull(15000L) {
                while(true) {
                    val files=api.listBackupFiles().filter { it.sizeBytes>0 }.map { it.name }
                    if("$backup.rsc" in files && "$backup.backup" in files) break
                    delay(500)
                }
                true
            }==true) { "Backup not verified" }
        }
        check(session.token==auth && allowed() && task()?.optString(".id")==old?.optString(".id")) { "Router changed. Preview again." }
        if(stop) {
            if(old!=null) api.call("DELETE","$path/"+old.getString(".id"))
            withContext(Dispatchers.IO) { ServerApi.health(auth,id,"stop") }
            check(task()==null)
        } else {
            val config=withContext(Dispatchers.IO) {
                ServerApi.health(auth,id,"start",JSONObject().put("serial",serial).put("target",target.lowercase()))
            }
            check(allowed() && session.token==auth)
            val fields=JSONObject().put("interval","1m").put("on-event",config.getString("source"))
                .put("policy","read,test").put("disabled","no")
                .put("comment",AppStamp.mark(tag,"Network Monitoring",old!=null))
            if(old==null) api.call("PUT",path,fields.put("name",name))
            else api.call("PATCH","$path/"+old.getString(".id"),fields)
            check(task()?.optString("disabled")=="false") { "Check scheduler status" }
        }
        if(old==null && stop) "" else backup
    }
}
