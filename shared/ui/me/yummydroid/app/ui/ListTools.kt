package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal class ListSearch(private val onChange: () -> Unit) {
    var query by mutableStateOf("")
        private set
    var visible by mutableStateOf(false)
        private set

    fun search(value: String) {
        if (value.isNotEmpty()) visible = true
        if (query == value) return
        query = value
        onChange()
    }

    fun close(): Boolean {
        if (!visible) return false
        visible = false
        search("")
        return true
    }

    fun toggle() {
        if (!close()) visible = true
    }
}

@Composable
internal fun ListTools(
    search: ListSearch?, searchLabel: String, fieldLabel: String, modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    start: @Composable () -> Unit, end: @Composable () -> Unit,
) {
    var focusSearch by remember(search) { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Box(Modifier.weight(1f)) { start() }
        if (search != null) CatalogListAction(
            if (search.visible) Icons.Default.SearchOff else Icons.Default.Search,
            if (search.visible) uiText(R.string.list_tools_close_search) else searchLabel,
            {
                search.toggle()
                focusSearch = search.visible
            },
        )
        end()
    }
    if (search?.visible == true) {
        OutlinedTextField(
            search.query, search::search, modifier.fillMaxWidth().navigationEntryFocus(focusSearch).then(fieldModifier),
            colors = shelfFieldColors(),
            singleLine = true, shape = YummyRadii.actionShape,
            label = { Text(fieldLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (search.query.isNotEmpty()) FieldAction(Icons.Default.Close, uiText(R.string.list_tools_clear_search), { search.search("") })
            },
        )
    }
}
