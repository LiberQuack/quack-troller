package com.example.btgamepad.layout

import com.example.btgamepad.nowMs
import com.example.btgamepad.randomId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Where the layouts JSON lives: SharedPreferences on Android, the desktop server on the web
interface LayoutStore {
    fun load(): String?
    fun save(json: String)
}

class LayoutRepository(private val store: LayoutStore) {

    private val _document = MutableStateFlow(
        store.load()?.let(LayoutsDocument::fromJsonString) ?: DefaultLayouts.createDefaultDocument()
    )
    val document: StateFlow<LayoutsDocument> = _document.asStateFlow()

    private fun saveDocumentInternal(doc: LayoutsDocument) {
        val normalized = doc.copy(updatedAt = nowMs())
        _document.value = normalized
        store.save(normalized.toJsonString())
    }

    // A document that was saved elsewhere (another client); shown without saving it back
    fun replaceDocument(doc: LayoutsDocument) {
        _document.value = doc
    }

    fun activeLayout(): GamepadLayout = _document.value.activeLayout()

    fun setHapticScale(scale: Float) {
        val clamped = scale.coerceIn(0f, LayoutsDocument.MAX_HAPTIC_SCALE)
        val current = _document.value
        if (current.hapticScale == clamped) return
        saveDocumentInternal(current.copy(hapticScale = clamped))
    }

    fun selectLayout(layoutId: String) {
        val current = _document.value
        if (current.layouts.none { it.id == layoutId }) return
        saveDocumentInternal(current.copy(activeLayoutId = layoutId))
    }

    fun addLayout(name: String, copyFromLayoutId: String? = null): GamepadLayout {
        val current = _document.value
        val trimmedName = name.trim().ifEmpty { "Layout ${current.layouts.size + 1}" }
        val sourceWidgets = copyFromLayoutId?.let { srcId ->
            current.layouts.firstOrNull { it.id == srcId }?.widgets?.map {
                it.copy(id = "w_${randomId(6)}")
            }
        } ?: DefaultLayouts.defaultWidgets()

        val newLayout = GamepadLayout(
            id = "layout_${randomId(8)}",
            name = trimmedName,
            widgets = sourceWidgets
        )
        saveDocumentInternal(
            current.copy(
                activeLayoutId = newLayout.id,
                layouts = current.layouts + newLayout
            )
        )
        return newLayout
    }

    fun addEmptyLayout(name: String): GamepadLayout {
        val current = _document.value
        val trimmedName = name.trim().ifEmpty { "Custom ${current.layouts.size + 1}" }
        val newLayout = GamepadLayout(
            id = "layout_${randomId(8)}",
            name = trimmedName,
            widgets = emptyList()
        )
        saveDocumentInternal(
            current.copy(
                activeLayoutId = newLayout.id,
                layouts = current.layouts + newLayout
            )
        )
        return newLayout
    }

    fun renameLayout(layoutId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(name = trimmed) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun deleteLayout(layoutId: String) {
        val current = _document.value
        val remaining = current.layouts.filterNot { it.id == layoutId }
        val finalLayouts = remaining.ifEmpty { listOf(DefaultLayouts.createDefaultLayout()) }
        val nextActive = if (finalLayouts.any { it.id == current.activeLayoutId }) {
            current.activeLayoutId
        } else {
            finalLayouts.first().id
        }
        saveDocumentInternal(current.copy(activeLayoutId = nextActive, layouts = finalLayouts))
    }

    fun resetLayoutToDefault(layoutId: String) {
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = DefaultLayouts.defaultWidgets(), mainShape = null, design = null, shapes = emptyMap()) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun updateBindings(layoutId: String, bindings: InputBindings) {
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(bindings = bindings) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun updateLayoutWidgets(layoutId: String, widgets: List<WidgetConfig>) {
        val current = _document.value
        val clamped = widgets.map { it.clamped() }
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = clamped) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun addWidget(layoutId: String, widget: WidgetConfig) {
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = it.widgets + widget.clamped()) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun updateWidget(layoutId: String, widget: WidgetConfig) {
        val current = _document.value
        val clamped = widget.clamped()
        val updated = current.layouts.map { layout ->
            if (layout.id == layoutId) {
                layout.copy(widgets = layout.widgets.map { if (it.id == clamped.id) clamped else it })
            } else {
                layout
            }
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    fun deleteWidget(layoutId: String, widgetId: String) = updateLayout(layoutId) { it.withoutWidget(widgetId) }

    /** Widgets edited on a [shape] screen of [canvas] dp (see [withEdits]) */
    fun saveShapeEdits(layoutId: String, shape: ScreenShape, widgets: List<WidgetConfig>, canvas: DesignSize) =
        updateLayout(layoutId) { it.withEdits(shape, widgets, canvas) }

    fun makeMainDesign(layoutId: String, shape: ScreenShape, shown: List<WidgetConfig>, canvas: DesignSize) =
        updateLayout(layoutId) { it.asMainDesign(shape, shown, canvas) }

    /** Drops what was adjusted on [shape] screens: they fit the main design again */
    fun autoFitShape(layoutId: String, shape: ScreenShape) = updateLayout(layoutId) { it.copy(shapes = it.shapes - shape) }

    /** Adds a macro to the shared library, or updates the one with its id */
    fun saveMacro(macro: Macro) {
        val current = _document.value
        var macros = current.macros.map { if (it.id == macro.id) macro else it }
        if (current.macros.none { it.id == macro.id }) {
            macros = macros + macro
        }
        saveDocumentInternal(current.copy(macros = macros))
    }

    /** Buttons still assigned to it do nothing until reassigned */
    fun deleteMacro(macroId: String) {
        val current = _document.value
        saveDocumentInternal(current.copy(macros = current.macros.filterNot { it.id == macroId }))
    }

    private fun updateLayout(layoutId: String, change: (GamepadLayout) -> GamepadLayout) {
        val current = _document.value
        saveDocumentInternal(current.copy(layouts = current.layouts.map { if (it.id == layoutId) change(it) else it }))
    }

    companion object
}
