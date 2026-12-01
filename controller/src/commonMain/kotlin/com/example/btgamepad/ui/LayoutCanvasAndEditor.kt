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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.example.btgamepad.layout.*
import com.example.btgamepad.widgets.RenderGamepadWidget
import kotlin.math.roundToInt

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
    var draftWidgets by remember(layout.id, layout.widgets) { mutableStateOf(layout.widgets) }
    val activeState by aggregator.state.collectAsState()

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
        val refH = minOf(canvasH, canvasW / 2.25f).coerceAtLeast(1f)

        if (isEditMode) {
            Canvas(Modifier.fillMaxSize()) {
                val step = 36.dp.toPx()
                var g = step
                while (g < size.width) { drawLine(Color(0xFF242636), Offset(g, 0f), Offset(g, size.height), 1f); g += step }
                g = step
                while (g < size.height) { drawLine(Color(0xFF242636), Offset(0f, g), Offset(size.width, g), 1f); g += step }
            }
        }

        draftWidgets.forEach { widget ->
            key(widget.id) {
                val rawH = widget.heightRatio * refH
                val rawW = widget.widthRatio * refH
                val wPx = if (widget.keepsSquareAspect()) minOf(rawW, rawH).coerceAtMost(canvasW) else rawW.coerceAtMost(canvasW)
                val hPx = if (widget.keepsSquareAspect()) wPx else rawH.coerceAtMost(canvasH)
                val availX = (canvasW - wPx).coerceAtLeast(0f)
                val availY = (canvasH - hPx).coerceAtLeast(0f)
                val wDp = with(density) { wPx.toDp() }
                val hDp = with(density) { hPx.toDp() }
                val isSelected = isEditMode && selectedWidgetId == widget.id

                Box(
                    modifier = Modifier
                        .offset { IntOffset((widget.x * availX).roundToInt(), (widget.y * availY).roundToInt()) }
                        .zIndex(if (isSelected) 5f else 1f)
                ) {
                    RenderGamepadWidget(widget, wDp, hDp, enabled = !isEditMode, activeState = activeState) {
                        aggregator.updateWidget(widget.id, it)
                    }

                    if (isEditMode) {
                        val cur by rememberUpdatedState(widget)
                        val draft by rememberUpdatedState(draftWidgets)
                        val commit = { repository.updateLayoutWidgets(layout.id, draftWidgets) }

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
                                    detectDragGestures(
                                        onDragStart = { selectedWidgetId = cur.id },
                                        onDrag = { change, d ->
                                            change.consume()
                                            val nx = if (availX > 1f) ((cur.x * availX + d.x) / availX).coerceIn(0f, 1f) else cur.x
                                            val ny = if (availY > 1f) ((cur.y * availY + d.y) / availY).coerceIn(0f, 1f) else cur.y
                                            draftWidgets = draft.map { if (it.id == cur.id) cur.copy(x = nx, y = ny) else it }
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
                                        detectDragGestures(
                                            onDrag = { change, d ->
                                                change.consume()
                                                val dW = d.x / refH
                                                val dH = d.y / refH
                                                val upd = if (cur.keepsSquareAspect()) {
                                                    val s = cur.heightRatio + (dW + dH) * 0.5f
                                                    cur.copy(widthRatio = s, heightRatio = s).clamped()
                                                } else {
                                                    cur.copy(widthRatio = cur.widthRatio + dW, heightRatio = cur.heightRatio + dH).clamped()
                                                }
                                                draftWidgets = draft.map { if (it.id == cur.id) upd else it }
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

        if (isEditMode) {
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
                    EditorChip("Layouts", Color(0xFF3A3A50), Color.White) { onOpenLayoutManager() }
                    EditorChip("✓ Done", Color(0xFF00C853), Color.White) { selectedWidgetId = null; onExitEditMode() }
                }
            }
        }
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
                        repository.addWidget(layout.id, nw)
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
            onDismiss = { editingWidget = null },
            onSave = { repository.updateWidget(layout.id, it); editingWidget = null },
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

@Composable
private fun HandleBadge(color: Color, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier.size(26.dp).clip(CircleShape).background(color).border(1.5.dp, Color(0xFF16161D), CircleShape),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
private fun EditorChip(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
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
private fun ModeOptionCards(selected: TouchInputMode, subtitle: (TouchInputMode) -> String, onSelect: (TouchInputMode) -> Unit) {
    Text("Interaction Mode", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TouchInputMode.entries.forEach { mode ->
            val on = selected == mode
            Surface(
                color = if (on) Color(0xFF2979FF) else Color(0xFF2E2E3E),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (on) Color(0xFF82B1FF) else Color(0xFF45455D)),
                modifier = Modifier.weight(1f).clickable { onSelect(mode) }
            ) {
                Column(Modifier.padding(8.dp)) {
                    Text(mode.displayName, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(subtitle(mode), color = Color(0xFFD0D0E0), fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun RatioSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.width(58.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f).height(26.dp))
        Text("${(value * 100).toInt()}%", color = Color.White, fontSize = 11.sp)
    }
}

@Composable
fun WidgetConfigDialog(
    widget: WidgetConfig,
    onDismiss: () -> Unit,
    onSave: (WidgetConfig) -> Unit,
    onDelete: () -> Unit
) {
    var draft by remember(widget) { mutableStateOf(widget) }
    var pickingSlot by remember { mutableStateOf<PadSlot?>(null) }
    var pickingSingle by remember { mutableStateOf(false) }
    var pickingDbl by remember { mutableStateOf(false) }

    ModalShell("Configure ${draft.type.displayName}", onDismiss = onDismiss) {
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
                            label = { Text(s.displayName, fontSize = 11.sp) }
                        )
                    }
                }
                Text("Assigned Button", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = { pickingSingle = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(draft.input?.displayName ?: "Select Input", color = Color.White, fontSize = 12.sp)
                }
                OutlinedTextField(draft.label, { draft = draft.copy(label = it) }, label = { Text("Centered Label (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }

            WidgetType.FOUR_BUTTON, WidgetType.DPAD -> {
                ModeOptionCards(draft.mode, { it.description }) { draft = draft.copy(mode = it) }
                if (draft.type == WidgetType.DPAD) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (draft.eightWay) Color(0xFF1F3354) else Color(0xFF2B2C3C))
                            .border(1.dp, if (draft.eightWay) Color(0xFF82B1FF) else Color(0xFF45455D), RoundedCornerShape(10.dp))
                            .clickable { draft = draft.copy(eightWay = !draft.eightWay) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("8 Directions", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text("8 equal zones; diagonals press 2 inputs", color = Color(0xFFB0B0C0), fontSize = 10.sp)
                        }
                        Switch(
                            checked = draft.eightWay,
                            onCheckedChange = { draft = draft.copy(eightWay = it) }
                        )
                    }
                }
                if (draft.mode == TouchInputMode.GLIDE) {
                    RatioSlider("Deadzone", draft.deadzone, 0f..WidgetConfig.MAX_DEADZONE) { draft = draft.copy(deadzone = it).clamped() }
                    Text("Glide: how far to slide before a direction registers", color = Color(0xFFB0B0C0), fontSize = 10.sp)
                    Text("2-Clicks & Hold Action", color = Color(0xFFFFD54F), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Tap, then tap again and hold to press this input; slide while holding to add a direction.", color = Color(0xFFB0B0C0), fontSize = 10.sp)
                    OutlinedButton(onClick = { pickingDbl = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(draft.doubleTapAction?.displayName ?: "None (Disabled)", color = Color.White, fontSize = 12.sp)
                    }
                }
                Text(
                    if (draft.type == WidgetType.FOUR_BUTTON) "Assign 1 to 4 Buttons" else "Directional Slots (Max 2 Neighbor Inputs)",
                    color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                )
                listOf(PadSlot.TOP to "Top", PadSlot.RIGHT to "Right", PadSlot.BOTTOM to "Bottom", PadSlot.LEFT to "Left").forEach { (slot, title) ->
                    val assigned = draft.slots.get(slot)
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF2B2C3C)).clickable { pickingSlot = slot }.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(title, color = Color(0xFFB0B0C0), fontSize = 12.sp)
                        Text(assigned?.displayName ?: "Empty (Unassigned)", color = if (assigned != null) Color.White else Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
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
                            label = { Text(side.displayName, fontSize = 11.sp) }
                        )
                    }
                }
                OutlinedTextField(draft.label, { draft = draft.copy(label = it) }, label = { Text("Stick Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("2-Clicks & Hold Action", color = Color(0xFFFFD54F), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("Double-tap and hold on the stick to activate this button while still aiming/moving.", color = Color(0xFFB0B0C0), fontSize = 10.sp)
                OutlinedButton(onClick = { pickingDbl = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(draft.doubleTapAction?.displayName ?: "None (Disabled)", color = Color.White, fontSize = 12.sp)
                }
            }

            WidgetType.SHOULDER_GROUP -> {
                Text("Side", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShoulderSideConfig.entries.forEach { s ->
                        FilterChip(selected = draft.shoulderSide == s, onClick = { draft = draft.copy(shoulderSide = s) }, label = { Text(s.displayName, fontSize = 11.sp) })
                    }
                }
                ModeOptionCards(draft.mode, { if (it == TouchInputMode.GLIDE) "Slide inward for bumper, outward for analog 0–100% trigger" else "Tap half directly (digital 0/1)" }) {
                    draft = draft.copy(mode = it)
                }
            }
        }

        Text("Size", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        if (draft.keepsSquareAspect()) {
            RatioSlider("Scale", draft.heightRatio, 0.08f..0.85f) { draft = draft.copy(widthRatio = it, heightRatio = it).clamped() }
        } else {
            RatioSlider("Width", draft.widthRatio, 0.10f..1.35f) { draft = draft.copy(widthRatio = it).clamped() }
            RatioSlider("Height", draft.heightRatio, 0.08f..0.45f) { draft = draft.copy(heightRatio = it).clamped() }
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
        InputPickerDialog("Select Button Input", false, draft.input, { pickingSingle = false }) { chosen ->
            if (chosen != null) {
                val prev = draft.input?.shortLabel ?: ""
                val lbl = if (draft.label.isBlank() || draft.label == prev) chosen.shortLabel else draft.label
                draft = draft.copy(input = chosen, label = lbl)
            }
            pickingSingle = false
        }
    }

    if (pickingDbl) {
        InputPickerDialog("2-Clicks & Hold Action", true, draft.doubleTapAction, { pickingDbl = false }) {
            draft = draft.copy(doubleTapAction = it); pickingDbl = false
        }
    }

    pickingSlot?.let { slot ->
        InputPickerDialog(
            "Assign ${slot.name.lowercase().replaceFirstChar { it.uppercase() }} Slot",
            allowNone = draft.slots.assignedCount() > 1 || draft.slots.get(slot) == null,
            current = draft.slots.get(slot),
            onDismiss = { pickingSlot = null }
        ) { chosen ->
            val upd = draft.slots.withSlot(slot, chosen)
            if (upd.assignedCount() >= 1) draft = draft.copy(slots = upd)
            pickingSlot = null
        }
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
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (current == null) Color(0xFF2979FF) else Color(0xFF2B2C3C)).clickable { onSelect(null) }.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) { Text("None (Unassigned)", color = Color.White, fontSize = 12.sp) }
                }
            }
            items(GamepadInput.entries) { item ->
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (item == current) Color(0xFF2979FF) else Color(0xFF2B2C3C)).clickable { onSelect(item) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(item.displayName, color = Color.White, fontSize = 12.sp)
                    Text(item.shortLabel, color = Color(item.defaultColorHex), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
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
                    OutlinedTextField(name, { name = it }, label = { Text("Layout Name (e.g. FPS, Racing)") }, singleLine = true)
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
            text = { OutlinedTextField(newName, { newName = it }, label = { Text("Layout Name") }, singleLine = true) },
            confirmButton = { Button(onClick = { repository.renameLayout(target.id, newName); renaming = null }) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
    }
}
