package com.ispmanager.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ispmanager.app.data.CommentCodec
import com.ispmanager.app.data.SaleEntry
import com.ispmanager.app.data.tr
import com.ispmanager.app.data.salesBuckets

private fun money(v: Double) = "$" + CommentCodec.fmtFee(v)

/** Daily and monthly sales, hotspot cards and broadband payments apart. */
@Composable
fun SalesScreen(vm: AppViewModel, onBack: (() -> Unit)? = null, kind: String? = null) {
    val sales by vm.sales.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    val unit = remember { vm.hotspotUnit() }
    // Reading the cards records the ones used since the last visit.
    LaunchedEffect(kind) { if (kind != SaleEntry.BROADBAND) vm.loadCards() }

    val buckets = remember(sales, kind, tab) { salesBuckets(sales, kind, monthly = tab == 1) }

    val period = java.time.LocalDate.now().toString().take(if (tab == 0) 10 else 7)
    val now = buckets.firstOrNull { it.label == period }

    Column(Modifier.fillMaxSize()) {
        if (onBack != null) Bar("Sales", onBack = onBack)
        SegmentTabs(listOf(tr("Daily"), tr("Monthly")), tab, emptyMap()) { tab = it }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (kind != null) item {
                val hotspot = kind == SaleEntry.HOTSPOT
                val amount = if (hotspot) CommentCodec.fmtFee(now?.hsSum ?: 0.0) +
                    (if (unit.isBlank()) "" else " $unit") else money(now?.bbSum ?: 0.0)
                SectionCard {
                    Text(if (tab == 0) "Today" else "This month", color = Ui.Muted, fontSize = 13.sp)
                    Text(amount, fontSize = 28.sp, color = Ui.Primary, fontWeight = FontWeight.Bold)
                    Text(if (hotspot) tr("Cards used: %s", now?.hsN ?: 0) else tr("Payments received: %s", now?.bbN ?: 0),
                        fontSize = 13.sp)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(when (kind) {
                        SaleEntry.BROADBAND -> "Broadband payments by payment date"
                        SaleEntry.HOTSPOT -> "Card sales by first use"
                        else -> "A hotspot card counts on the day it is first used. A broadband month counts on the day it is marked paid."
                    }, color = Ui.Muted, fontSize = 12.sp)
                    if (kind != SaleEntry.BROADBAND) OutlinedButton(onClick = { vm.loadCards() }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("Refresh") }
                }
            }
            if (buckets.isEmpty()) item { Text("No sales recorded yet.", color = Ui.Muted, modifier = Modifier.padding(8.dp)) }
            items(buckets, key = { "sales-" + it.label }) { b ->
                SectionCard {
                    Text(b.label, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    if (kind != SaleEntry.BROADBAND) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(tr("Hotspot") + " (" + b.hsN + ")")
                        Text(CommentCodec.fmtFee(b.hsSum) + if (unit.isBlank()) "" else " $unit", fontWeight = FontWeight.SemiBold)
                    }
                    if (kind != SaleEntry.HOTSPOT) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(tr("Broadband") + " (" + b.bbN + ")")
                        Text(money(b.bbSum), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
