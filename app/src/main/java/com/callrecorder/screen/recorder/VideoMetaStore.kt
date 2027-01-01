package com.callrecorder.screen.recorder

import android.content.Context
import com.callrecorder.screen.i18n.L10n

/**
 * Lightweight local store for per-video metadata (pin state & user custom tags),
 * keyed by MediaStore video ID.
 */
object VideoMetaStore {

    private const val PREF_NAME = "video_library_meta_prefs"
    private const val KEY_PINNED_IDS = "pinned_video_ids"
    private const val TAG_PREFIX = "tags_"

    val PRESET_TAGS = listOf("重要", "工作", "会议", "客户", "家庭", "报销", "学习")

    fun presetTags(context: Context): List<String> = when {
        L10n.isEn(context) -> listOf("Important", "Work", "Meeting", "Client", "Family", "Expense", "Study")
        L10n.isTw(context) -> listOf("重要", "工作", "會議", "客戶", "家庭", "報銷", "學習")
        else -> PRESET_TAGS
    }

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isPinned(context: Context, videoId: Long): Boolean {
        val set = sp(context).getStringSet(KEY_PINNED_IDS, emptySet()) ?: emptySet()
        return set.contains(videoId.toString())
    }

    fun togglePin(context: Context, videoId: Long): Boolean {
        val cur = (sp(context).getStringSet(KEY_PINNED_IDS, emptySet()) ?: emptySet()).toMutableSet()
        val key = videoId.toString()
        val nowPinned = if (cur.contains(key)) {
            cur.remove(key)
            false
        } else {
            cur.add(key)
            true
        }
        sp(context).edit().putStringSet(KEY_PINNED_IDS, cur).apply()
        return nowPinned
    }

    fun getTags(context: Context, videoId: Long): List<String> {
        val set = sp(context).getStringSet("$TAG_PREFIX$videoId", emptySet()) ?: emptySet()
        return set.sorted()
    }

    fun setTags(context: Context, videoId: Long, tags: Collection<String>) {
        val clean = tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.toSet()
        sp(context).edit().putStringSet("$TAG_PREFIX$videoId", clean).apply()
    }

    fun addTag(context: Context, videoId: Long, tag: String) {
        val clean = tag.trim().removePrefix("#")
        if (clean.isEmpty()) return
        val cur = getTags(context, videoId).toMutableSet()
        cur.add(clean)
        setTags(context, videoId, cur)
    }

    fun getAllUsedTags(context: Context, videoIds: Collection<Long>): List<String> {
        val all = LinkedHashSet<String>()
        for (id in videoIds) {
            all.addAll(getTags(context, id))
        }
        return all.sorted()
    }

    fun removeMeta(context: Context, videoId: Long) {
        val cur = (sp(context).getStringSet(KEY_PINNED_IDS, emptySet()) ?: emptySet()).toMutableSet()
        cur.remove(videoId.toString())
        sp(context).edit()
            .putStringSet(KEY_PINNED_IDS, cur)
            .remove("$TAG_PREFIX$videoId")
            .apply()
    }
}
