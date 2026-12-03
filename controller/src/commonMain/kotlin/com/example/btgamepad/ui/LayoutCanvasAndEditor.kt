package com.example.btgamepad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.example.btgamepad.layout.*
import com.example.btgamepad.widgets.LocalFlickSpeed
import com.example.btgamepad.widgets.LocalMacros
import com.example.btgamepad.widgets.RenderGamepadWidget
import kotlin.math.roundToInt

/** Readable text fields on the dialogs' dark background */
internal val fieldColors: TextFieldColors
    @Composable get() = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedLabelColor = Color(0xFF81D4FA),
        unfocusedLabelColor = Color(0xFFB0B0C0)
    )

internal val chipColors: SelectableChipColors
    @Composable get() = FilterChipDefaults.filterChipColors(
        labelColor = Color(0xFFD0D0DC),
        selectedContainerColor = Color(0xFF2979FF),
        selectedLabelColor = Color.White
    )

/** What the canvas shows: its screen shape and size (dp and px), and the widgets as arranged for it */
private data class ShownLayout(val shape: ScreenShape, val canvas: DesignSize, val metrics: CanvasMetrics, val pxPerDp: Float, val widgets: List<WidgetConfig>)

@Composable
fun GamepadLayoutCanvas(
    layout: GamepadLayout,
    isEditMode: Boolean,
    aggregator: GamepadInputAggregator,
    repository: LayoutRepository,
    onExitEditMode: () -> Unit,
    onOpenLayoutManager: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedWidgetId by remember(layout.id, isEditMode) { mutableStateOf<String?>(null) }
    var editingWidget by remember { mutableStateOf<WidgetConfig?>(null) }
    var showAddWidgetDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showBindings by remember { mutableStateOf(false) }
    // Widgets while one is dragged or resized, until the saved layout comes back. One state per layout: drag
    // handlers outlive recompositions and must keep writing to the state being drawn
    var dragDraft by remember(layout.id) { mutableStateOf<List<WidgetConfig>?>(null) }
    // Set once the canvas is measured; edits are saved for its screen shape
    var shown by remember { mutableStateOf<ShownLayout?>(null) }
    // A drag places widgets on purpose; a settings change (size, stacking, a new widget) has new overlaps fitted away
    fun saveEdits(fitNew: Boolean = false, change: (List<WidgetConfig>) -> List<WidgetConfig>) {
        val current = shown ?: return
        var edited = change(current.widgets)
        if (fitNew) {
            edited = LayoutFit.fit(edited, current.metrics, current.pxPerDp, LayoutFit.overlapping(current.widgets, current.metrics))
        }
        repository.saveShapeEdits(layout.id, current.shape, edited, current.canvas)
    }
    val activeState by aggregator.state.collectAsState()
    val macros = repository.document.collectAsState().value.macros
    var showMacros by remember { mutableStateOf(false) }
    // Trying a widget's flick out: its unsaved settings play live on the canvas, with distance and speed beside it
    var trying by remember(layout.id) { mutableStateOf<WidgetConfig?>(null) }
    var lastFlick by remember { mutableStateOf<Float?>(null) }
    var editingTab by remember { mutableStateOf(0) }

    LaunchedEffect(layout.id, isEditMode) { aggregator.clearAll() }

    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditMode) {
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF191A24))
                        .border(1.5.dp, Color(0xFF2D3044), RoundedCornerShape(14.dp))
                        .pointerInput(Unit) { detectTapGestures { selectedWidgetId = null } }
                } else Modifier
            )
    ) {
        val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val metrics = CanvasMetrics(canvasW, canvasH)
        val refH = metrics.refH
        val shape = ScreenShape.of(canvasW, canvasH)
        val canvasDp = DesignSize(maxWidth.value, maxHeight.value)
        val arranged = remember(layout, canvasW, canvasH, density.density) { layout.widgetsFor(metrics, density.density) }
        val latestArranged by rememberUpdatedState(arranged)
        SideEffect { shown = ShownLayout(shape, canvasDp, metrics, density.density, arranged) }
        LaunchedEffect(arranged) { dragDraft = null }
        val draftWidgets = dragDraft ?: arranged

        if (isEditMode) {
            Canvas(Modifier.fillMaxSize()) {
                val step = 36.dp.toPx()
                var g = step
                while (g < size.width) { drawLine(Color(0xFF242636), Offset(g, 0f), Offset(g, size.height), 1f); g += step }
                g = step
                while (g < size.height) { drawLine(Color(0xFF242636), Offset(0f, g), Offset(size.width, g), 1f); g += step }
            }
        }

        draftWidgets.forEach { arrangedWidget ->
            key(arrangedWidget.id) {
                val tried = trying?.takeIf { it.id == arrangedWidget.id }
                val widget = tried ?: arrangedWidget
                val rect = metrics.rectOf(widget)
                val wPx = rect.width
                val hPx = rect.height
                val availX = (canvasW - wPx).coerceAtLeast(0f)
                val availY = (canvasH - hPx).coerceAtLeast(0f)
                val wDp = with(density) { wPx.toDp() }
                val hDp = with(density) { hPx.toDp() }
                val isSelected = isEditMode && selectedWidgetId == widget.id

                Box(
                    modifier = Modifier
                        .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                        .zIndex(if (isSelected) 5f else 1f)
                ) {
                    CompositionLocalProvider(LocalMacros provides macros, LocalFlickSpeed provides { lastFlick = it }) {
                        RenderGamepadWidget(widget, wDp, hDp, enabled = !isEditMode || tried != null, activeState = activeState, showFlickOutReach = isEditMode && trying == null) {
                            aggregator.updateWidget(widget.id, it)
                        }
                    }

                    if (isEditMode && trying == null) {
                        val cur by rememberUpdatedState(widget)
                        // Touch can send several moves per frame, before `cur` catches up: each gesture adds up its own moves
                        fun replace(updated: WidgetConfig) {
                            dragDraft = (dragDraft ?: latestArranged).map { if (it.id == updated.id) updated else it }
                        }
                        val commit = { saveEdits { dragDraft ?: it } }

                        Box(
                            modifier = Modifier
                                .size(wDp, hDp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(if (isSelected) 2.5.dp else 1.5.dp, if (isSelected) Color(0xFF00E5FF) else Color(0x8881D4FA), RoundedCornerShape(10.dp))
                                .background(if (isSelected) Color(0x2200E5FF) else Color(0x11FFFFFF))
                                .pointerInput(widget.id, availX, availY) {
                                    detectTapGestures { selectedWidgetId = cur.id }
                                }
                                .pointerInput(widget.id, availX, availY) {
                                    var start = cur
                                    var moved = Offset.Zero
                                    detectDragGestures(
                                        onDragStart = {
                                            selectedWidgetId = cur.id
                                            start = cur
                                            moved = Offset.Zero
                                        },
                                        onDrag = { change, d ->
                                            change.consume()
                                            moved += d
                                            var nx = start.x
                                            var ny = start.y
                                            if (availX > 1f) {
                                                nx = (start.x + moved.x / availX).coerceIn(0f, 1f)
                                            }
                                            if (availY > 1f) {
                                                ny = (start.y + moved.y / availY).coerceIn(0f, 1f)
                                            }
                                            replace(start.copy(x = nx, y = ny))
                                        },
                                        onDragEnd = commit,
                                        onDragCancel = commit
                                    )
                                }
                        )

                        if (isSelected) {
                            HandleBadge(
                                color = Color(0xFF00E5FF),
                                modifier = Modifier.align(Alignment.TopStart).offset((-6).dp, (-6).dp).clickable { editingWidget = cur }
                            ) { Icon(Icons.Default.Settings, "Configure", tint = Color.Black, modifier = Modifier.size(15.dp)) }

                            HandleBadge(
                                color = Color(0xFFE53935),
                                modifier = Modifier.align(Alignment.TopEnd).offset(6.dp, (-6).dp).clickable {
                                    aggregator.removeWidget(cur.id)
                                    repository.deleteWidget(layout.id, cur.id)
                                    selectedWidgetId = null
                                }
                            ) { Icon(Icons.Default.Close, "Delete", tint = Color.White, modifier = Modifier.size(15.dp)) }

                            HandleBadge(
                                color = Color(0xFFFFB300),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .offset(6.dp, 6.dp)
                                    .pointerInput(widget.id, refH) {
                                        var start = cur
                                        var moved = Offset.Zero
                                        detectDragGestures(
                                            onDragStart = {
                                                start = cur
                                                moved = Offset.Zero
                                            },
                                            onDrag = { change, d ->
                                                change.consume()
                                                moved += d
                                                val dW = moved.x / refH
                                                val dH = moved.y / refH
                                                if (start.keepsSquareAspect()) {
                                                    val s = start.heightRatio + (dW + dH) * 0.5f
                                                    replace(start.copy(widthRatio = s, heightRatio = s).clamped())
                                                    return@detectDragGestures
                                                }
                                                replace(start.copy(widthRatio = start.widthRatio + dW, heightRatio = start.heightRatio + dH).clamped())
                                            },
                                            onDragEnd = commit,
                                            onDragCancel = commit
                                        )
                                    }
                            ) { Text("↘", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }

        if (isEditMode && draftWidgets.isEmpty()) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Layout is empty", color = Color(0xFFB0B0C0), fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Button(onClick = { showAddWidgetDialog = true }) { Text("+ Add Widget") }
            }
        }

        trying?.let { tried ->
            FlickOutTuningPopup(
                tried,
                metrics.rectOf(tried),
                lastFlick,
                onChange = { trying = it },
                onBack = {
                    editingTab = 1
                    editingWidget = tried
                    trying = null
                }
            )
        }

        if (isEditMode && trying == null) {
            ShapeBar(layout, shape, Modifier.align(Alignment.BottomCenter).padding(bottom = 46.dp).zIndex(20f),
                onMakeMain = { repository.makeMainDesign(layout.id, shape, arranged, canvasDp) },
                onAutoFit = { repository.autoFitShape(layout.id, shape) }
            )
            Surface(
                color = Color(0xEE1E1E2B),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, Color(0xFF00E5FF)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).zIndex(20f)
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Editing: ${layout.name}", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    EditorChip("+ Add", Color(0xFF2979FF), Color.White) { showAddWidgetDialog = true }
                    EditorChip("↺ Reset", Color(0xFF3A3A50), Color(0xFFFFD54F)) { showResetConfirm = true }
                    EditorChip("Keys & Motion", Color(0xFF3A3A50), Color.White) { showBindings = true }
                    EditorChip("Macros", Color(0xFF3A3A50), Color(0xFF26C6DA)) { showMacros = true }
                    EditorChip("Layouts", Color(0xFF3A3A50), Color.White) { onOpenLayoutManager() }
                    EditorChip("✓ Done", Color(0xFF00C853), Color.White) { selectedWidgetId = null; onExitEditMode() }
                }
            }
        }
    }

    if (showMacros) {
        MacroLibraryDialog(macros, repository::saveMacro, repository::deleteMacro) { showMacros = false }
    }

    if (showBindings) {
        InputBindingsDialog(layout = layout, repository = repository, onDismiss = { showBindings = false })
    }

    if (showAddWidgetDialog) {
        ModalShell("Add Gamepad Widget", onDismiss = { showAddWidgetDialog = false }) {
            WidgetType.entries.forEach { type ->
                Surface(
                    color = Color(0xFF2B2C3C),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF3C3E54)),
                    modifier = Modifier.fillMaxWidth().clickable {
                        val nw = DefaultLayouts.createTemplateWidget(type)
                        saveEdits(fitNew = true) { it + nw }
                        selectedWidgetId = nw.id
                        showAddWidgetDialog = false
                        editingWidget = nw
                    }
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(type.displayName, color = Color(0xFF00E5FF), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(type.description, color = Color(0xFFB0B0C0), fontSize = 11.sp)
                    }
                }
            }
        }
    }

    editingWidget?.let { target ->
        WidgetConfigDialog(
            widget = target,
            macros = macros,
            onSaveMacro = repository::saveMacro,
            onDismiss = {
                editingWidget = null
                editingTab = 0
            },
            startTab = editingTab,
            onTry = { draft ->
                lastFlick = null
                trying = draft
                editingWidget = null
                editingTab = 0
            },
            onSave = { updated ->
                editingTab = 0
                saveEdits(fitNew = true) { widgets -> widgets.map { if (it.id == updated.id) updated else it } }
                editingWidget = null
            },
            onDelete = {
                aggregator.removeWidget(target.id)
                repository.deleteWidget(layout.id, target.id)
                selectedWidgetId = null; editingWidget = null
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = Color(0xFF22222E),
            title = { Text("Reset \"${layout.name}\"?", color = Color.White) },
            text = { Text("Restore all widgets in \"${layout.name}\" back to the default layout.", color = Color(0xFFDDDDDD), fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        repository.resetLayoutToDefault(layout.id)
                        selectedWidgetId = null; showResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) { Text("Reset", color = Color.White) }
            },
            dismissButton = { TextButton(onClick = { showResetConfirm = false }) { Text("Cancel", color = Color.LightGray) } }
        )
    }
}

/** Edit mode: which screen shape this is, whether it's the main design, adjusted or fitted, and the actions for it */
@Composable
private fun ShapeBar(layout: GamepadLayout, shape: ScreenShape, modifier: Modifier, onMakeMain: () -> Unit, onAutoFit: () -> Unit) {
    val isMain = layout.mainShape == shape
    val adjusted = shape in layout.shapes
    var status = "Auto-fitted for ${shape.displayName}"
    if (adjusted) {
        status = "Adjusted for ${shape.displayName}"
    }
    if (isMain) {
        status = "Main design · ${shape.displayName}"
    }
    var note = "Changes here only apply to ${shape.displayName}"
    if (isMain) {
        note = "Other screen shapes fit themselves to this one"
    }
    layout.mainShape?.takeIf { !isMain }?.let { note = "$note · main design: ${it.displayName}" }
    Surface(
        color = Color(0xEE1E1E2B),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF3C3E54)),
        modifier = modifier
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text(status, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text(note, color = Color(0xFFB0B0C0), fontSize = 9.sp)
            }
            if (!isMain) {
                EditorChip("Make main design", Color(0xFF3A3A50), Color(0xFFFFD54F), onMakeMain)
            }
            if (adjusted) {
                EditorChip("Reset to auto-fit", Color(0xFF3A3A50), Color.White, onAutoFit)
            }
        }
    }
}

@Composable
private fun HandleBadge(color: Color, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier.size(26.dp).clip(CircleShape).background(color).border(1.5.dp, Color(0xFF16161D), CircleShape),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
internal fun EditorChip(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Surface(color = bg, shape = RoundedCornerShape(12.dp), modifier = Modifier.clickable(onClick = onClick)) {
        Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}

@Composable
internal fun ModalShell(
    title: String,
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF22222E),
            border = BorderStroke(1.dp, Color(0xFF3E3E56)),
            modifier = Modifier.fillMaxWidth()
        ) {
            val colMod = Modifier.padding(16.dp).let { if (scrollable) it.verticalScroll(rememberScrollState()) else it.heightIn(max = 390.dp) }
            Column(modifier = colMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        headerAction?.invoke()
                        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, "Close", tint = Color.LightGray)
                        }
                    }
                }
                content()
            }
        }
    }
}

@Composable
private fun ModeOptionCards(
    selected: TouchInputMode,
    subtitle: (TouchInputMode) -> String,
    title: (TouchInputMode) -> String = { it.displayName },
    onSelect: (TouchInputMode) -> Unit
) = OptionCards("Interaction Mode", TouchInputMode.entries, selected, title, subtitle, onSelect = onSelect)

/** One card per option, side by side; [picture] draws something above each card's title */
@Composable
internal fun <T> OptionCards(
    heading: String,
    options: List<T>,
    selected: T,
    title: (T) -> String,
    subtitle: (T) -> String,
    picture: (@Composable (option: T, on: Boolean) -> Unit)? = null,
    onSelect: (T) -> Unit
) {
    Text(heading, color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            val on = selected == option
            Surface(
                color = if (on) Color(0xFF2979FF) else Color(0xFF2E2E3E),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (on) Color(0xFF82B1FF) else Color(0xFF45455D)),
                modifier = Modifier.weight(1f).clickable { onSelect(option) }
            ) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    picture?.invoke(option, on)
                    Text(title(option), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(subtitle(option), color = Color(0xFFD0D0E0), fontSize = 10.sp)
                }
            }
        }
    }
}

/** Response curve for widgets with analog values (sticks, sliding triggers) */
@Composable
private fun CurveSettings(draft: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    OptionCards("Response Curve", AnalogCurve.entries, draft.curve, { it.displayName }, { it.description }, { curve, on -> CurveGraph(draft.copy(curve = curve)::analogOutput, on) }) {
        onChange(draft.copy(curve = it))
    }
    if (draft.curve != AnalogCurve.CURVE) {
        return
    }
    RatioSlider("Full at", draft.curveReach, WidgetConfig.CURVE_REACH_RANGE) { onChange(draft.copy(curveReach = it).clamped()) }
    Text("How far you push before it sends 100%", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    val exponent = (draft.curveExponent * 10f).roundToInt() / 10f
    RatioSlider("Exponent", draft.curveExponent, WidgetConfig.CURVE_EXPONENT_RANGE, "$exponent") { onChange(draft.copy(curveExponent = it).clamped()) }
    Text("The curve's shape: 1 is straight, 2 is squared (finer center), below 1 rises quickly", color = Color(0xFFB0B0C0), fontSize = 10.sp)
}

/** The curve as a graph: how far the stick is pushed (left to right) against what it sends (bottom to top) */
@Composable
private fun CurveGraph(output: (Float) -> Float, on: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(40.dp)) {
        val w = size.width
        val h = size.height
        drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, h), Offset(w, h), 1.dp.toPx())
        drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, 0f), Offset(0f, h), 1.dp.toPx())
        drawLine(Color.White.copy(alpha = 0.12f), Offset(0f, h), Offset(w, 0f), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        val path = Path().apply {
            moveTo(0f, h)
            for (i in 1..40) {
                val t = i / 40f
                lineTo(t * w, h - output(t) * h)
            }
        }
        drawPath(path, if (on) Color.White else Color(0xFF82B1FF), style = Stroke(2.dp.toPx()))
    }
}

@Composable
internal fun RatioSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String = "${(value * 100).roundToInt()}%",
    onChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.width(58.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f).height(26.dp))
        Text(valueText, color = Color.White, fontSize = 11.sp)
    }
}

/** Deadzone and 2-clicks & hold action, shared by every widget with glide gestures */
@Composable
private fun GlideSettings(draft: WidgetConfig, macros: List<Macro>, onChange: (WidgetConfig) -> Unit, onPickDoubleTap: () -> Unit) {
    RatioSlider("Deadzone", draft.deadzone, 0f..WidgetConfig.MAX_DEADZONE) { onChange(draft.copy(deadzone = it).clamped()) }
    Text("How far to move before an input registers", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    Text("2-Clicks & Hold Action", color = Color(0xFFFFD54F), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Text("Tap, then tap again and hold to press this input; it stays pressed while you keep sliding.", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    OutlinedButton(onClick = onPickDoubleTap, modifier = Modifier.fillMaxWidth()) {
        Text(draft.doubleTapAction?.displayName(macros) ?: "None (Disabled)", color = Color.White, fontSize = 12.sp)
    }
}

@Composable
fun WidgetConfigDialog(
    widget: WidgetConfig,
    macros: List<Macro>,
    onSaveMacro: (Macro) -> Unit,
    onDismiss: () -> Unit,
    onSave: (WidgetConfig) -> Unit,
    onDelete: () -> Unit,
    // Opens on the flick out tab (back from trying it)
    startTab: Int = 0,
    // Leaves the dialog to try the draft's flick out on the controller
    onTry: (WidgetConfig) -> Unit = {}
) {
    var draft by remember(widget) { mutableStateOf(widget) }
    // Which of the widget's buttons (pad button, D-pad direction, slider end) is being assigned
    var pickingSlot by remember { mutableStateOf<Int?>(null) }
    var pickingSingle by remember { mutableStateOf(false) }
    var pickingDbl by remember { mutableStateOf(false) }
    var pickingFlickOut by remember { mutableStateOf<Int?>(null) }
    var tab by remember(widget) { mutableStateOf(startTab) }
    // Turning flick out off and on again within the dialog brings its sections back
    var lastFlickOut by remember(widget) { mutableStateOf(widget.flickOut ?: FlickOut().clamped(widget.flickOutSections())) }

    ModalShell("Configure ${draft.type.displayName}", onDismiss = onDismiss) {
        // Flick out has its own tab, for widgets with glide gestures
        val showsFlickOut = draft.usesGlideGestures()
        if (showsFlickOut) {
            ConfigTabs(listOf("General", "Flick Out"), tab) { tab = it }
        }
        if (showsFlickOut && tab == 1) {
            FlickOutSettings(draft, lastFlickOut, macros, { next ->
                draft = next
                next.flickOut?.let { lastFlickOut = it }
            }, onTry = { onTry(draft) }) { pickingFlickOut = it }
        }
        if (!showsFlickOut || tab == 0) {
            when (draft.type) {
                WidgetType.SINGLE_BUTTON -> {
                    Text("Shape", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ButtonShape.entries.forEach { s ->
                            FilterChip(
                                selected = draft.shape == s,
                                onClick = {
                                    val nextW = when {
                                        s == ButtonShape.RECTANGLE && draft.widthRatio == draft.heightRatio -> (draft.heightRatio * 1.8f).coerceAtMost(0.9f)
                                        s != ButtonShape.RECTANGLE -> draft.heightRatio
                                        else -> draft.widthRatio
                                    }
                                    draft = draft.copy(shape = s, widthRatio = nextW).clamped()
                                },
                                label = { Text(s.displayName, fontSize = 11.sp) },
                                colors = chipColors
                            )
                        }
                    }
                    Text("Assigned Button", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = { pickingSingle = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(draft.input?.displayName(macros) ?: "Select Input", color = Color.White, fontSize = 12.sp)
                    }
                    OutlinedTextField(draft.label, { draft = draft.copy(label = it) }, label = { Text("Centered Label (optional)") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
                }

                WidgetType.BUTTON_PAD -> {
                    ModeOptionCards(draft.mode, { it.description }) { draft = draft.copy(mode = it) }
                    SectionTitle("Shape")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(false to "Square", true to "Circle").forEach { (round, name) ->
                            FilterChip(selected = draft.round == round, onClick = { draft = draft.copy(round = round) }, label = { Text(name, fontSize = 11.sp) }, colors = chipColors)
                        }
                    }
                    SectionTitle("Buttons")
                    ButtonPadPreview(
                        draft,
                        macros,
                        onPick = { pickingSlot = it },
                        onRotate = { steps -> draft = draft.copy(rotation = draft.rotation + steps * WidgetConfig.rotationStep(draft.buttons.size)).clamped() },
                        onCount = { count -> draft = withButtonCount(draft, count) }
                    )
                    draft.buttons.forEachIndexed { i, input -> InputRow(slotTitle(draft, i), input?.displayName(macros)) { pickingSlot = i } }
                }

                WidgetType.DPAD -> {
                    ModeOptionCards(draft.mode, { it.description }) { draft = draft.copy(mode = it) }
                    SwitchRow("8 Directions", "8 equal zones; diagonals press 2 inputs", draft.eightWay) { draft = draft.copy(eightWay = it) }
                    SectionTitle("Directions (max 2 neighbours at once)")
                    draft.buttons.forEachIndexed { i, input -> InputRow(slotTitle(draft, i), input?.displayName(macros)) { pickingSlot = i } }
                }

                WidgetType.ANALOG_STICK -> {
                    Text("Analog Stick Side", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StickSide.entries.forEach { side ->
                            FilterChip(
                                selected = draft.stickSide == side,
                                onClick = {
                                    val autoLbl = if (draft.label in listOf("", "LS", "RS")) (if (side == StickSide.LEFT) "LS" else "RS") else draft.label
                                    draft = draft.copy(stickSide = side, label = autoLbl)
                                },
                                label = { Text(side.displayName, fontSize = 11.sp) },
                                colors = chipColors
                            )
                        }
                    }
                    OutlinedTextField(draft.label, { draft = draft.copy(label = it) }, label = { Text("Stick Label") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
                    ModeOptionCards(
                        draft.mode,
                        subtitle = { if (it == TouchInputMode.GLIDE) "The stick centers wherever your thumb lands" else "The stick's center stays where it's drawn" },
                        title = { if (it == TouchInputMode.GLIDE) "Glide" else "Fixed" }
                    ) { draft = draft.copy(mode = it) }
                }

                WidgetType.TWO_WAY_SLIDER -> {
                    SectionTitle("Inputs")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SLIDER_PRESETS.forEach { pair ->
                            FilterChip(
                                selected = draft.buttons == pair,
                                onClick = { draft = draft.copy(buttons = pair) },
                                label = { Text(pair.joinToString(" / ") { it.shortLabel(macros) }, fontSize = 11.sp) },
                                colors = chipColors
                            )
                        }
                    }
                    draft.buttons.forEachIndexed { i, input -> InputRow(slotTitle(draft, i), input?.displayName(macros)) { pickingSlot = i } }
                    SectionTitle("Layout")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(false to "Side by side", true to "Stacked").forEach { (vertical, name) ->
                            FilterChip(
                                selected = draft.vertical == vertical,
                                onClick = {
                                    if (draft.vertical != vertical) {
                                        // Turn the widget a quarter: its long side follows the inputs
                                        draft = draft.copy(vertical = vertical, widthRatio = draft.heightRatio, heightRatio = draft.widthRatio).clamped()
                                    }
                                },
                                label = { Text(name, fontSize = 11.sp) },
                                colors = chipColors
                            )
                        }
                    }
                    ModeOptionCards(draft.mode, { if (it == TouchInputMode.GLIDE) "Slide toward an end to press it; triggers pull 0–100%" else "Tap a half to press it" }) {
                        draft = draft.copy(mode = it)
                    }
                }
            }

            if (draft.hasAnalogOutput()) {
                CurveSettings(draft) { draft = it }
            }

            var toggleHint = "A tap keeps the button pressed until the next tap releases it"
            if (draft.holdsLastValue()) {
                toggleHint = "What you leave pressed (a stick's tilt, a trigger's %) stays until the next touch"
            }
            SwitchRow("Toggle", toggleHint, draft.toggle) { draft = draft.copy(toggle = it) }
            if (draft.toggle) {
                SecondsSetting("Auto-release", draft.toggleTimeout) { draft = draft.copy(toggleTimeout = it).clamped() }
                var releaseHint = "Lets go of what toggle holds after this many seconds"
                if (draft.toggleTimeout <= 0f) {
                    releaseHint = "Off: what toggle holds stays until the next touch"
                }
                Text(releaseHint, color = Color(0xFFB0B0C0), fontSize = 10.sp)
            }

            if (draft.usesGlideGestures()) {
                GlideSettings(draft, macros, { draft = it }) { pickingDbl = true }
            }

            Text("Size", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            val (widthRange, heightRange) = draft.sizeRanges()
            if (draft.keepsSquareAspect()) {
                RatioSlider("Scale", draft.heightRatio, heightRange) { draft = draft.copy(widthRatio = it, heightRatio = it).clamped() }
            } else {
                RatioSlider("Width", draft.widthRatio, widthRange) { draft = draft.copy(widthRatio = it).clamped() }
                RatioSlider("Height", draft.heightRatio, heightRange) { draft = draft.copy(heightRatio = it).clamped() }
            }

        }

        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            TextButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, null, tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Delete", color = Color(0xFFEF5350))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text("Cancel", color = Color.LightGray) }
                Button(onClick = { onSave(draft.clamped()) }) { Text("Save") }
            }
        }
    }

    if (pickingSingle) {
        ActionPickerDialog("Select Button Input", false, draft.input, macros, onSaveMacro, { pickingSingle = false }) { chosen ->
            if (chosen != null) {
                // The label follows the input (or macro name) unless it was changed by hand
                val prev = draft.input?.shortLabel(macros) ?: ""
                val lbl = if (draft.label.isBlank() || draft.label == prev) chosen.shortLabel(macros) else draft.label
                draft = draft.copy(input = chosen, label = lbl)
            }
            pickingSingle = false
        }
    }

    if (pickingDbl) {
        ActionPickerDialog("2-Clicks & Hold Action", true, draft.doubleTapAction, macros, onSaveMacro, { pickingDbl = false }) {
            draft = draft.copy(doubleTapAction = it); pickingDbl = false
        }
    }

    pickingFlickOut?.let { slot ->
        val flickOut = draft.flickOut ?: return@let
        ActionPickerDialog("Flick Out: ${flickOutSlotTitle(draft, slot)}", true, flickOut.actions[slot], macros, onSaveMacro, { pickingFlickOut = null }) { chosen ->
            val actions = flickOut.actions.mapIndexed { i, action -> if (i == slot) chosen else action }
            draft = draft.copy(flickOut = flickOut.copy(actions = actions))
            lastFlickOut = draft.flickOut!!
            pickingFlickOut = null
        }
    }

    pickingSlot?.let { slot ->
        // Only D-pad directions may be left empty, as long as one stays assigned
        val others = draft.buttons.filterIndexed { i, input -> i != slot && input != null }
        ActionPickerDialog(
            "Assign ${slotTitle(draft, slot)}",
            allowNone = draft.type == WidgetType.DPAD && others.isNotEmpty(),
            current = draft.buttons[slot],
            macros = macros,
            onSaveMacro = onSaveMacro,
            onDismiss = { pickingSlot = null }
        ) { chosen ->
            draft = draft.copy(buttons = draft.buttons.mapIndexed { i, input -> if (i == slot) chosen else input })
            pickingSlot = null
        }
    }
}

private val SLIDER_PRESETS = listOf(
    listOf(GamepadInput.LT, GamepadInput.LB),
    listOf(GamepadInput.RB, GamepadInput.RT),
    listOf(GamepadInput.LT, GamepadInput.RT),
    listOf(GamepadInput.LB, GamepadInput.RB)
).map { pair -> pair.map { it.action } }

private fun slotTitle(widget: WidgetConfig, index: Int): String = when (widget.type) {
    WidgetType.DPAD -> listOf("Up", "Right", "Down", "Left")[index]
    WidgetType.TWO_WAY_SLIDER -> {
        if (widget.vertical) {
            return listOf("Top end", "Bottom end")[index]
        }
        listOf("Left end", "Right end")[index]
    }
    else -> "Button ${index + 1}"
}

/** A button pad with one more (the next unused input) or one fewer button; the rotation snaps to the new steps */
private fun withButtonCount(widget: WidgetConfig, count: Int): WidgetConfig {
    var buttons = widget.buttons.take(count)
    while (buttons.size < count) {
        buttons = buttons + GamepadInput.entries.first { it.action !in buttons }.action
    }
    val step = WidgetConfig.rotationStep(count)
    return widget.copy(buttons = buttons, rotation = (widget.rotation / step).roundToInt() * step).clamped()
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (checked) Color(0xFF1F3354) else Color(0xFF2B2C3C))
            .border(1.dp, if (checked) Color(0xFF82B1FF) else Color(0xFF45455D), RoundedCornerShape(10.dp))
            .clickable { onChange(!checked) }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Color(0xFFB0B0C0), fontSize = 10.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A number of seconds: a 0–5 s slider, or any number typed in (toggle's auto-release, a flick out's hold) */
@Composable
internal fun SecondsSetting(label: String, seconds: Float, onChange: (Float) -> Unit) {
    var text by remember { mutableStateOf(secondsText(seconds)) }
    // The slider rewrites the field; what's being typed stays as typed
    LaunchedEffect(seconds) {
        if (text.toFloatOrNull() != seconds) {
            text = secondsText(seconds)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.LightGray, fontSize = 11.sp)
        Slider(
            value = seconds.coerceIn(0f, 5f),
            onValueChange = { onChange((it * 10f).roundToInt() / 10f) },
            valueRange = 0f..5f,
            modifier = Modifier.weight(1f).height(26.dp)
        )
        OutlinedTextField(
            text,
            { typed ->
                text = typed
                typed.toFloatOrNull()?.takeIf { it >= 0f }?.let(onChange)
            },
            singleLine = true,
            suffix = { Text("s", color = Color.LightGray) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = fieldColors,
            textStyle = LocalTextStyle.current.copy(fontSize = 13.sp),
            modifier = Modifier.width(84.dp)
        )
    }
}

private fun secondsText(seconds: Float): String {
    if (seconds % 1f == 0f) {
        return "${seconds.toInt()}"
    }
    return "$seconds"
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun InputRow(title: String, assigned: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF2B2C3C)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color(0xFFB0B0C0), fontSize = 12.sp)
        Text(assigned ?: "Empty (Unassigned)", color = if (assigned != null) Color.White else Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

internal fun degrees(value: Float): String {
    if (value % 1f == 0f) {
        return "${value.toInt()}°"
    }
    return "${(value * 10f).roundToInt() / 10f}°"
}

/** The pad as it will look: tap a button to change it, turn it in steps, add or remove buttons */
@Composable
private fun ButtonPadPreview(widget: WidgetConfig, macros: List<Macro>, onPick: (Int) -> Unit, onRotate: (Int) -> Unit, onCount: (Int) -> Unit) {
    val count = widget.buttons.size
    val angle = degrees(widget.rotation)
    val step = degrees(WidgetConfig.rotationStep(count))
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) {
                EditorChip("−$step", Color(0xFF3A3A50), Color.White) { onRotate(-1) }
            }
            Box(
                Modifier.size(150.dp).pointerInput(widget.buttons, widget.rotation) {
                    detectTapGestures { pos ->
                        val c = size.width / 2f
                        PadSlices.nearest(pos.x - c, pos.y - c, widget.buttons, widget.rotation, 0f)?.let(onPick)
                    }
                }
            ) {
                CompositionLocalProvider(LocalMacros provides macros) {
                    RenderGamepadWidget(widget, 150.dp, 150.dp, enabled = false) {}
                }
            }
            if (count > 1) {
                EditorChip("+$step", Color(0xFF3A3A50), Color.White) { onRotate(1) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) {
                EditorChip("−", Color(0xFF3A3A50), Color.White) { onCount(count - 1) }
            }
            Text("$count ${if (count == 1) "button" else "buttons"} · $angle", color = Color.White, fontSize = 12.sp)
            if (count < WidgetConfig.MAX_PAD_BUTTONS) {
                EditorChip("+", Color(0xFF3A3A50), Color.White) { onCount(count + 1) }
            }
        }
        Text("Tap a button in the circle to change it", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    }
}

@Composable
fun InputPickerDialog(
    title: String,
    allowNone: Boolean,
    current: GamepadInput?,
    onDismiss: () -> Unit,
    onSelect: (GamepadInput?) -> Unit
) {
    ModalShell(title, onDismiss = onDismiss, scrollable = false) {
        LazyColumn(modifier = Modifier.heightIn(max = 310.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (allowNone) {
                item { PickerRow("None (Unassigned)", "", Color.White, current == null) { onSelect(null) } }
            }
            items(GamepadInput.entries) { item ->
                PickerRow(item.displayName, item.shortLabel, Color(item.defaultColorHex), item == current) { onSelect(item) }
            }
        }
    }
}

fun formatHapticScale(scale: Float): String {
    if (scale <= 0.05f) return "Off"
    val rounded = (scale * 2f).roundToInt() / 2f
    val label = if (rounded % 1f == 0f) "${rounded.toInt()}x" else "${rounded}x"
    return "$label (${(rounded * 10f).roundToInt()} ms)"
}

@Composable
fun HapticScaleSlider(scale: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Input Vibration", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(formatHapticScale(scale), color = Color.White, fontSize = 11.sp)
        }
        Slider(
            value = scale.coerceIn(0f, LayoutsDocument.MAX_HAPTIC_SCALE),
            onValueChange = onChange,
            valueRange = 0f..LayoutsDocument.MAX_HAPTIC_SCALE,
            steps = 15,
            modifier = Modifier.height(28.dp)
        )
    }
}

/** A layout's sync status with the PC, and Commit / Resync where they apply */
@Composable
private fun LayoutSyncRow(sync: LayoutSyncUi, layout: GamepadLayout, onConfirm: (Triple<String, String, () -> Unit>) -> Unit) {
    // Read here (list items recompose on their own) so the status follows commits and the PC's updates
    sync.revision.value
    val status = sync.status(layout.id)
    val (text, color) = when (status) {
        LayoutSyncStatus.SYNCED -> return
        LayoutSyncStatus.CHANGED_HERE -> "Changed on this device" to Color(0xFFFFD54F)
        LayoutSyncStatus.UPDATE_AVAILABLE -> "Changed here · the PC has a newer version" to Color(0xFF00E5FF)
        LayoutSyncStatus.ONLY_HERE -> "Only on this device" to Color(0xFFA0A5BE)
    }
    Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    if (sync.autoCommit) {
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SyncChip("Commit") {
            if (status != LayoutSyncStatus.UPDATE_AVAILABLE) {
                sync.commit(layout.id)
                return@SyncChip
            }
            onConfirm(Triple(
                "Commit “${layout.name}”?",
                "The PC has a newer version of this layout. Committing replaces the PC's version with yours; devices that haven't changed this layout get yours too.",
                { sync.commit(layout.id) }
            ))
        }
        if (status == LayoutSyncStatus.UPDATE_AVAILABLE) {
            SyncChip("Resync") {
                onConfirm(Triple(
                    "Resync “${layout.name}”?",
                    "This takes the PC's version. Your changes to this layout on this device will be lost.",
                    { sync.resync(layout.id) }
                ))
            }
        }
    }
}

@Composable
private fun SyncChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(top = 3.dp)
            .clip(RoundedCornerShape(6.dp))
            .border(1.dp, Color(0xFF3E4058), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun LayoutManagerDialog(
    repository: LayoutRepository,
    onDismiss: () -> Unit,
    onEnterEditMode: () -> Unit,
    // Web clients sharing layouts with a PC: per-layout commit/resync; null on Android (layouts are local)
    sync: LayoutSyncUi? = null
) {
    val doc by repository.document.collectAsState()
    var showNew by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<GamepadLayout?>(null) }
    // Title, message and action of a pending confirmation
    var confirm by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }

    ModalShell(
        title = "Controller Layouts",
        onDismiss = onDismiss,
        scrollable = false,
        headerAction = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (sync != null) {
                    OutlinedButton(onClick = { sync.refresh() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp), modifier = Modifier.height(30.dp)) {
                        Text("Refresh", fontSize = 11.sp, color = Color.White)
                    }
                }
                Button(onClick = { showNew = true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp), modifier = Modifier.height(30.dp)) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New", fontSize = 11.sp)
                }
            }
        }
    ) {
        LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(doc.layouts, key = { it.id }) { item ->
                val isActive = item.id == doc.activeLayoutId
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (isActive) Color(0xFF283556) else Color(0xFF2B2C3B))
                        .border(1.dp, if (isActive) Color(0xFF00E5FF) else Color(0xFF3A3C50), RoundedCornerShape(10.dp))
                        .clickable { repository.selectLayout(item.id) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        RadioButton(selected = isActive, onClick = { repository.selectLayout(item.id) }, modifier = Modifier.size(20.dp))
                        Column {
                            Text(item.name, color = Color.White, fontSize = 13.sp, fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium)
                            Text("${item.widgets.size} widgets", color = Color(0xFFA0A5BE), fontSize = 10.sp)
                            if (sync != null) {
                                LayoutSyncRow(sync, item) { confirm = it }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ repository.selectLayout(item.id); onDismiss(); onEnterEditMode() }, Modifier.size(30.dp)) {
                            Icon(Icons.Default.Edit, "Edit widgets", tint = Color(0xFF00E5FF), modifier = Modifier.size(16.dp))
                        }
                        IconButton({ renaming = item }, Modifier.size(30.dp)) {
                            Text("Aa", color = Color(0xFF81D4FA), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        IconButton({ repository.resetLayoutToDefault(item.id) }, Modifier.size(30.dp)) {
                            Icon(Icons.Default.Refresh, "Reset", tint = Color(0xFFFFD54F), modifier = Modifier.size(16.dp))
                        }
                        IconButton({ repository.deleteLayout(item.id) }, Modifier.size(30.dp)) {
                            Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        HapticScaleSlider(
            scale = doc.hapticScale,
            onChange = { repository.setHapticScale(it) },
            modifier = Modifier.padding(top = 4.dp)
        )
        if (sync != null) {
            val note = when (sync.autoCommit) {
                true -> "Every change is saved to the PC right away."
                false -> "Changes stay on this device until you commit them. Layouts you haven't changed follow the PC."
            }
            Text(note, color = Color(0xFFA0A5BE), fontSize = 10.sp)
        }
    }

    confirm?.let { (title, message, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = Color(0xFF22222E),
            title = { Text(title, color = Color.White) },
            text = { Text(message, color = Color.LightGray) },
            confirmButton = { TextButton({ action(); confirm = null }) { Text("Continue") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } }
        )
    }

    if (showNew) {
        var name by remember { mutableStateOf("") }
        var blank by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showNew = false },
            containerColor = Color(0xFF22222E),
            title = { Text("New Layout", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Layout Name (e.g. FPS, Racing)") }, singleLine = true, colors = fieldColors)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = blank, onCheckedChange = { blank = it })
                        Text("Start with blank screen", color = Color.LightGray, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (blank) repository.addEmptyLayout(name) else repository.addLayout(name, doc.activeLayoutId)
                    showNew = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showNew = false }) { Text("Cancel") } }
        )
    }

    renaming?.let { target ->
        var newName by remember(target) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Color(0xFF22222E),
            title = { Text("Rename Layout", color = Color.White) },
            text = { OutlinedTextField(newName, { newName = it }, label = { Text("Layout Name") }, singleLine = true, colors = fieldColors) },
            confirmButton = { Button(onClick = { repository.renameLayout(target.id, newName); renaming = null }) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
    }
}
