package com.poketch.mobile.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Small, mobile-only preferences store for state that should survive process
 * death but does not belong in the synced domain model:
 *  - the last watch the trainer paired with
 */
@Singleton
class MobilePreferences @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val pairedWatchNodeId: String?
        get() = prefs.getString(KEY_PAIRED_NODE_ID, null)

    val pairedWatchName: String?
        get() = prefs.getString(KEY_PAIRED_WATCH_NAME, null)

    val pairedAtMillis: Long
        get() = prefs.getLong(KEY_PAIRED_AT, 0L)

    fun saveWatchPairing(nodeId: String?, watchName: String) {
        prefs.edit()
            .putString(KEY_PAIRED_NODE_ID, nodeId)
            .putString(KEY_PAIRED_WATCH_NAME, watchName)
            .putLong(KEY_PAIRED_AT, System.currentTimeMillis())
            .apply()
    }

    fun clearWatchPairing() {
        prefs.edit()
            .remove(KEY_PAIRED_NODE_ID)
            .remove(KEY_PAIRED_WATCH_NAME)
            .remove(KEY_PAIRED_AT)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "poketch_mobile_prefs"
        const val KEY_PAIRED_NODE_ID = "paired_watch_node_id"
        const val KEY_PAIRED_WATCH_NAME = "paired_watch_name"
        const val KEY_PAIRED_AT = "paired_watch_at"
    }
}
