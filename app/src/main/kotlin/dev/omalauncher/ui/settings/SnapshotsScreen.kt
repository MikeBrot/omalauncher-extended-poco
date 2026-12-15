package dev.omalauncher.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.R
import dev.omalauncher.Runtime
import dev.omalauncher.linux.JobState
import dev.omalauncher.linux.LinuxState
import dev.omalauncher.linux.SNAPSHOT_LOW_SPACE
import dev.omalauncher.linux.SnapshotMeta
import dev.omalauncher.linux.SnapshotPlan
import dev.omalauncher.linux.SnapshotReason
import dev.omalauncher.theme.Style
import dev.omalauncher.ui.BracketAction
import dev.omalauncher.ui.Glyph
import dev.omalauncher.ui.JobLog
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.OverlayPanel
import dev.omalauncher.ui.Palette
import dev.omalauncher.ui.ReadingWidth
import dev.omalauncher.ui.Symbol
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.card
import dev.omalauncher.ui.passesKeys
import dev.omalauncher.ui.takesPassedKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SnapshotsRow(
    runtime: Runtime,
    onOpen: () -> Unit,
) {
    val snapshots = runtime.snapshots
    LaunchedEffect(Unit) { snapshots.load() }
    val count = snapshots.list.size
    Row(Modifier.card(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(stringResource(R.string.snapshots_title), style = Mono.copy(fontSize = TextSize.Item))
            BasicText(
                if (count == 0) stringResource(R.string.snapshots_row_none) else pluralStringResource(R.plurals.snapshots_row, count, count),
                style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
            )
        }
        Symbol(Glyph.ChevronRight, Palette.accent, fontSize = TextSize.Title)
    }
}

@Composable
fun SnapshotsScreen(
    runtime: Runtime,
    onDismiss: () -> Unit,
) {
    val state by runtime.bootstrap.state.collectAsState()
    if (state != LinuxState.Installed) return LinuxScreen(runtime, onDismiss)
    val snapshots = runtime.snapshots
    var free by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { snapshots.load() }
    LaunchedEffect(snapshots.list) { free = withContext(Dispatchers.IO) { runtime.proot.filesDir.usableSpace } }
    val job = snapshots.job
    val busy = snapshots.busy || runtime.linuxRestarting
    OverlayPanel(stringResource(R.string.snapshots_title), onDismiss, contentWidth = ReadingWidth) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            BasicText(stringResource(R.string.snapshots_body), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            Spacer(Modifier.height(12.dp))
            Column(Modifier.card(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        when {
                            job is JobState.Working -> stringResource(R.string.linux_job_working, stringResource(job.action))
                            else -> stringResource(R.string.snapshots_storage, free?.let(SnapshotPlan::formatBytes) ?: "…", snapshots.stored?.let(SnapshotPlan::formatBytes) ?: "…")
                        },
                        Modifier.weight(1f),
                        style = Mono.copy(color = if (job is JobState.Working) Palette.accent else Palette.muted, fontSize = TextSize.Small),
                    )
                    if (!busy) {
                        BracketAction(stringResource(R.string.snapshots_take), Palette.accent, Modifier.takesPassedKeys().passesKeys()) {
                            runtime.takeSnapshot()
                        }
                    }
                }
                free?.takeIf { it < SNAPSHOT_LOW_SPACE }?.let {
                    BasicText(stringResource(R.string.snapshots_low_space), style = Mono.copy(color = Palette.red, fontSize = TextSize.Small))
                }
                snapshots.skipped?.let { BasicText(it, style = Mono.copy(color = Palette.red, fontSize = TextSize.Small)) }
                JobLog(job)
            }
            Spacer(Modifier.height(12.dp))
            BasicText(stringResource(R.string.snapshots_list), style = Mono.copy(color = Palette.accent))
            Spacer(Modifier.height(6.dp))
            if (snapshots.list.isEmpty()) {
                BasicText(stringResource(R.string.snapshots_none), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in snapshots.list) {
                    key(s.id) {
                        SnapshotCard(runtime, s, enabled = !busy)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            BasicText(stringResource(R.string.snapshots_options), style = Mono.copy(color = Palette.accent))
            Spacer(Modifier.height(6.dp))
            val style = runtime.style
            val before = style.style[Style.SNAPSHOT_BEFORE_UPDATE]
            SnapshotToggleRow(
                stringResource(R.string.snapshots_option_before_update),
                stringResource(if (before) R.string.snapshots_option_on else R.string.snapshots_option_off),
                before,
            ) { style.update { it.with(Style.SNAPSHOT_BEFORE_UPDATE, !before) } }
            Spacer(Modifier.height(8.dp))
            val keep = style.style[Style.SNAPSHOT_KEEP]
            val keeps = listOf(1, 2, 3, 5)
            Row(Modifier.card(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    BasicText(stringResource(R.string.snapshots_option_keep), style = Mono.copy(fontSize = TextSize.Item))
                    BasicText(stringResource(R.string.snapshots_option_keep_hint), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (k in keeps) {
                        BracketAction(k.toString(), if (k == keep) Palette.accent else Palette.muted) {
                            style.update { it.with(Style.SNAPSHOT_KEEP, k) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val home = style.style[Style.SNAPSHOT_HOME]
            SnapshotToggleRow(
                stringResource(R.string.snapshots_option_home),
                stringResource(if (home) R.string.snapshots_option_home_in else R.string.snapshots_option_home_out),
                home,
            ) { style.update { it.with(Style.SNAPSHOT_HOME, !home) } }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SnapshotToggleRow(
    title: String,
    subtitle: String,
    on: Boolean,
    onToggle: () -> Unit,
) {
    Row(Modifier.card(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = Mono.copy(fontSize = TextSize.Item))
            BasicText(subtitle, style = Mono.copy(color = if (on) Palette.green else Palette.muted, fontSize = TextSize.Small))
        }
        BracketAction(
            stringResource(if (on) R.string.snapshots_option_off else R.string.snapshots_option_on),
            if (on) Palette.muted else Palette.accent,
            onClick = onToggle,
        )
    }
}

@Composable
private fun SnapshotCard(
    runtime: Runtime,
    s: SnapshotMeta,
    enabled: Boolean,
) {
    var confirming by remember { mutableStateOf<String?>(null) }
    val date = remember(s.createdAt) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.createdAt)) }
    val reason = stringResource(if (s.reason == SnapshotReason.Update) R.string.snapshots_reason_update else R.string.snapshots_reason_manual)
    Column(Modifier.card(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText(date, style = Mono.copy(fontSize = TextSize.Item))
                BasicText(
                    "$reason · ${SnapshotPlan.formatBytes(s.bytes)}",
                    style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
                )
            }
            if (enabled && confirming == null) {
                BracketAction(stringResource(R.string.snapshots_restore), Palette.accent) { confirming = "restore" }
                BracketAction(stringResource(R.string.snapshots_delete), Palette.red) { confirming = "delete" }
            }
        }
        if (confirming == "restore") {
            BasicText(stringResource(R.string.snapshots_restore_ask), style = Mono.copy(color = Palette.accent, fontSize = TextSize.Small))
            Row {
                BracketAction(stringResource(R.string.snapshots_restore_system), Palette.accent) {
                    confirming = null
                    runtime.restoreSnapshot(s.id, includeHome = false)
                }
                if (s.home) {
                    BracketAction(stringResource(R.string.snapshots_restore_with_home), Palette.red) {
                        confirming = null
                        runtime.restoreSnapshot(s.id, includeHome = true)
                    }
                }
                BracketAction(stringResource(R.string.linux_cancel), Palette.muted) { confirming = null }
            }
        }
        if (confirming == "delete") {
            Row {
                BracketAction(stringResource(R.string.snapshots_delete_confirm), Palette.red) {
                    confirming = null
                    runtime.snapshots.delete(s.id)
                }
                BracketAction(stringResource(R.string.linux_cancel), Palette.muted) { confirming = null }
            }
        }
    }
}
