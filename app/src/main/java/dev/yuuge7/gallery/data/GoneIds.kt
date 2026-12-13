package dev.yuuge7.gallery.data

/**
 * Decides which indexed photos are really gone from the device, so their labels and faces can be
 * removed. Getting this wrong deletes people's names, so every doubt keeps the index.
 */
object GoneIds {
    /**
     * Ids of [known] that are neither [live] nor in the trash. [trashed] is read only when something
     * is missing; null means the query failed, and then nothing counts as gone. Nothing counts as gone
     * unless [fullyReadable] says storage is mounted and access is full: otherwise an unmounted volume
     * or access cut down to "selected photos" would make every photo it hides look deleted.
     */
    suspend fun find(
        known: Collection<Long>,
        live: Set<Long>,
        trashed: suspend () -> Set<Long>?,
        fullyReadable: () -> Boolean,
    ): List<Long> {
        val missing = known.filter { it !in live }
        if (missing.isEmpty()) return emptyList()
        if (!fullyReadable()) return emptyList()
        val inTrash = trashed() ?: return emptyList()
        return missing.filter { it !in inTrash }
    }
}
