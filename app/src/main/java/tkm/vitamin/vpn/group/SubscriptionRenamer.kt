package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.GroupSort
import tkm.vitamin.vpn.database.GroupSortAction
import tkm.vitamin.vpn.database.GroupSortMethod
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ui.PinnedServers
import tkm.vitamin.vpn.ui.warp.WarpProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The names of a subscription's servers: "Vitamin 1", "Vitamin 2", ... in the order the list shows them, whatever
 * the provider called them. Only the `name` column is written: the stored JSON stays what the refresh's diff compares,
 * so a server that did not change is still the same server to it.
 *
 * With dense positions the whole group is named by one statement, however many servers it holds; otherwise the rows
 * are written in transactions, a few thousand at a time.
 */
object SubscriptionRenamer {

    const val PREFIX = "Vitamin "

    /** Rows per transaction when the group's positions are not dense. */
    private const val CHUNK = 10_000

    /**
     * A kept sort by name would undo the numbering (Vitamin 1, Vitamin 10, Vitamin 100...): the group goes back to
     * its own order. Call it before anything queues a resort of [groupId].
     */
    suspend fun stopNameSort(groupId: Long) = withContext(Dispatchers.IO) {
        val group = GroupRepo.get(groupId) ?: return@withContext
        if (group.sort.method == GroupSortMethod.BY_NAME) GroupSort.setSort(groupId, GroupSortAction())
    }

    /** Names the servers of subscription [groupId] by their position; the auto selectors keep their own names. */
    suspend fun rename(groupId: Long) = withContext(Dispatchers.IO) { renumber(groupId) }

    /**
     * The naming itself, for the callers that already read the database (the sort worker, after a sort that moved
     * a subscription's servers); other groups are left alone.
     */
    fun renumber(groupId: Long) {
        if (GroupRepo.get(groupId)?.isSubscription != true) return
        val dao = SagerDatabase.proxyDao
        val rows = dao.getNamesByGroup(groupId)
        if (rows.isEmpty()) return
        // The WARP server keeps its name and its place: the numbering goes on around it.
        val warp = WarpProfile.id()
        // The order the home screen lists them in: the auto selectors, the pinned servers, then the rest.
        val pinned = PinnedServers.ids().intersect(rows.mapTo(HashSet()) { it.id })
        val ordered = if (pinned.isEmpty()) rows else rows.sortedBy {
            if (it.type == SubscriptionRefresh.AUTOSELECTOR) 0 else if (it.id in pinned) 1 else 2
        }
        val first = ordered.indexOfFirst { it.type != SubscriptionRefresh.AUTOSELECTOR }
        if (first < 0) return
        val selectors = rows.count { it.type == SubscriptionRefresh.AUTOSELECTOR }
        // Dense positions with the auto selectors at the head: the number is the position, and one statement
        // names the whole group, however many servers it holds.
        if (pinned.isEmpty() && warp == 0L && first == selectors && dao.isDense(groupId)) {
            dao.renameByOrder(groupId, SubscriptionRefresh.AUTOSELECTOR, PREFIX, first.toLong())
            return
        }
        val pending = ArrayList<Pair<Long, String>>()
        var number = 0
        for (row in ordered) {
            if (row.type == SubscriptionRefresh.AUTOSELECTOR || row.id == warp) continue
            number++
            val name = PREFIX + number
            if (row.name != name) pending.add(row.id to name)
        }
        for (part in pending.chunked(CHUNK)) {
            SagerDatabase.instance.runInTransaction {
                for ((id, name) in part) dao.rename(id, name)
            }
        }
    }
}
