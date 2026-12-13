import com.ispmanager.app.data.*
import java.time.LocalDate
import java.util.UUID

fun main() {
    val day = LocalDate.of(2026,12,13)
    fun id()=UUID.randomUUID().toString()
    val bill = Movement(id(),day,day.plusDays(30),1200,400,300)
    val payment = Movement(id(),day,null,0,550,0)
    val reversal=Movement(id(),day,null,0,-550,0,payment.id,"خطأ في الدفعة")
    val original=Term().append(bill,day).append(payment,day)
    val result=original.append(reversal,day)
    check(result.paid==400L && result.debt==800L && result.end==bill.end)
    check(runCatching { result.append(reversal.copy(id=id()),day) }.isFailure)
    for (bad in listOf(reversal.copy(reason=" "),reversal.copy(paid=-551),reversal.copy(reverses=id()),reversal.copy(cost=10),
        reversal.copy(reason="x".repeat(161)),reversal.copy(reason="x\ny"))) check(runCatching { original.append(bad,day) }.isFailure)
    val json=encodeRows(result.rows)
    check(json.getJSONArray(0).length()==6 && json.getJSONArray(2).length()==8)
    check((0 until json.length()).map { decodeMovement(json.getJSONArray(it)) }==result.rows)
    val source=ExpiryTask.source("*A","user-1")
    check("user-1" in source && "disabled=yes" in source && "ARAM-TEK" in source && "*A" in source)
    check(ExpiryTask.name("*1","x") != ExpiryTask.name("*2","x"))
    check(runCatching { ExpiryTask.source("*1","invalid name") }.isFailure)
    println("Reversal, serialization and generated expiry checks passed")
}
