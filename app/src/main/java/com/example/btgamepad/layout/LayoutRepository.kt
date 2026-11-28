package com.example.btgamepad.layout

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class LayoutRepository private constructor(private val prefs: SharedPreferences) {

    private val _document = MutableStateFlow(loadInitialDocument())
    val document: StateFlow<LayoutsDocument> = _document.asStateFlow()


    private fun loadInitialDocument(): LayoutsDocument {
        val raw = prefs.getString(KEY_LAYOUTS_JSON, null)
        if (!raw.isNullOrBlank()) {
            LayoutsDocument.fromJsonString(raw)?.let { return it }
        }
        return DefaultLayouts.createDefaultDocument().also {
            prefs.edit().putString(KEY_LAYOUTS_JSON, it.toJson().toString()).apply()
        }
    }

    @Synchronized
    private fun saveDocumentInternal(doc: LayoutsDocument) {
        val normalized = doc.copy(updatedAt = System.currentTimeMillis())
        _document.value = normalized
        prefs.edit().putString(KEY_LAYOUTS_JSON, normalized.toJson().toString()).apply()
    }

    fun activeLayout(): GamepadLayout = _document.value.activeLayout()

    @Synchronized
    fun selectLayout(layoutId: String) {
        val current = _document.value
        if (current.layouts.none { it.id == layoutId }) return
        saveDocumentInternal(current.copy(activeLayoutId = layoutId))
    }

    @Synchronized
    fun addLayout(name: String, copyFromLayoutId: String? = null): GamepadLayout {
        val current = _document.value
        val trimmedName = name.trim().ifEmpty { "Layout ${current.layouts.size + 1}" }
        val sourceWidgets = copyFromLayoutId?.let { srcId ->
            current.layouts.firstOrNull { it.id == srcId }?.widgets?.map {
                it.copy(id = "w_${UUID.randomUUID().toString().take(6)}")
            }
        } ?: DefaultLayouts.defaultWidgets()

        val newLayout = GamepadLayout(
            id = "layout_${UUID.randomUUID().toString().take(8)}",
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

    @Synchronized
    fun addEmptyLayout(name: String): GamepadLayout {
        val current = _document.value
        val trimmedName = name.trim().ifEmpty { "Custom ${current.layouts.size + 1}" }
        val newLayout = GamepadLayout(
            id = "layout_${UUID.randomUUID().toString().take(8)}",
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

    @Synchronized
    fun renameLayout(layoutId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(name = trimmed) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    @Synchronized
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

    @Synchronized
    fun resetLayoutToDefault(layoutId: String) {
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = DefaultLayouts.defaultWidgets()) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    @Synchronized
    fun updateLayoutWidgets(layoutId: String, widgets: List<WidgetConfig>) {
        val current = _document.value
        val clamped = widgets.map { it.clamped() }
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = clamped) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    @Synchronized
    fun addWidget(layoutId: String, widget: WidgetConfig) {
        val current = _document.value
        val updated = current.layouts.map {
            if (it.id == layoutId) it.copy(widgets = it.widgets + widget.clamped()) else it
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    @Synchronized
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

    @Synchronized
    fun deleteWidget(layoutId: String, widgetId: String) {
        val current = _document.value
        val updated = current.layouts.map { layout ->
            if (layout.id == layoutId) {
                layout.copy(widgets = layout.widgets.filterNot { it.id == widgetId })
            } else {
                layout
            }
        }
        saveDocumentInternal(current.copy(layouts = updated))
    }

    companion object {
        private const val PREFS_NAME = "quack_layouts_prefs"
        private const val KEY_LAYOUTS_JSON = "layouts_document_v1"

        @Volatile
        private var instance: LayoutRepository? = null

        fun getInstance(context: Context): LayoutRepository {
            return instance ?: synchronized(this) {
                instance ?: LayoutRepository(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ).also { instance = it }
            }
        }

        fun createForTest(prefs: SharedPreferences): LayoutRepository = LayoutRepository(prefs)
    }
}
