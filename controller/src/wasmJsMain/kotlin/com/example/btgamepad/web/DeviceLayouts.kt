package com.example.btgamepad.web

import androidx.compose.runtime.mutableStateOf
import com.example.btgamepad.layout.GamepadLayout
import com.example.btgamepad.layout.LayoutMerge
import com.example.btgamepad.layout.LayoutRepository
import com.example.btgamepad.layout.LayoutStore
import com.example.btgamepad.layout.LayoutSyncStatus
import com.example.btgamepad.layout.LayoutSyncUi
import com.example.btgamepad.layout.LayoutsDocument
import kotlinx.browser.window
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * This device's copy of a PC's layouts (in the browser, per PC address). Edits stay on the device until
 * committed; layouts not customized here follow the PC (see [LayoutMerge]).
 */
class DeviceLayouts(
    host: String,
    override val autoCommit: Boolean,
    private val send: (type: String, data: JsonElement) -> Unit
) : LayoutStore, LayoutSyncUi {
    private val docKey = "quack-troller-layouts@$host"
    private val basesKey = "quack-troller-bases@$host"
    private val stored: String? = window.localStorage.getItem(docKey)
    private var bases: Map<String, String> = loadBases()
    private var server: LayoutsDocument? = null
    private var firstSync = true
    lateinit var repository: LayoutRepository
    override val revision = mutableStateOf(0)

    override fun load(): String? = stored

    override fun save(json: String) {
        window.localStorage.setItem(docKey, json)
        if (autoCommit) {
            commitChanges()
        }
        revision.value++
    }

    /** The PC's layouts (null when it has none yet), on connect, on refresh and after anyone commits */
    fun onServerDocument(doc: LayoutsDocument?) {
        server = doc
        var local = repository.document.value
        // A device seeing this PC for the first time takes its layouts as they are
        if (firstSync && stored == null && doc != null) {
            local = doc
            bases = doc.layouts.associate { it.id to LayoutMerge.json(it) }
        }
        firstSync = false
        val (merged, nextBases) = LayoutMerge.merge(local, bases, doc)
        bases = nextBases
        keep(merged)
        // The desktop's manager page commits whatever the PC doesn't have yet (e.g. a PC with no layouts)
        if (autoCommit) {
            commitChanges()
        }
    }

    override fun status(layoutId: String): LayoutSyncStatus = LayoutMerge.status(
        repository.document.value.layouts.firstOrNull { it.id == layoutId },
        bases[layoutId],
        server?.layouts?.firstOrNull { it.id == layoutId }
    )

    override fun commit(layoutId: String) {
        val layout = repository.document.value.layouts.firstOrNull { it.id == layoutId } ?: return
        sendCommit(layout)
        saveBases()
        revision.value++
    }

    override fun resync(layoutId: String) {
        val fromServer = server?.layouts?.firstOrNull { it.id == layoutId } ?: return
        val local = repository.document.value
        bases = bases + (layoutId to LayoutMerge.json(fromServer))
        keep(local.copy(layouts = local.layouts.map { if (it.id == layoutId) fromServer else it }))
    }

    override fun refresh() = send("request_layouts", JsonNull)

    private fun sendCommit(layout: GamepadLayout) {
        send("commit_layout", layout.toJson())
        bases = bases + (layout.id to LayoutMerge.json(layout))
    }

    // Auto-commit: push every layout that differs from what the PC has, and deletions
    private fun commitChanges() {
        val layouts = repository.document.value.layouts
        layouts.filter { bases[it.id] != LayoutMerge.json(it) }.forEach(::sendCommit)
        val deleted = bases.keys - layouts.map { it.id }.toSet()
        for (id in deleted) {
            send("delete_layout", buildJsonObject { put("id", id) })
        }
        bases = bases - deleted
        saveBases()
    }

    private fun keep(doc: LayoutsDocument) {
        repository.replaceDocument(doc)
        window.localStorage.setItem(docKey, doc.toJsonString())
        saveBases()
        revision.value++
    }

    private fun loadBases(): Map<String, String> {
        val raw = window.localStorage.getItem(basesKey) ?: return emptyMap()
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
        return obj.mapNotNull { (id, v) -> (v as? JsonPrimitive)?.content?.let { id to it } }.toMap()
    }

    private fun saveBases() {
        val obj = JsonObject(bases.mapValues { JsonPrimitive(it.value) })
        window.localStorage.setItem(basesKey, obj.toString())
    }
}
