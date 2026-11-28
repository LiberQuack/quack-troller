package com.example.btgamepad.layout

import android.content.Context
import android.content.SharedPreferences

private const val PREFS_NAME = "quack_layouts_prefs"
private const val KEY_LAYOUTS_JSON = "layouts_document_v1"

private class PrefsLayoutStore(private val prefs: SharedPreferences) : LayoutStore {
    override fun load(): String? = prefs.getString(KEY_LAYOUTS_JSON, null)
    override fun save(json: String) = prefs.edit().putString(KEY_LAYOUTS_JSON, json).apply()
}

@Volatile
private var instance: LayoutRepository? = null

// The app's activity and the overlay service share one repository
fun LayoutRepository.Companion.getInstance(context: Context): LayoutRepository {
    return instance ?: synchronized(this) {
        instance ?: LayoutRepository(
            PrefsLayoutStore(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
        ).also { instance = it }
    }
}
