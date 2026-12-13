package com.ispmanager.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Keep full labels readable with Arabic text and larger system fonts. */
@Composable
fun SectionTabs(labels: List<String>, selected: Int, select: (Int) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(selected) {
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == selected }
        if (item == null || item.offset < 0 || item.offset + item.size > info.viewportEndOffset) {
            state.animateScrollToItem(selected)
        }
    }
    LazyRow(
        state = state,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        itemsIndexed(labels) { index, label ->
            val active = selected == index
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (active) Ui.Primary else Ui.Card,
                border = if (active) null else androidx.compose.foundation.BorderStroke(1.dp, Ui.Line)
            ) {
                Box(
                    Modifier.selectable(active, role = Role.Tab, onClick = { select(index) })
                        .heightIn(min = 46.dp).padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, fontSize = 14.sp, maxLines = 1,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Ui.Card else Ui.Text)
                }
            }
        }
    }
}

@Composable
fun ExtrasScreen(vm: AppViewModel) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SectionTabs(listOf("Router rules", "Open speed", "DHCP guard"), tab) { tab = it }
        if (tab == 0) AddonPanel(vm) else if (tab == 1) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Feature("free") { FreeAllCard(vm) }
            }
        } else Feature("dhcp") { DhcpGuardTab(vm) }
    }
}
