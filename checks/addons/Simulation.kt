package com.ispmanager.app.data

import kotlinx.coroutines.runBlocking
import org.json.*

// Standalone test double. Compile with the three add-on sources, SetupRules and AppStamp.
class RouterException(message:String):Exception(message)
fun tr(s:String)=s
data class FileInfo(val name:String,val sizeBytes:Long=12)
class RouterApi {
    val store=mutableMapOf<String,MutableList<JSONObject>>()
    var serial=0
    var failAt=0
    var backups=0
    var prefix=""
    var dns=true
    fun createBackup(name:String) { prefix=name; backups++ }
    fun listBackupFiles()=listOf(FileInfo("$prefix.rsc"),FileInfo("$prefix.backup"))
    fun call(method:String,url:String,body:JSONObject?=null):String {
        if(url=="/ip/dns") return JSONObject().put("allow-remote-requests",dns).toString()
        val path=if(method=="GET" || method=="PUT") url.substringBefore('?') else url.substringBeforeLast('/')
        val list=store.getOrPut(path){mutableListOf()}
        if(method=="GET") return JSONArray(list).toString()
        check(backups>0)
        fun row(id:String)=list.single{it.getString(".id")==id}
        when(method) {
            "PUT" -> {
                if(++serial==failAt) error("simulated write failure")
                val r=body!!.put(".id","*$serial")
                list+=r
                return r.toString()
            }
            "PATCH" -> body!!.keys().forEach { row(url.substringAfterLast('/')).put(it,body.get(it)) }
            "DELETE" -> list.remove(row(url.substringAfterLast('/')))
            "POST" -> {
                val r=row(body!!.getString("numbers"))
                list.remove(r)
                list.add(list.indexOf(row(body.getString("destination"))),r)
            }
            else -> error(method)
        }
        return "{}"
    }
}

fun main()=runBlocking {
    val api=RouterApi()
    val manager=AddonManager(api)
    val base=AddonInput("192.168.2.0/24","wa.me whatsapp.net wa.me","bridge","200","50","220","55")
    val queue=JSONObject().put(".id","*old").put("name","private")
    api.store[AddonRules.QUEUE]= mutableListOf(queue)
    api.store["/ip/hotspot"]=mutableListOf(JSONObject().put(".id","*hs").put("interface","bridge"))
    suspend fun apply(k:Addon,input:AddonInput=base) {
        manager.apply(manager.plan(manager.inventory(),k,input),input){true}
    }
    val w=Addon.WHATSAPP
    check(AddonRules.rules(w,base).single { it.path==AddonRules.QUEUE }.fields["max-limit"]=="55000000/220000000")
    for(invalid in listOf(base.copy(down="200"),base.copy(up="49"),base.copy(domains="bad;domain"),base.copy(subnet="0.0.0.0/0"),base.copy(subnet="10.0.0.1/16")))
        check(runCatching{apply(w,invalid)}.isFailure)
    api.dns=false
    check(runCatching{apply(w)}.isFailure)
    api.dns=true
    check(api.backups==0)
    api.failAt=4
    check(runCatching{apply(w)}.isFailure)
    check(manager.inventory().owned(w).isEmpty())
    check(api.store[AddonRules.QUEUE]!!.single()===queue)
    for(k in Addon.entries.filterNot {it==Addon.ORDER}) {
        apply(k)
        check(manager.inventory().owned(k).isNotEmpty())
        if(k==Addon.TEST) check(runCatching{apply(Addon.BLOCK)}.isFailure)
        apply(k)
        check(manager.inventory().owned(k).isEmpty())
    }
    val profile=JSONObject().put(".id","*prof").put("rate-limit","1M/2M").put("comment","owner").put("insert-queue-before","first")
    api.store[AddonRules.PROFILE]=mutableListOf(profile)
    check(runCatching{apply(w)}.isFailure)
    apply(Addon.ORDER)
    check(profile.getString("insert-queue-before")=="bottom")
    apply(w)
    check(runCatching{apply(Addon.ORDER)}.isFailure)
    apply(w)
    apply(Addon.ORDER)
    check(profile.getString("comment")=="owner" && profile.getString("insert-queue-before")=="first")
    val preview=manager.plan(manager.inventory(),Addon.ORDER,base)
    profile.put("comment","edited outside")
    check(runCatching { manager.apply(preview,base){true} }.isFailure)
    check(profile.getString("comment")=="edited outside")
    check(runCatching { manager.apply(preview,base){false} }.isFailure)
    println("Simulated add-on lifecycle, conflicts, permissions, rollback and profile recovery passed")
}
