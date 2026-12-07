package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ReviewVersionControls(request: ReaderSheetRequest, version: ReaderVersion, open: Boolean,
    selected: String?, available: Boolean, tokens: ReaderSheetVisualTokens, toggle: () -> Unit, select: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bookmark by remember(request,version.file) { mutableStateOf<String?>(null) }
    LaunchedEffect(request,version) {
        bookmark = try { readerBookmark(context,version,false) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.file_review_history), color = tokens.accent,
            modifier = Modifier.clickable(onClick = toggle).padding(8.dp))
        if (available) Text(stringResource(if (bookmark == version.event) R.string.file_review_marked else R.string.file_review_mark),
            color = tokens.accent, modifier=Modifier.clickable(enabled=bookmark != version.event) {
                scope.launch {
                    try { bookmark = readerBookmark(context,version,true) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { android.widget.Toast.makeText(context,R.string.file_review_mark_failed,android.widget.Toast.LENGTH_SHORT).show() }
                }
            }.padding(8.dp))
        if (selected != null) Text(stringResource(R.string.file_review_latest),color = tokens.accent,
            modifier = Modifier.clickable { select(null) }.padding(8.dp))
    }
    if (!open || !available) return
    var entries by remember(request) { mutableStateOf(emptyList<ReaderVersion>()) }
    var cursor by remember(request) { mutableStateOf<Long?>(null) }
    var page by remember(request) { mutableStateOf<Long?>(null) }
    var retry by remember(request) { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(request,version.file,page,retry) {
        loading = true
        failed = false
        try {
            val result = readReviewHistory(context.applicationContext,request,version,page)
            entries = (if (page == null) result.events else entries + result.events).distinctBy { it.event }
            cursor = result.before
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max=180.dp)) {
        items(entries,key={ it.event }) { entry ->
            val whenSeen = DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM).format(Date(entry.changedAt ?: entry.seenAt))
            val kind = stringResource(if (request is ReaderSheetRequest.ToolChildDiff) R.string.file_review_edit else R.string.file_review_snap)
            val marked = if (bookmark == entry.event) " · " + stringResource(R.string.file_review_marked) else ""
            Text("$kind · " + stringResource(if (entry.changedAt != null) R.string.file_review_changed else R.string.file_review_seen,whenSeen,entry.platform) + marked,
                color = if (entry.event == version.event) tokens.accent else tokens.inkPrimary,
                fontSize=13.sp, modifier=Modifier.fillMaxWidth().clickable { select(entry.event) }.padding(8.dp))
        }
        item {
            when {
                loading -> CircularProgressIndicator(modifier=Modifier.padding(6.dp).size(18.dp), color=tokens.accent)
                failed -> Text(stringResource(R.string.common_retry), color=tokens.accent,
                    modifier=Modifier.clickable { retry++ }.padding(8.dp))
                cursor != null -> Text(stringResource(R.string.file_review_more),color=tokens.accent,
                    modifier=Modifier.clickable { page=cursor }.padding(8.dp))
                entries.isEmpty() -> Text(stringResource(R.string.file_review_empty),color=tokens.inkSecondary)
            }
        }
    }
}
