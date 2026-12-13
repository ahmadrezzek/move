package com.ispmanager.app.data

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

class TermStore(context: Context, account: String, router: String) {
    private val localId = router
    private val session = Session(context)
    private val accountId = account
    private val scope = UUID.nameUUIDFromBytes(JSONArray(listOf(account,router)).toString().toByteArray()).toString()
    private val prefs = context.getSharedPreferences("terms_$scope", Context.MODE_PRIVATE)
    private fun key(id: String, user: String) = UUID.nameUUIDFromBytes(JSONArray(listOf(id,user)).toString().toByteArray()).toString()
    companion object {
        private val lock = Mutex()
        private val syncLock = Mutex()
    }

    fun get(id: String, user: String): Term = read(key(id,user))
    private fun read(k:String): Term {
        val raw = prefs.getString(k, null) ?: return Term()
        val obj = JSONObject(raw)
        val rows = obj.getJSONArray("entries")
        return Term((0 until rows.length()).map {
            val row = rows.getJSONArray(it)
            Movement(row.getString(0),LocalDate.parse(row.getString(1)),row.getString(2).takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) },
                row.getLong(3),row.getLong(4),row.getLong(5),row.optString(6,""),row.optString(7,""))
        },obj.getBoolean("auto"),obj.getBoolean("stopped"))
    }

    private fun save(id: String, user: String, term: Term) {
        write(key(id,user),term)
    }

    private fun write(k:String,term:Term) {
        val obj = JSONObject().put("entries",encodeRows(term.rows)).put("auto",term.automatic).put("stopped",term.stopped)
        val editor = prefs.edit().putString(k,obj.toString())
        if (term.automatic || term.stopped) editor.putBoolean("track_$k",true) else editor.remove("track_$k")
        check(editor.commit()) { tr("Could not save the ledger") }
    }

    suspend fun post(s: Subscriber, movement: Movement?, automatic: Boolean?) = lock.withLock {
        check(!prefs.getBoolean("conflict_"+key(s.id,s.username),false)) { tr("Ledger conflict") }
        val old = get(s.id,s.username)
        check(old == (s.info.term ?: Term())) { tr("Refresh before saving again") }
        val next = if (movement != null) old.append(movement, LocalDate.now())
            else old.copy(automatic = requireNotNull(automatic))
        require(next.end != null)
        save(s.id,s.username,next)
        next
    }

    suspend fun manual(id: String, user: String) = lock.withLock {
        val state = get(id,user)
        if (state.stopped || state.automatic) save(id,user,state.copy(automatic=false, stopped=false))
    }

    suspend fun archive(id: String, user: String) = lock.withLock {
        val k = key(id,user)
        val data = prefs.getString(k,null) ?: return@withLock
        check(prefs.edit().putString("archived_" + UUID.randomUUID(),data).remove(k).remove("track_$k").commit())
    }

    // Read only identity and state, then recheck immediately before changing a secret.
    suspend fun enforce(api: RouterApi, id: String, user: String): Boolean = lock.withLock {
        if (prefs.getBoolean("conflict_"+key(id,user),false)) return@withLock false
        val term = get(id,user)
        if (term.end == null || (!term.automatic && !term.stopped)) return@withLock false
        check(session.activityScope == accountId && session.token != null)
        val disabled = api.billingState(id,user)
        val target = term.targetDisabled(LocalDate.now(),disabled)
        if (target == null) {
            if (term.stopped && !disabled) save(id,user,term.copy(stopped=false))
            if (term.automatic && term.stopped && disabled && term.expired(LocalDate.now()) && user in api.activeNames()) api.kick(user)
            return@withLock false
        }
        check(session.activityScope == accountId && session.token != null)
        api.patchSecret(id,mapOf("disabled" to target.toString()))
        check(api.billingState(id,user) == target)
        save(id,user,term.copy(stopped=target))
        session.enqueue(if (target) "disable" else "enable",user)
        if (target) api.kick(user)
        true
    }

    suspend fun periodic(api: RouterApi) {
        val tracked = prefs.all.keys.filter { it.startsWith("track_") }.map { it.removePrefix("track_") }.toSet()
        if (tracked.isEmpty()) return
        val users = api.billingUsers().filter { key(it.first,it.second) in tracked }
        val active = if (users.any { it.third }) try { api.activeNames().toSet() }
            catch (ex: kotlinx.coroutines.CancellationException) { throw ex }
            catch (_: Exception) { emptySet() } else emptySet()
        for ((id,user,disabled) in users) {
            try {
                val t = get(id,user)
                if (t.targetDisabled(LocalDate.now(),disabled) != null || t.stopped && (!disabled || user in active))
                    enforce(api,id,user)
            } catch (ex: kotlinx.coroutines.CancellationException) { throw ex }
            catch (_: Exception) { continue }
        }
    }

    suspend fun restore(s:Subscriber, auth:String, binding:String):Pair<Term,List<String>> = syncLock.withLock {
        val b = JSONObject(binding)
        require(b.getString("local")==localId)
        val router=b.getInt("router")
        val serial=b.getString("serial")
        val k=key(s.id,s.username)
        val remote=mutableListOf<Movement>()
        do {
            check(session.token==auth && session.binding==binding)
            val page=ServerApi.ledger(auth,router,JSONObject().put("serial",serial).put("restore",k).put("offset",remote.size))
            val items=page.getJSONArray("rows")
            for(i in 0 until items.length()) remote+=decodeMovement(items.getJSONArray(i))
        } while(page.getBoolean("more"))
        check(remote.isNotEmpty())
        lock.withLock {
            check(session.token==auth && session.binding==binding && conflict(s))
            val local=read(k)
            check(local==s.info.term)
            val saved=local.copy(rows=remote,automatic=false,stopped=false)
            val copy=JSONObject().put("entries",encodeRows(remote)).put("auto",false).put("stopped",false)
            check(prefs.edit().putString("archived_"+UUID.randomUUID(),prefs.getString(k,null))
                .putString(k,copy.toString()).remove("track_$k").remove("conflict_$k")
                .putInt("$router/$serial/$k",remote.size).commit())
            val ids=remote.map { it.id }.toSet()
            saved to local.rows.filter { it.id !in ids }.map { "term-"+it.id }
        }
    }

    fun conflict(s:Subscriber) = prefs.getBoolean("conflict_"+key(s.id,s.username),false)

    // Network calls are outside the mutation lock. Compare again before acknowledging a batch.
    suspend fun sync(auth:String, binding:String): Boolean = syncLock.withLock {
        val b = JSONObject(binding)
        require(b.getString("local")==localId)
        val serial = b.getString("serial")
        val router = b.getInt("router")
        val namespace = "$router/$serial/"
        val cursor = namespace+"cursor"
        val previousBinding=prefs.getString("binding",null)
        check(previousBinding==null || previousBinding==namespace)
        if(previousBinding==null) check(prefs.edit().putString("binding",namespace).commit())
        fun verify() = check(session.activityScope==accountId && session.token==auth && session.binding==binding)
        fun call(body:JSONObject):JSONObject {
            verify()
            val data = ServerApi.ledger(auth,router,body.put("serial",serial))
            verify()
            return data
        }
        var conflict = false
        do {
            val page = call(JSONObject().put("after",prefs.getLong(cursor,0)))
            val items = page.getJSONArray("items")
            lock.withLock {
                verify()
                val edit = prefs.edit()
                val grouped = (0 until items.length()).map { items.getJSONArray(it) }.groupBy { it.getString(1) }
                for ((k,batch) in grouped) {
                    val local = read(k)
                    val merged = local.rows.toMutableList()
                    var mismatch = prefs.getBoolean("conflict_$k",false)
                    for (item in batch) {
                        val pos = item.getInt(2)
                        val row = decodeMovement(item.getJSONArray(3))
                        if (pos < merged.size && merged[pos] == row) continue
                        if (pos != merged.size || mismatch) { mismatch=true; break }
                        merged.add(row)
                    }
                    if (mismatch) {
                        edit.putBoolean("conflict_$k",true)
                        conflict = true
                    } else {
                        if (merged.size != local.rows.size) write(k,local.copy(rows=merged))
                        edit.putInt(namespace+k,maxOf(prefs.getInt(namespace+k,0),batch.last().getInt(2)+1))
                    }
                }
                if (items.length()>0) edit.putLong(cursor,items.getJSONArray(items.length()-1).getLong(0))
                check(edit.commit())
            }
        } while (page.getBoolean("more"))
        val books = prefs.all.keys.filter { it.matches(Regex("[a-f0-9-]{36}")) }
        for (k in books) {
            if (prefs.getBoolean("conflict_$k",false)) { conflict=true; continue }
            val local = read(k)
            var pos = prefs.getInt(namespace+k,0)
            while (pos < local.rows.size) {
                val batch = local.rows.subList(pos,minOf(pos+100,local.rows.size))
                val reply = try {
                    call(JSONObject().put("book",k).put("pos",pos).put("rows",encodeRows(batch)))
                } catch (ex:ServerException) {
                    if (ex.code!=409) throw ex
                    check(prefs.edit().putBoolean("conflict_$k",true).commit())
                    conflict=true
                    break
                }
                pos += batch.size
                check(reply.getInt("accepted")==pos)
                lock.withLock {
                    verify()
                    if (read(k).rows.take(pos)==local.rows.take(pos)) check(prefs.edit().putInt(namespace+k,pos).commit())
                }
            }
        }
        val state = prefs.all
        if(!conflict) check(state.keys.filter { it.matches(Regex("[a-f0-9-]{36}")) }.all {
            prefs.getInt(namespace+it,0)==read(it).rows.size
        })
        !conflict
    }
}

internal fun encodeRows(rows:List<Movement>):JSONArray {
    val array=JSONArray()
    for (r in rows) {
        val row=JSONArray(listOf(r.id,r.date.toString(),r.end?.toString().orEmpty(),r.billed,r.paid,r.cost))
        if(r.reverses.isNotEmpty()) row.put(r.reverses).put(r.reason)
        array.put(row)
    }
    return array
}

internal fun decodeMovement(row:JSONArray) = Movement(row.getString(0),LocalDate.parse(row.getString(1)),
    row.getString(2).takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) },row.getLong(3),row.getLong(4),row.getLong(5),
    row.optString(6,""),row.optString(7,""))
