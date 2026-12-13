import com.ispmanager.app.data.*
import java.time.LocalDate

fun main() {
    val day = LocalDate.of(2026,12,13)
    check(cents("١٢٫٣٤") == 1234L && cents("0.1")==10L && cents("12.00")==1200L)
    for (v in listOf("-1","1.005","1e5","1000000000","NaN","","0,1")) check(cents(v)==null)
    check(usd(-120L)=="$-1.20")
    check(termEnd(day,null,0,false)==null && termEnd(day,null,1,false)==day)
    check(termEnd(day,day,1,false)==day.plusDays(1))
    check(termEnd(day,null,1,true)==LocalDate.of(2027,1,12))
    check(termEnd(LocalDate.of(2024,1,31),null,1,true)==LocalDate.of(2024,2,29))
    check(termEnd(day,day.minusDays(4),30,false)==day.plusDays(29))
    val row = Movement("a",day,day,1500,450,600)
    val t = Term().append(row,day)
    check(t.debt==1050L && t.billed-t.cost==900L)
    check(!t.expired(day) && t.expired(day.plusDays(1)))
    check(t.targetDisabled(day.plusDays(1),false)==null)
    val auto = t.copy(automatic=true)
    check(auto.targetDisabled(day,false)==null && auto.targetDisabled(day.plusDays(1),false)==true)
    check(auto.targetDisabled(day.plusDays(1),true)==null)
    val p = Movement("b",day,null,0,1050,0)
    check(t.append(p,day).debt==0L && t.append(p,day).end==day)
    for (invalid in listOf(p.copy(paid=1051),p.copy(paid=0),p.copy(cost=1),p.copy(paid=-1),row,row.copy(id="c"))) {
        check(runCatching { t.append(invalid,day) }.isFailure)
    }
    val next = row.copy(id="next",end=day.plusDays(15))
    check(auto.append(next,day).targetDisabled(day,true)==null)
    check(auto.copy(stopped=true).append(next,day).targetDisabled(day,true)==false)
    val info = PayInfo(name="A",fee=15.0).withMonth(2026,12,true)
    check(CommentCodec.encode(info)==CommentCodec.encode(info.copy(term=t)))
    check(payStatus(info,day).kind==PayKind.PAID && payStatus(info.copy(term=t),day).kind==PayKind.UNPAID)
    println("Billing, calendar, ownership and compatibility checks passed")
}
