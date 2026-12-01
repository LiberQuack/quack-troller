package com.example.btgamepad.layout

import androidx.compose.runtime.State

enum class LayoutSyncStatus {
    /** Same as the PC's version */
    SYNCED,
    /** Customized on this device; the PC still has the version it started from */
    CHANGED_HERE,
    /** Customized on this device, and the PC has a newer version since */
    UPDATE_AVAILABLE,
    /** Never committed to the PC */
    ONLY_HERE
}

/** What the layout dialog needs from a device that shares layouts with a PC */
interface LayoutSyncUi {
    /** Bumped whenever statuses may have changed (the PC sent layouts, a commit, a resync) */
    val revision: State<Int>
    /** Every change is committed right away (the desktop's "Layouts" links) */
    val autoCommit: Boolean
    fun status(layoutId: String): LayoutSyncStatus
    fun commit(layoutId: String)
    fun resync(layoutId: String)
    fun refresh()
}

/**
 * Keeps a device's layouts in step with the PC's without overwriting what was customized on the device.
 * `bases` maps each layout id to the PC version (JSON) this device last took. A layout still equal to its
 * base wasn't customized here and follows the PC; a customized one stays until committed or resynced.
 * A layout deleted on this device keeps its base, so the PC's copy isn't added back.
 */
object LayoutMerge {
    fun json(layout: GamepadLayout): String = layout.toJson().toString()

    fun merge(local: LayoutsDocument, bases: Map<String, String>, server: LayoutsDocument?): Pair<LayoutsDocument, Map<String, String>> {
        val serverById = server?.layouts.orEmpty().associateBy { it.id }
        val nextBases = bases.toMutableMap()
        val result = mutableListOf<GamepadLayout>()
        for (layout in local.layouts) {
            val base = bases[layout.id]
            val untouched = base != null && json(layout) == base
            val fromServer = serverById[layout.id]
            if (untouched && fromServer != null) {
                result += fromServer
                nextBases[layout.id] = json(fromServer)
                continue
            }
            // Removed on the PC and never customized here: remove it here too
            if (untouched) {
                nextBases.remove(layout.id)
                continue
            }
            result += layout
        }
        val localIds = local.layouts.map { it.id }.toSet()
        for (fromServer in server?.layouts.orEmpty()) {
            if (fromServer.id in localIds || bases.containsKey(fromServer.id)) {
                continue
            }
            result += fromServer
            nextBases[fromServer.id] = json(fromServer)
        }
        if (result.isEmpty()) {
            result += DefaultLayouts.createDefaultLayout()
        }
        val active = local.activeLayoutId.takeIf { id -> result.any { it.id == id } } ?: result.first().id
        return local.copy(layouts = result, activeLayoutId = active) to nextBases
    }

    fun status(local: GamepadLayout?, base: String?, server: GamepadLayout?): LayoutSyncStatus {
        if (local == null) {
            return LayoutSyncStatus.SYNCED
        }
        if (base == null) {
            return LayoutSyncStatus.ONLY_HERE
        }
        if (json(local) == base) {
            return LayoutSyncStatus.SYNCED
        }
        if (server != null && json(server) != base) {
            return LayoutSyncStatus.UPDATE_AVAILABLE
        }
        return LayoutSyncStatus.CHANGED_HERE
    }
}
