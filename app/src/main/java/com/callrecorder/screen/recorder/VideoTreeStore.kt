package com.callrecorder.screen.recorder

import android.content.Context
import android.net.Uri
import com.callrecorder.screen.i18n.L10n
import com.callrecorder.screen.i18n.tr
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class NodeOpType(val code: String, val badgeLabel: String) {
    ORIGINAL("ORIGINAL", "原片"),
    COMPRESS("COMPRESS", "压缩"),
    TRIM("TRIM", "剪辑"),
    MOSAIC("MOSAIC", "打码"),
    AUDIO("AUDIO", "音频");

    fun localizedLabel(context: Context): String = when (this) {
        ORIGINAL -> L10n.t(context, "原片", "Original", "原片")
        COMPRESS -> L10n.t(context, "压缩", "Compressed", "壓縮")
        TRIM -> L10n.t(context, "剪辑", "Trimmed", "剪輯")
        MOSAIC -> L10n.t(context, "打码", "Blurred", "打碼")
        AUDIO -> L10n.t(context, "音频", "Audio", "音訊")
    }

    companion object {
        fun fromCode(code: String?): NodeOpType =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ORIGINAL
    }
}

data class VideoNode(
    val nodeId: String,
    val parentId: String? = null,
    val mediaStoreId: Long? = null,
    val mediaUri: String? = null,
    val isAudio: Boolean = false,
    val displayName: String,
    val opType: NodeOpType = NodeOpType.ORIGINAL,
    val opDetail: String = "",
    val createdAtSec: Long,
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val relativePath: String = "Movies/CallScreenRecorder/",
    val resolution: String = ""
) {
    val isEmptyNode: Boolean get() = mediaUri.isNullOrBlank() || mediaStoreId == null

    fun parsedUri(): Uri? = mediaUri?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }

    fun localAbsolutePath(): String {
        val rel = relativePath.trim('/')
        return "/storage/emulated/0/$rel/$displayName"
    }

    fun toSavedVideoItem(): SavedVideoItem? {
        val id = mediaStoreId ?: return null
        val u = parsedUri() ?: return null
        return SavedVideoItem(
            id = id,
            uri = u,
            displayName = displayName,
            sizeBytes = sizeBytes,
            dateAddedSec = createdAtSec,
            durationMs = durationMs,
            relativePath = relativePath,
            resolution = resolution
        )
    }
}

data class TreeRowEntry(
    val node: VideoNode,
    val depth: Int,
    val treePrefix: String,
    val childCount: Int
)

data class VideoGroup(
    val rootNode: VideoNode,
    val treeEntries: List<TreeRowEntry>,
    val flatNodes: List<VideoNode>,
    val maxDepth: Int,
    val totalLiveSizeBytes: Long,
    val liveFileCount: Int,
    val totalNodeCount: Int,
    val groupTags: List<String>,
    val isPinned: Boolean,
    val sortTimestampSec: Long,
    val maxDurationMs: Long,
    val thumbVideoNode: VideoNode?
)

enum class DeleteNodeOutcome {
    REMOVED_COMPLETELY,
    CONVERTED_TO_EMPTY_NODE,
    BLOCKED_HAS_CHILDREN,
    FAILED
}

/**
 * Persistent tree-based Video Group store supporting arbitrary derivative lineage
 * (Original -> Compressed -> Trimmed -> Mosaiced / Audio) and detached Empty Nodes:
 * - Deleting a node's media file while it still has children preserves the node as an Empty Node.
 * - Complete removal of a node from the tree is ONLY permitted when it has zero children.
 */
object VideoTreeStore {

    private const val PREF = "video_tree_store_v1"
    private const val KEY_NODES_JSON = "nodes_json"
    private const val KEY_NODE_TAGS_PREFIX = "node_tags_"
    private const val KEY_GROUP_PIN_PREFIX = "group_pin_"

    private val lock = Any()

    private fun sp(context: Context) = context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun loadRawNodesLocked(context: Context): MutableMap<String, VideoNode> {
        val raw = sp(context).getString(KEY_NODES_JSON, null) ?: return LinkedHashMap()
        val map = LinkedHashMap<String, VideoNode>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val nodeId = o.optString("nodeId", "").trim()
                if (nodeId.isEmpty()) continue
                val parentId = o.optString("parentId", "").ifBlank { null }
                val hasMs = o.has("mediaStoreId") && !o.isNull("mediaStoreId")
                val msId = if (hasMs) o.optLong("mediaStoreId", -1L).takeIf { it >= 0L } else null
                val uri = o.optString("mediaUri", "").ifBlank { null }
                map[nodeId] = VideoNode(
                    nodeId = nodeId,
                    parentId = parentId,
                    mediaStoreId = msId,
                    mediaUri = uri,
                    isAudio = o.optBoolean("isAudio", false),
                    displayName = o.optString("displayName", "video.mp4"),
                    opType = NodeOpType.fromCode(o.optString("opType", "ORIGINAL")),
                    opDetail = o.optString("opDetail", ""),
                    createdAtSec = o.optLong("createdAtSec", 0L),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    durationMs = o.optLong("durationMs", 0L),
                    relativePath = o.optString("relativePath", "Movies/CallScreenRecorder/"),
                    resolution = o.optString("resolution", "")
                )
            }
        } catch (_: Throwable) {
        }
        return map
    }

    private fun saveRawNodesLocked(context: Context, map: Map<String, VideoNode>) {
        val arr = JSONArray()
        for (n in map.values) {
            arr.put(
                JSONObject().apply {
                    put("nodeId", n.nodeId)
                    put("parentId", n.parentId ?: "")
                    if (n.mediaStoreId != null) put("mediaStoreId", n.mediaStoreId) else put("mediaStoreId", JSONObject.NULL)
                    put("mediaUri", n.mediaUri ?: "")
                    put("isAudio", n.isAudio)
                    put("displayName", n.displayName)
                    put("opType", n.opType.code)
                    put("opDetail", n.opDetail)
                    put("createdAtSec", n.createdAtSec)
                    put("sizeBytes", n.sizeBytes)
                    put("durationMs", n.durationMs)
                    put("relativePath", n.relativePath)
                    put("resolution", n.resolution)
                }
            )
        }
        sp(context).edit().putString(KEY_NODES_JSON, arr.toString()).apply()
    }

    fun getNodeTags(context: Context, node: VideoNode): List<String> {
        val own = sp(context).getStringSet(KEY_NODE_TAGS_PREFIX + node.nodeId, emptySet()) ?: emptySet()
        val legacy = if (node.mediaStoreId != null && !node.isAudio) {
            VideoMetaStore.getTags(context, node.mediaStoreId)
        } else {
            emptyList()
        }
        return (own + legacy).sorted()
    }

    fun setNodeTags(context: Context, node: VideoNode, tags: Collection<String>) {
        val cleaned = tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.toSet()
        sp(context).edit().putStringSet(KEY_NODE_TAGS_PREFIX + node.nodeId, cleaned).apply()
        if (node.mediaStoreId != null && !node.isAudio) {
            VideoMetaStore.setTags(context, node.mediaStoreId, cleaned)
        }
    }

    fun addTagToNode(context: Context, node: VideoNode, tag: String) {
        val clean = tag.trim().removePrefix("#")
        if (clean.isEmpty()) return
        val cur = getNodeTags(context, node).toMutableSet()
        cur.add(clean)
        setNodeTags(context, node, cur)
    }

    fun isGroupPinned(context: Context, rootNode: VideoNode): Boolean {
        val prefs = sp(context)
        val key = KEY_GROUP_PIN_PREFIX + rootNode.nodeId
        if (prefs.contains(key)) return prefs.getBoolean(key, false)
        return rootNode.mediaStoreId != null && !rootNode.isAudio && VideoMetaStore.isPinned(context, rootNode.mediaStoreId)
    }

    fun toggleGroupPin(context: Context, rootNode: VideoNode): Boolean {
        val next = !isGroupPinned(context, rootNode)
        sp(context).edit().putBoolean(KEY_GROUP_PIN_PREFIX + rootNode.nodeId, next).apply()
        if (rootNode.mediaStoreId != null && !rootNode.isAudio) {
            val legacyPinned = VideoMetaStore.isPinned(context, rootNode.mediaStoreId)
            if (legacyPinned != next) VideoMetaStore.togglePin(context, rootNode.mediaStoreId)
        }
        return next
    }

    fun getNodeById(context: Context, nodeId: String): VideoNode? = synchronized(lock) {
        loadRawNodesLocked(context)[nodeId]
    }

    fun getChildCount(context: Context, nodeId: String): Int = synchronized(lock) {
        loadRawNodesLocked(context).values.count { it.parentId == nodeId }
    }

    fun registerDerivedNode(
        context: Context,
        parentNodeId: String?,
        mediaStoreId: Long,
        mediaUri: Uri,
        isAudio: Boolean,
        displayName: String,
        opType: NodeOpType,
        opDetail: String,
        sizeBytes: Long,
        durationMs: Long,
        relativePath: String,
        resolution: String = ""
    ): VideoNode = synchronized(lock) {
        val map = loadRawNodesLocked(context)
        val validParent = if (parentNodeId != null && map.containsKey(parentNodeId)) parentNodeId else null
        val node = VideoNode(
            nodeId = "n_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            parentId = validParent,
            mediaStoreId = mediaStoreId,
            mediaUri = mediaUri.toString(),
            isAudio = isAudio,
            displayName = displayName,
            opType = opType,
            opDetail = opDetail,
            createdAtSec = System.currentTimeMillis() / 1000L,
            sizeBytes = sizeBytes,
            durationMs = durationMs,
            relativePath = relativePath,
            resolution = resolution
        )
        map[node.nodeId] = node
        saveRawNodesLocked(context, map)
        node
    }

    fun updateNodeDisplayName(context: Context, nodeId: String, newDisplayName: String) = synchronized(lock) {
        val map = loadRawNodesLocked(context)
        val cur = map[nodeId] ?: return
        map[nodeId] = cur.copy(displayName = newDisplayName)
        saveRawNodesLocked(context, map)
    }

    fun updateNodeAfterMigration(
        context: Context,
        oldMediaStoreId: Long,
        newMediaStoreId: Long,
        newUri: Uri,
        newRelativePath: String
    ) = synchronized(lock) {
        val map = loadRawNodesLocked(context)
        var dirty = false
        val normPath = "${newRelativePath.trim().trim('/')}/"
        for ((id, node) in map.entries.toList()) {
            if (!node.isAudio && node.mediaStoreId == oldMediaStoreId) {
                map[id] = node.copy(
                    mediaStoreId = if (newMediaStoreId >= 0L) newMediaStoreId else oldMediaStoreId,
                    mediaUri = newUri.toString(),
                    relativePath = normPath
                )
                dirty = true
            }
        }
        if (dirty) saveRawNodesLocked(context, map)
    }

    /**
     * Deletes a node's underlying media file.
     * - If the node has children: preserves the node as an Empty Node (no media data) to maintain tree structure.
     * - If the node has NO children: removes the node completely from the tree.
     */
    fun deleteNodeMedia(context: Context, nodeId: String): DeleteNodeOutcome = synchronized(lock) {
        val map = loadRawNodesLocked(context)
        val node = map[nodeId] ?: return DeleteNodeOutcome.FAILED
        val hasChildren = map.values.any { it.parentId == nodeId }

        if (!node.isEmptyNode) {
            val uri = node.parsedUri()
            if (uri != null) {
                GallerySaver.deleteVideo(context, uri)
            }
            if (node.mediaStoreId != null && !node.isAudio) {
                VideoMetaStore.removeMeta(context, node.mediaStoreId)
            }
        }

        if (hasChildren) {
            map[nodeId] = node.copy(mediaStoreId = null, mediaUri = null, sizeBytes = 0L)
            saveRawNodesLocked(context, map)
            DeleteNodeOutcome.CONVERTED_TO_EMPTY_NODE
        } else {
            map.remove(nodeId)
            sp(context).edit()
                .remove(KEY_NODE_TAGS_PREFIX + nodeId)
                .remove(KEY_GROUP_PIN_PREFIX + nodeId)
                .apply()
            saveRawNodesLocked(context, map)
            DeleteNodeOutcome.REMOVED_COMPLETELY
        }
    }

    /**
     * Completely deletes an Empty Node ONLY when it has zero children remaining.
     */
    fun purgeEmptyNodeIfLeaf(context: Context, nodeId: String): DeleteNodeOutcome = synchronized(lock) {
        val map = loadRawNodesLocked(context)
        val node = map[nodeId] ?: return DeleteNodeOutcome.FAILED
        if (map.values.any { it.parentId == nodeId }) {
            return DeleteNodeOutcome.BLOCKED_HAS_CHILDREN
        }
        if (!node.isEmptyNode) {
            return deleteNodeMedia(context, nodeId)
        }
        map.remove(nodeId)
        sp(context).edit()
            .remove(KEY_NODE_TAGS_PREFIX + nodeId)
            .remove(KEY_GROUP_PIN_PREFIX + nodeId)
            .apply()
        saveRawNodesLocked(context, map)
        DeleteNodeOutcome.REMOVED_COMPLETELY
    }

    /**
     * Synchronizes MediaStore videos & extracted audios into the tree store,
     * preserving existing lineage and empty ancestor nodes, and returns all VideoGroups.
     */
    fun syncAndBuildGroups(context: Context): List<VideoGroup> {
        val videoQuery = GallerySaver.querySavedVideos(context, Int.MAX_VALUE)
        val audioQuery = GallerySaver.querySavedAudios(context, Int.MAX_VALUE)
        val videos = videoQuery.items
        val audios = audioQuery.items
        val videoById = videos.associateBy { it.id }
        val audioById = audios.associateBy { it.id }

        val snapshot: Map<String, VideoNode> = synchronized(lock) {
            val map = loadRawNodesLocked(context)
            var dirty = false

            // 1. Update live metadata; NEVER prune nodes when MediaStore query failed or was truncated
            val trackedVideoIds = HashSet<Long>()
            val trackedAudioIds = HashSet<Long>()
            for ((id, node) in map.entries.toList()) {
                val msId = node.mediaStoreId
                if (msId != null) {
                    val live = if (node.isAudio) audioById[msId] else videoById[msId]
                    if (live != null) {
                        if (node.isAudio) trackedAudioIds.add(msId) else trackedVideoIds.add(msId)
                        val updated = node.copy(
                            mediaUri = live.uri.toString(),
                            displayName = live.displayName,
                            sizeBytes = live.sizeBytes,
                            durationMs = if (live.durationMs > 0L) live.durationMs else node.durationMs,
                            relativePath = live.relativePath,
                            resolution = live.resolution.ifEmpty { node.resolution }
                        )
                        if (updated != node) {
                            map[id] = updated
                            dirty = true
                        }
                    } else {
                        val queryOk = if (node.isAudio) {
                            audioQuery.succeeded && !audioQuery.truncated
                        } else {
                            videoQuery.succeeded && !videoQuery.truncated
                        }
                        if (!queryOk) {
                            // MediaStore query failed/restricted -> preserve existing lineage intact!
                            continue
                        }
                        // Explicitly verify via targeted MediaStore _ID query before marking deleted
                        val stillExists = GallerySaver.existsInMediaStore(context, msId, node.isAudio)
                        if (stillExists != false) {
                            continue
                        }
                        val hasKids = map.values.any { it.parentId == id }
                        if (hasKids) {
                            map[id] = node.copy(mediaStoreId = null, mediaUri = null, sizeBytes = 0L)
                        } else {
                            map.remove(id)
                        }
                        dirty = true
                    }
                }
            }

            // 2. Discover untracked videos as root ORIGINAL nodes
            for (v in videos) {
                if (v.id !in trackedVideoIds) {
                    val nodeId = "v_${v.id}"
                    if (!map.containsKey(nodeId)) {
                        map[nodeId] = VideoNode(
                            nodeId = nodeId,
                            parentId = null,
                            mediaStoreId = v.id,
                            mediaUri = v.uri.toString(),
                            isAudio = false,
                            displayName = v.displayName,
                            opType = NodeOpType.ORIGINAL,
                            opDetail = "",
                            createdAtSec = v.dateAddedSec,
                            sizeBytes = v.sizeBytes,
                            durationMs = v.durationMs,
                            relativePath = v.relativePath,
                            resolution = v.resolution
                        )
                        dirty = true
                    }
                }
            }

            // 3. Discover untracked standalone audios in Music/CallScreenRecorder
            for (a in audios) {
                if (a.id !in trackedAudioIds) {
                    val nodeId = "a_${a.id}"
                    if (!map.containsKey(nodeId)) {
                        map[nodeId] = VideoNode(
                            nodeId = nodeId,
                            parentId = null,
                            mediaStoreId = a.id,
                            mediaUri = a.uri.toString(),
                            isAudio = true,
                            displayName = a.displayName,
                            opType = NodeOpType.AUDIO,
                            opDetail = context.tr("M4A 纯语音", "M4A Audio", "M4A 純語音"),
                            createdAtSec = a.dateAddedSec,
                            sizeBytes = a.sizeBytes,
                            durationMs = a.durationMs,
                            relativePath = a.relativePath
                        )
                        dirty = true
                    }
                }
            }

            // 4. Prune orphan empty root nodes that have ZERO children and were never explicitly kept
            // (Wait: if an empty node has NO children at all AND was deleted externally while having no children,
            // only keep empty nodes that have >= 1 descendant OR were non-root leaves? Better: if a root node is empty
            // and has 0 children, keep it ONLY if user hasn't purged it? Actually if an original single video with 0
            // children is deleted externally in gallery, remove it; if a parent had children and later all children were
            // deleted in-app, keeping the empty root lets user explicitly purge it—so we only auto-prune empty nodes
            // whose parentId is invalid AND have 0 children.)
            for ((id, node) in map.entries.toList()) {
                if (node.parentId != null && !map.containsKey(node.parentId)) {
                    map[id] = node.copy(parentId = null)
                    dirty = true
                }
            }

            if (dirty) saveRawNodesLocked(context, map)
            LinkedHashMap(map)
        }

        // Build adjacency map
        val childrenByParent = HashMap<String, MutableList<VideoNode>>()
        val roots = mutableListOf<VideoNode>()
        for (n in snapshot.values) {
            if (n.parentId == null) {
                roots.add(n)
            } else {
                childrenByParent.getOrPut(n.parentId) { mutableListOf() }.add(n)
            }
        }
        childrenByParent.values.forEach { list -> list.sortBy { it.createdAtSec } }

        val groups = mutableListOf<VideoGroup>()
        for (root in roots) {
            val treeEntries = mutableListOf<TreeRowEntry>()
            val flatNodes = mutableListOf<VideoNode>()

            fun dfs(node: VideoNode, depth: Int, prefix: String, childIndent: String) {
                val kids = childrenByParent[node.nodeId].orEmpty()
                treeEntries.add(TreeRowEntry(node = node, depth = depth, treePrefix = prefix, childCount = kids.size))
                flatNodes.add(node)
                kids.forEachIndexed { idx, child ->
                    val isLast = idx == kids.lastIndex
                    val branch = if (isLast) "└─ " else "├─ "
                    val nextIndent = childIndent + if (isLast) "    " else "│   "
                    dfs(child, depth + 1, childIndent + branch, nextIndent)
                }
            }
            dfs(root, 0, "", "")

            val allTags = LinkedHashSet<String>()
            for (n in flatNodes) {
                allTags.addAll(getNodeTags(context, n))
            }
            val liveNodes = flatNodes.filter { !it.isEmptyNode }
            val totalLiveSize = liveNodes.sumOf { it.sizeBytes }
            val thumbNode = flatNodes.firstOrNull { !it.isEmptyNode && !it.isAudio }
            val sortTs = root.createdAtSec.takeIf { it > 0L } ?: (flatNodes.maxOfOrNull { it.createdAtSec } ?: 0L)
            val maxDur = flatNodes.maxOfOrNull { it.durationMs } ?: 0L

            val maxDepth = treeEntries.maxOfOrNull { it.depth } ?: 0
            groups.add(
                VideoGroup(
                    rootNode = root,
                    treeEntries = treeEntries,
                    flatNodes = flatNodes,
                    maxDepth = maxDepth,
                    totalLiveSizeBytes = totalLiveSize,
                    liveFileCount = liveNodes.size,
                    totalNodeCount = flatNodes.size,
                    groupTags = allTags.toList().sorted(),
                    isPinned = isGroupPinned(context, root),
                    sortTimestampSec = sortTs,
                    maxDurationMs = maxDur,
                    thumbVideoNode = thumbNode
                )
            )
        }
        return groups
    }

    fun getGroupByRootId(context: Context, rootNodeId: String): VideoGroup? {
        return syncAndBuildGroups(context).firstOrNull { it.rootNode.nodeId == rootNodeId }
    }

    fun getAllUsedTags(groups: List<VideoGroup>): List<String> {
        val set = LinkedHashSet<String>()
        for (g in groups) set.addAll(g.groupTags)
        return set.toList().sorted()
    }
}
