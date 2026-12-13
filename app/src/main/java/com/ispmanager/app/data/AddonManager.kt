package com.ispmanager.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class Managed(val path:String,val id:String,val values:Map<String,String>) {
    val comment get() = values["comment"].orEmpty()
    fun owned(k:Addon):Boolean {
        val base=AppStamp.original(comment)
        if(base==comment || values["dynamic"]=="true") return false
        return if(k==Addon.ORDER) path==AddonRules.PROFILE && base.endsWith(" | ${k.tag}:first")
        else path!=AddonRules.PROFILE && base.matches(Regex("${k.tag}:[0-9a-f]{12}:[0-9]+"))
    }
}
internal data class Inventory(val rows:List<Managed>,val interfaces:List<String>,val dns:Boolean) {
    fun owned(k:Addon) = rows.filter { it.owned(k) }
}
internal data class Change(val kind:Addon,val before:List<Managed>,val add:List<Rule>,val profiles:List<Managed>) {
    val remove get()=before.isNotEmpty()
}

internal class AddonManager(private val api:RouterApi) {
    companion object { private val lock=Mutex() }
    private val paths=with(AddonRules){listOf(DNS,NAT,QUEUE,MARK,FILTER,PROFILE)}

    private suspend fun read(path:String):List<Managed> {
        val keys=when(path) {
            AddonRules.NAT -> "chain,action,in-interface,src-address,protocol,dst-port,to-ports"
            AddonRules.DNS -> "name,type,match-subdomain,address-list"
            AddonRules.QUEUE -> "name,target,packet-marks,max-limit"
            AddonRules.MARK -> "chain,action,src-address,dst-address,src-address-list,dst-address-list,new-packet-mark,out-interface,new-ttl,passthrough"
            AddonRules.FILTER -> "chain,action,src-address,dst-address-list"
            AddonRules.PROFILE -> "name,rate-limit,insert-queue-before"
            else -> "interface"
        }
        val arr=JSONArray(api.call("GET","$path?.proplist=.id,comment,disabled,dynamic,$keys"))
        return List(arr.length()) { i ->
            val o=arr.getJSONObject(i)
            Managed(path,o.getString(".id"),o.keys().asSequence().associateWith { o.optString(it) })
        }
    }

    suspend fun inventory():Inventory {
        val rows=paths.flatMap { read(it) }
        val lan=read("/ip/hotspot").filter { it.values["disabled"]!="true" }.mapNotNull { it.values["interface"] }.distinct()
        val reply=api.call("GET","/ip/dns")
        val dns=(if(reply.trimStart().startsWith("[")) JSONArray(reply).getJSONObject(0) else JSONObject(reply))
            .optString("allow-remote-requests") in setOf("yes","true")
        return Inventory(rows,lan,dns)
    }

    fun plan(inv:Inventory,k:Addon,input:AddonInput):Change {
        val before=inv.owned(k)
        if(before.isNotEmpty()) {
            if(k==Addon.ORDER) {
                check(before.all { it.values["insert-queue-before"]=="bottom" }) { "Profile changed outside the app" }
                check(Addon.entries.none { it.speed && inv.owned(it).isNotEmpty() }) { "Remove speed rules before restoring profiles" }
            }
            return Change(k,before,emptyList(),emptyList())
        }
        if(k==Addon.ORDER) {
            val profiles=inv.rows.filter { it.path==AddonRules.PROFILE && !it.values["rate-limit"].isNullOrBlank() &&
                it.values["insert-queue-before"]!="bottom" }
            check(profiles.isNotEmpty()) { "No profiles need moving" }
            check(profiles.all { it.values["insert-queue-before"]=="first" }) { "Unsupported or custom queue position" }
            return Change(k,before,emptyList(),profiles)
        }
        if(k==Addon.TETHER || k==Addon.REDIRECT) require(input.lan in inv.interfaces) { "Choose a hotspot interface" }
        if(k!=Addon.TETHER) check(inv.dns) { "Router DNS is not enabled for clients" }
        check(Addon.entries.none { k.conflicts(it) && inv.owned(it).isNotEmpty() }) { "Remove the conflicting speed test rule first" }
        if(k.speed) check(inv.rows.none { it.path==AddonRules.PROFILE && !it.values["rate-limit"].isNullOrBlank() &&
            it.values["insert-queue-before"]!="bottom" }) { "Review hotspot queue order first" }
        val rules=AddonRules.rules(k,input)
        val domains=rules.filter { it.path==AddonRules.DNS }.map { it.fields["name"] }
        check(inv.rows.none { r ->
            r.path==AddonRules.DNS && r.values["name"]?.lowercase() in domains ||
            r.values["name"]==k.tag || r.values["address-list"]==k.tag || r.values["new-packet-mark"]==k.tag
        }) { "Conflicting router rule or domain" }
        if(k==Addon.REDIRECT) check(inv.rows.none {
            it.path==AddonRules.NAT && it.values["dst-port"]=="53" && it.values["disabled"]!="true"
        }) { "Conflicting router rule or domain" }
        if(k!=Addon.TETHER && k!=Addon.REDIRECT) {
            check(inv.rows.none { it.path==AddonRules.FILTER && it.values["action"]=="fasttrack-connection" &&
                it.values["disabled"]!="true" }) { "Active FastTrack may bypass these rules" }
        }
        return Change(k,before,rules,emptyList())
    }

    private suspend fun create(path:String, body:JSONObject, onCreated:(String)->Unit) {
        val id=JSONObject(api.call("PUT",path,body)).getString(".id")
        onCreated(id)
        if(path!=AddonRules.DNS) {
            val first=read(path).firstOrNull { it.values["dynamic"]!="true" || path==AddonRules.QUEUE }
            if(first!=null && first.id!=id)
                api.call("POST","$path/move",JSONObject().put("numbers",id).put("destination",first.id))
        }
    }

    private suspend fun remove(row:Managed) {
        check(read(row.path).singleOrNull { it.id==row.id }==row) { "Router changed. Preview again." }
        api.call("DELETE","${row.path}/${row.id}")
    }

    suspend fun apply(change:Change,input:AddonInput,authorized:()->Boolean):String = lock.withLock {
        val kind=change.kind
        check(authorized()) { "Feature locked" }
        val backup="aram43-"+UUID.randomUUID().toString().take(12)
        api.createBackup(backup)
        val verified=withTimeoutOrNull(15000L) {
            while(true) {
                val files=api.listBackupFiles().filter { it.sizeBytes>0 }.map { it.name }
                if("$backup.backup" in files && "$backup.rsc" in files) break
                delay(600)
            }
            true
        }
        check(verified==true) { "Backup not verified" }
        check(plan(inventory(),kind,input)==change && authorized()) { "Router changed. Preview again." }
        val rollback=mutableListOf<suspend ()->Unit>()
        val batch=UUID.randomUUID().toString().replace("-","").take(12)
        val comments=mutableSetOf<String>()
        try {
            if(kind==Addon.ORDER) {
                for(r in change.profiles+change.before) {
                    check(authorized()) { "Feature locked" }
                    val path="${r.path}/${r.id}"
                    val comment=if(change.remove) AppStamp.original(r.comment).removeSuffix(" | ${kind.tag}:first")
                        else AppStamp.mark(r.comment+" | ${kind.tag}:first","Hotspot Queue Order",true)
                    val position=if(change.remove) "first" else "bottom"
                    api.call("PATCH",path,JSONObject().put("comment",comment).put("insert-queue-before",position))
                    rollback.add { api.call("PATCH",path,JSONObject().put("comment",r.comment)
                        .put("insert-queue-before",r.values["insert-queue-before"])) }
                    val updated=read(r.path).single { it.id==r.id }
                    check(updated.comment==comment && updated.values["insert-queue-before"]==position)
                }
            } else if(change.remove) {
                for(r in change.before.asReversed()) {
                    check(authorized()) { "Feature locked" }
                    remove(r)
                    rollback.add { create(r.path,JSONObject(r.values.filterKeys { it !in setOf(".id","dynamic") })) {} }
                }
            } else for((index,rule) in change.add.withIndex()) {
                check(authorized()) { "Feature locked" }
                val tag=AppStamp.mark("${kind.tag}:$batch:$index",kind.title)
                comments.add(tag)
                create(rule.path,JSONObject(rule.fields).put("comment",tag)) { id ->
                    rollback.add {
                        val row=read(rule.path).single { it.id==id && it.comment==tag }
                        remove(row)
                    }
                }
            }
            val after=inventory()
            val own=after.owned(kind)
            if(change.remove) check(own.isEmpty())
            else if(kind!=Addon.ORDER) {
                check(own.map { it.comment }.toSet()==comments && own.none { it.values["disabled"]=="true" })
                if(kind.speed) check(after.rows.first { it.path==AddonRules.QUEUE }.owned(kind))
            }
            backup
        } catch(e:Exception) {
            var partial=false
            withContext(NonCancellable) {
                for(undo in rollback.asReversed()) try { undo() } catch (_:Exception) { partial=true }
            }
            if(e is CancellationException) throw e
            throw RouterException(tr(if(partial) "Rollback incomplete" else "Verify router after failed change")+" · "+backup)
        }
    }
}
