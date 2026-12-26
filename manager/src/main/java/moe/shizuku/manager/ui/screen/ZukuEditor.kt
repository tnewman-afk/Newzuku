package moe.shizuku.manager.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StopConfirmation
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.zuku.Zuku
import moe.shizuku.manager.zuku.ZukuApps
import moe.shizuku.manager.zuku.ZukuCatalog
import moe.shizuku.manager.zuku.ZukuCodec
import moe.shizuku.manager.zuku.ZukuField
import moe.shizuku.manager.zuku.ZukuFieldType
import moe.shizuku.manager.zuku.ZukuFormatException
import moe.shizuku.manager.zuku.ZukuKind
import moe.shizuku.manager.zuku.ZukuModule
import moe.shizuku.manager.zuku.ZukuReport
import moe.shizuku.manager.zuku.ZukuRunner
import moe.shizuku.manager.zuku.ZukuStep
import moe.shizuku.manager.zuku.ZukuTree
import moe.shizuku.manager.zuku.ZukuTrigger

/** What the dialog is about: a step at a place in one of the two lists, new or there already. */
private class Editing(val off: Boolean, val path: List<Int>, val step: ZukuStep, val isNew: Boolean)

/**
 * A module as a form: every step a sentence, and a tap opens what the sentence is made of.
 *
 * Saving here is the approval. Whoever pressed the button has the steps in front of them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ZukuEditPage(initial: ZukuModule, bottomPadding: Dp, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var module by remember { mutableStateOf(initial) }
    var problems by remember { mutableStateOf<List<String>>(emptyList()) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var adding by remember { mutableStateOf<Pair<Boolean, List<Int>>?>(null) }
    var trigger by remember { mutableStateOf<Pair<Int?, ZukuTrigger>?>(null) }
    var addingTrigger by remember { mutableStateOf(false) }
    var asText by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ZukuReport?>(null) }
    var testing by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(0) }

    val leave = { if (module == initial) onBack() else leaving = true }
    androidx.activity.compose.BackHandler(onBack = leave)

    fun steps(off: Boolean) = if (off) module.undo else module.steps
    fun change(off: Boolean, steps: List<ZukuStep>) {
        module = if (off) module.copy(undo = steps) else module.copy(steps = steps)
    }

    ZukuFrame(stringResource(if (initial.id.isEmpty()) R.string.zuku_new else R.string.zuku_edit), bottomPadding, leave) {
        ZukuText(module.name, stringResource(R.string.zuku_name)) { module = module.copy(name = it.take(80)) }
        ZukuText(module.description, stringResource(R.string.zuku_description)) { module = module.copy(description = it.take(1000)) }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = module.kind == ZukuKind.ACTION, onClick = { module = module.copy(kind = ZukuKind.ACTION) },
                label = { Text(stringResource(R.string.zuku_kind_action)) }
            )
            FilterChip(
                selected = module.kind == ZukuKind.SWITCH, onClick = { module = module.copy(kind = ZukuKind.SWITCH) },
                label = { Text(stringResource(R.string.zuku_kind_switch)) }
            )
        }

        ZukuHeading(stringResource(R.string.zuku_when))
        key(module.triggers) { SegmentedColumn {
            module.triggers.forEachIndexed { index, it ->
                item {
                    SegmentedListItem(
                        headlineContent = { Text(ZukuCatalog.says(it, ZukuApps::knownLabel)) },
                        trailingContent = {
                            PillButtonQuiet(onClick = { module = module.copy(triggers = module.triggers.filterIndexed { at, _ -> at != index }) }) {
                                Text(stringResource(R.string.zuku_remove))
                            }
                        },
                        focusableOnTelevision = false,
                        onClick = { trigger = index to it }
                    )
                }
            }
            item { AddRow(stringResource(R.string.zuku_add_trigger), 0) { addingTrigger = true } }
        } }

        val switch = module.kind == ZukuKind.SWITCH
        (if (switch) listOf(false, true) else listOf(false)).forEach { off ->
            ZukuHeading(stringResource(if (off) R.string.zuku_steps_off else if (switch) R.string.zuku_steps_on else R.string.zuku_steps))
            key(steps(off)) { SegmentedColumn {
                ZukuTree.rows(steps(off)).forEach { row ->
                    item {
                        val step = row.step
                        if (step == null) {
                            AddRow(stringResource(if (row.branch == 1) R.string.zuku_add_else else R.string.zuku_add_inside), row.depth) { adding = off to row.path }
                        } else {
                            StepRow(
                                step, row.depth, "${row.path.last() + 1}. ${ZukuCatalog.says(step, ZukuApps::knownLabel)}",
                                onEdit = { editing = Editing(off, row.path, step, isNew = false) },
                                onMove = { change(off, ZukuTree.move(steps(off), row.path, it)) },
                                onSkip = { change(off, ZukuTree.replace(steps(off), row.path, step.copy(skip = !step.skip))) },
                                onRemove = { change(off, ZukuTree.remove(steps(off), row.path)) }
                            )
                        }
                    }
                }
                item { AddRow(stringResource(R.string.zuku_add_step), 0) { adding = off to listOf(steps(off).size) } }
            } }
            if (off) {
                PillButtonQuiet(enabled = module.steps.isNotEmpty(), onClick = {
                    val (back, left) = ZukuCatalog.reverse(module.steps)
                    module = module.copy(undo = back)
                    missing = left
                }) { Text(stringResource(R.string.zuku_fill_undo)) }
                if (missing > 0) ZukuNote(stringResource(R.string.zuku_fill_undo_missing, missing))
            }
        }

        problems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(onClick = {
                problems = ZukuCodec.check(module)
                if (problems.isEmpty()) onSaved(Zuku.accept(module).id)
            }) { Text(stringResource(R.string.zuku_save)) }
            PillButtonQuiet(enabled = !testing && module.steps.isNotEmpty(), onClick = {
                problems = ZukuCodec.check(module.copy(name = "test", kind = ZukuKind.ACTION))
                if (problems.isNotEmpty()) return@PillButtonQuiet
                val stops = ZukuRunner.stopsShizuku(module.steps, context.packageName, Zuku.user)
                StopConfirmation.ask(if (stops) R.string.confirm_stop_message else null) {
                    testing = true
                    scope.launch { report = Zuku.trial(module.steps); testing = false }
                }
            }) { Text(stringResource(if (testing) R.string.zuku_testing else R.string.zuku_test)) }
            PillButtonQuiet(onClick = { asText = true }) { Text(stringResource(R.string.zuku_as_text)) }
        }
    }

    adding?.let { (off, path) ->
        // What was made for another module is a step like any other here.
        val made by produceState<List<ZukuStep>>(emptyList()) { value = withContext(Dispatchers.IO) { Zuku.made() } }
        val madeHelp = stringResource(R.string.zuku_made)
        ChooseDialog(
            stringResource(R.string.zuku_add_step),
            made.mapIndexed { index, it -> Triple("made:$index", ZukuCatalog.says(it, ZukuApps::knownLabel), madeHelp) } +
                ZukuCatalog.steps.map { Triple(it.id, it.title, it.help) },
            onDismiss = { adding = null }
        ) { id ->
            adding = null
            made.getOrNull(id.removePrefix("made:").toIntOrNull() ?: -1)?.let {
                editing = Editing(off, path, it, isNew = true)
                return@ChooseDialog
            }
            val fields = ZukuCatalog.step(id)!!.fields
            editing = Editing(off, path, ZukuStep(id, fields.filter { it.default.isNotEmpty() }.associate { it.key to it.default }), isNew = true)
        }
    }
    editing?.let { edit ->
        val type = ZukuCatalog.step(edit.step.type) ?: return@let
        FieldsDialog(
            type.title, type.help, { ZukuCatalog.fields(edit.step.copy(values = it)) }, edit.step.values, onDismiss = { editing = null },
            // An "if" asks only for what its check needs.
            shows = { field, values ->
                edit.step.type != "if" || when (field.key) {
                    "app" -> values["check"] == "app_open"
                    "value" -> values["check"] == "battery_below"
                    "says", "code" -> values["check"] == "script"
                    else -> true
                }
            },
            check = { type.check(edit.step.copy(values = it)) }
        ) { values ->
            val step = edit.step.copy(values = values)
            change(edit.off, if (edit.isNew) ZukuTree.insert(steps(edit.off), edit.path, step) else ZukuTree.replace(steps(edit.off), edit.path, step))
            editing = null
        }
    }
    if (addingTrigger) ChooseDialog(
        stringResource(R.string.zuku_add_trigger), ZukuCatalog.triggers.map { Triple(it.id, it.title, it.help) }, onDismiss = { addingTrigger = false }
    ) { id ->
        addingTrigger = false
        if (ZukuCatalog.trigger(id)!!.fields.isEmpty()) module = module.copy(triggers = module.triggers + ZukuTrigger(id))
        else trigger = null to ZukuTrigger(id)
    }
    trigger?.let { (index, it) ->
        val type = ZukuCatalog.trigger(it.type) ?: return@let
        FieldsDialog(type.title, type.help, { values -> ZukuCatalog.fields(it.copy(values = values)) }, it.values, onDismiss = { trigger = null }) { values ->
            val changed = it.copy(values = values)
            module = module.copy(triggers = if (index == null) module.triggers + changed else module.triggers.mapIndexed { at, old -> if (at == index) changed else old })
            trigger = null
        }
    }
    if (asText) TextDialog(module, onDismiss = { asText = false }) { module = it.copy(id = initial.id); asText = false }
    report?.let {
        AppAlertDialog(
            onDismissRequest = { report = null },
            title = { Text(stringResource(if (it.ok) R.string.zuku_test_ok else R.string.zuku_test_failed)) },
            text = {
                SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(it.text(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { PillButton(onClick = { report = null }) { Text(stringResource(android.R.string.ok)) } }
        )
    }
    if (leaving) AppAlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text(stringResource(R.string.zuku_leave_title)) },
        text = { Text(stringResource(R.string.zuku_leave_body)) },
        confirmButton = { PillButton(onClick = { leaving = false; onBack() }) { Text(stringResource(R.string.zuku_discard)) } },
        dismissButton = { PillButtonQuiet(onClick = { leaving = false }) { Text(stringResource(R.string.zuku_keep_editing)) } }
    )
}

@Composable
private fun AddRow(text: String, depth: Int, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp + 20.dp * depth, end = 16.dp, top = 14.dp, bottom = 14.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
) {
    Icon(Icons.Outlined.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun StepRow(
    step: ZukuStep, depth: Int, text: String,
    onEdit: () -> Unit, onMove: (Int) -> Unit, onSkip: () -> Unit, onRemove: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onEdit).padding(start = 16.dp + 20.dp * depth, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge,
            color = if (step.skip) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (step.skip) TextDecoration.LineThrough else null
        )
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.zuku_step_menu)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                listOf(
                    R.string.zuku_move_up to { onMove(-1) }, R.string.zuku_move_down to { onMove(1) },
                    (if (step.skip) R.string.zuku_unskip else R.string.zuku_skip) to onSkip, R.string.zuku_remove to onRemove
                ).forEach { (label, act) ->
                    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; act() })
                }
            }
        }
    }
}

@Composable
private fun ChooseDialog(title: String, choices: List<Triple<String, String, String>>, onDismiss: () -> Unit, onChoose: (String) -> Unit) = AppAlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(choices) { (id, name, help) ->
                Column(Modifier.fillMaxWidth().clickable { onChoose(id) }.padding(vertical = 10.dp)) {
                    Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(help, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    },
    confirmButton = {},
    dismissButton = { PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
)

@Composable
private fun FieldsDialog(
    title: String, help: String, asks: (Map<String, String>) -> List<ZukuField>, initial: Map<String, String>, onDismiss: () -> Unit,
    shows: (ZukuField, Map<String, String>) -> Boolean = { _, _ -> true },
    check: (Map<String, String>) -> String? = { null },
    onDone: (Map<String, String>) -> Unit
) {
    var values by remember { mutableStateOf(initial) }
    var problem by remember { mutableStateOf<String?>(null) }
    // A script brings fields of its own, and they change while its sentence is being written.
    val fields = asks(values)
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(help)
                fields.filter { shows(it, values) }.forEach { field ->
                    FieldInput(field, values) { values = if (it.isEmpty() && !field.required) values - field.key else values + (field.key to it) }
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            PillButton(onClick = {
                val kept = values.filterKeys { key -> fields.any { it.key == key && shows(it, values) } }
                // The path in front of a problem is for an AI. Here the field is in front of the person.
                problem = fields.filter { shows(it, values) }.firstNotNullOfOrNull { it.problem(kept, "") }?.removePrefix(".") ?: check(kept)
                if (problem == null) onDone(kept)
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldInput(field: ZukuField, values: Map<String, String>, onChange: (String) -> Unit) {
    val value = field.read(values)
    when (field.type) {
        ZukuFieldType.YES_NO -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            ExpressiveSwitch(checked = value == "true", onCheckedChange = { onChange(it.toString()) })
        }

        ZukuFieldType.CHOICE, ZukuFieldType.DAYS -> Column {
            Text(field.label, style = MaterialTheme.typography.labelLarge)
            val days = field.type == ZukuFieldType.DAYS
            val chosen = value.split(',').filter { it.isNotBlank() }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (days) ZukuCatalog.DAYS else field.choices).forEach { choice ->
                    FilterChip(
                        selected = if (days) choice in chosen else choice == value,
                        onClick = {
                            onChange(
                                if (!days) choice
                                else ZukuCatalog.DAYS.filter { (it in chosen) != (it == choice) }.joinToString(",")
                            )
                        },
                        label = { Text(ZukuCatalog.readable(choice)) }
                    )
                }
            }
            if (field.help.isNotEmpty() && days) Text(field.help, style = MaterialTheme.typography.bodySmall)
        }

        ZukuFieldType.APP -> {
            var choosing by remember { mutableStateOf(false) }
            PickRow(field.label, if (value.isEmpty()) stringResource(R.string.zuku_choose) else ZukuApps.knownLabel(value)) { choosing = true }
            if (choosing) {
                val apps by produceState<List<ZukuApps.App>>(emptyList()) { this.value = withContext(Dispatchers.IO) { ZukuApps.all(refresh = true) } }
                SearchDialog(field.label, apps.sortedBy { it.system }.map { it.id to it.label }, onDismiss = { choosing = false }) { choosing = false; onChange(it) }
            }
        }

        ZukuFieldType.PERMISSION -> {
            // An app can only be given what it asks for, so that is the list to choose from.
            val app = values["app"].orEmpty()
            if (field.key == "permission" && app.isNotEmpty()) {
                var choosing by remember { mutableStateOf(false) }
                PickRow(field.label, if (value.isEmpty()) stringResource(R.string.zuku_choose) else ZukuCatalog.readable(value)) { choosing = true }
                if (choosing) {
                    val names by produceState<List<String>>(emptyList(), app) { this.value = withContext(Dispatchers.IO) { ZukuApps.permissions(app).keys.sorted() } }
                    SearchDialog(field.label, names.map { it to ZukuCatalog.readable(it) }, onDismiss = { choosing = false }) { choosing = false; onChange(it) }
                }
            } else ZukuText(value, field.label, help = field.help, onChange = onChange)
        }

        else -> ZukuText(value, field.label, code = field.type == ZukuFieldType.CODE, help = field.help, onChange = onChange)
    }
}

@Composable
private fun PickRow(label: String, value: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp)) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SearchDialog(title: String, choices: List<Pair<String, String>>, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ZukuText(search, stringResource(R.string.zuku_search)) { search = it }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(choices.filter { it.first.contains(search, true) || it.second.contains(search, true) }) { (id, name) ->
                        Column(Modifier.fillMaxWidth().clickable { onChoose(id) }.padding(vertical = 8.dp)) {
                            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                            Text(id, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}

@Composable
internal fun ZukuText(
    value: String, label: String, code: Boolean = false, help: String = "", onChange: (String) -> Unit
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    supportingText = if (help.isEmpty()) null else { { Text(help) } },
    singleLine = false,
    minLines = if (code) 4 else 1,
    textStyle = if (code) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge,
    modifier = Modifier.fillMaxWidth().televisionTextInput(OutlinedTextFieldDefaults.shape)
)

/** The file itself, for whoever would sooner type, and the way to take a module to another phone. */
@Composable
private fun TextDialog(module: ZukuModule, onDismiss: () -> Unit, onDone: (ZukuModule) -> Unit) {
    var text by remember { mutableStateOf(ZukuCodec.encode(module)) }
    var problems by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(text) { problems = emptyList() }
    AppAlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.zuku_as_text)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ZukuText(text, "JSON", code = true) { text = it }
                problems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            PillButton(onClick = {
                try {
                    onDone(ZukuCodec.decode(text))
                } catch (e: ZukuFormatException) {
                    problems = e.problems
                }
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}
