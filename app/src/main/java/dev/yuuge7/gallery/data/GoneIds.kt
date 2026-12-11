package dev.yuuge7.gallery.data

/**
 * Decides which indexed photos are really gone from the device, so their labels and faces can be
 * removed. Getting this wrong deletes people's names, so every doubt keeps the index.
 */
object GoneIds {
    /**
     * Ids of [known] that are neither [live] nor in the trash. [trashed] is read only when something
     * is missing; null means the query failed, and then nothing counts as gone. An empty library
     * (nothing live, nothing in the trash) counts only when [fullyReadable] says storage is mounted
     * and access is full: otherwise an unmounted volume or lost access would look like "all deleted".
     */
    suspend fun find(
        known: Collection<Long>,
        live: Set<Long>,
        trashed: suspend () -> Set<Long>?,
        fullyReadable: () -> Boolean,
    ): List<Long> {
        val missing = known.filter { it !in live }
        if (missing.isEmpty()) return emptyList()
        val inTrash = trashed() ?: return emptyList()
        if (live.isEmpty() && inTrash.isEmpty() && !fullyReadable()) return emptyList()
        return missing.filter { it !in inTrash }
    }
}
