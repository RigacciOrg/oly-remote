package org.rigacci.olyremote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import org.rigacci.olyremote.camera.PropertyLabels
import org.rigacci.olyremote.camera.CameraParam
import org.rigacci.olyremote.camera.EnumParam
import org.rigacci.olyremote.camera.PropertyOption
import org.rigacci.olyremote.camera.RangeParam

/**
 * One entry point for every property widget: a list of options for an
 * [EnumParam] (the zoom, a [RangeParam], has its own panel: ZoomPanel).
 */
@Composable
fun CameraParameterSelector(
    param: CameraParam,
    onSelect: (key: String) -> Unit,
) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(
            text = param.title,
            color = Color(0xFFB0B0B0),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        when (param) {
            is EnumParam -> OptionList(param, onSelect)
            is RangeParam -> {}                       // the zoom has its own panel (ZoomPanel)
        }
    }
}

/**
 * The scrollable option list, showing each option's full label. When it opens it
 * scrolls so the current value sits in the middle of the visible area (or as
 * close as the list ends allow).
 */
@Composable
private fun OptionList(param: EnumParam, onSelect: (String) -> Unit) {
    val currentIndex = param.options.indexOfFirst { it.key == param.centerKey }.coerceAtLeast(0)
    val listState = rememberCenteredListState(currentIndex)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .width(260.dp)
            .heightIn(max = 340.dp),
    ) {
        itemsIndexed(param.options, key = { _, o -> o.key }) { _, option ->
            OptionRow(option, selected = option.key == param.currentKey) { onSelect(option.key) }
        }
    }
}

/**
 * A list state that, when the list opens, scrolls so item [currentIndex] sits in
 * the middle of the visible area (or as close as the list ends allow).
 */
@Composable
private fun rememberCenteredListState(currentIndex: Int): LazyListState {
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        listState.scrollToItem(currentIndex)
        // Wait until the current row has actually been laid out, then centre it.
        val info = snapshotFlow { listState.layoutInfo }
            .first { li -> li.visibleItemsInfo.any { it.index == currentIndex } }
        val item = info.visibleItemsInfo.first { it.index == currentIndex }
        val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
        listState.scrollBy((item.offset + item.size / 2 - viewportCenter).toFloat())
    }
    return listState
}

/**
 * The takemode list: one narrow column of the same icons as the round button,
 * at the button's size, no title. As tall as [maxHeight] allows (all modes, if
 * they fit), otherwise it scrolls; it opens with the current mode centred.
 */
@Composable
fun TakeModeList(modes: List<String>, current: String, maxHeight: Dp, onSelect: (String) -> Unit) {
    val listState = rememberCenteredListState(modes.indexOf(current).coerceAtLeast(0))
    LazyColumn(
        state = listState,
        modifier = Modifier
            .width(TAKE_MODE_LIST_WIDTH)
            .heightIn(max = maxHeight)
            .padding(vertical = 6.dp),
    ) {
        itemsIndexed(modes, key = { _, m -> m }) { _, mode ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(TAKE_MODE_ROW_HEIGHT)
                    .background(if (mode == current) Color(0x3390CAF9) else Color.Transparent)
                    .clickable { onSelect(mode) }
                    .semantics { contentDescription = PropertyLabels.takeModeName(mode) },
            ) {
                TakeModeIcon(mode, Color.White)
            }
        }
    }
}

val TAKE_MODE_LIST_WIDTH = 90.dp
private val TAKE_MODE_ROW_HEIGHT = 58.dp

@Composable
private fun OptionRow(option: PropertyOption, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) Color(0x3390CAF9) else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        LabelView(
            parts = option.fullLabel,
            iconSize = 22.dp,
            fontSize = 15.sp,
            color = Color.White,
        )
    }
}

