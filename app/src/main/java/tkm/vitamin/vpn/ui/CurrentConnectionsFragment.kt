package tkm.vitamin.vpn.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.TextUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.RouteManager
import tkm.vitamin.vpn.route.OutboundIds
import tkm.vitamin.vpn.route.RouteRule
import tkm.vitamin.vpn.route.RouteSource
import tkm.vitamin.vpn.route.RuleEnv
import tkm.vitamin.vpn.route.SimpleRules
import tkm.vitamin.vpn.ktx.needReload
import tkm.vitamin.vpn.ktx.snackbar
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.widget.applyInsetMargin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class CurrentConnectionsFragment : ToolbarFragment(R.layout.layout_current_connections) {
    private lateinit var list: RecyclerView
    private lateinit var message: TextView
    private val processes = mutableMapOf<String, String>()
    private val expanded = mutableSetOf<String>()
    private var subscription: Job? = null
    private var activeRows = emptyList<ActiveConnection>()
    private var feedProfile = 0L
    private var profileName = ""
    private var pendingRule: Pair<Long, String>? = null
    private val profilePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
        val pending = pendingRule.also { pendingRule = null }
        if (result.resultCode == android.app.Activity.RESULT_OK && id > 0L && pending != null) addRule(pending.first, pending.second, id)
    }
    private val adapter = ConnectionAdapter(
        toggle = { key -> if (!expanded.add(key)) expanded.remove(key); render() },
        menu = ::showConnectionMenu,
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar?.setTitle(R.string.home_connections)
        list = view.findViewById(R.id.current_connection_list)
        list.applyInsetMargin(bottom = true, horizontal = true)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        list.itemAnimator = null
        MobilePalette.showScrollIndicator(list)
        message = view.findViewById(R.id.current_connection_message)
        message.setTextColor(MobilePalette.muted)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                onServiceStateChanged()
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    subscription?.cancel()
                }
            }
        }
    }

    fun onServiceStateChanged() {
        if (view == null || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!DataStore.serviceState.connected || !DataStore.apiDashboardEnabled) {
            subscription?.cancel()
            subscription = null
            activeRows = emptyList()
            adapter.submitList(emptyList())
            showStatus(if (DataStore.serviceState.connected) R.string.connections_unavailable else R.string.connections_stopped)
            return
        }
        val profile = DataStore.currentProfile
        if (subscription?.isActive == true && profile == feedProfile) return
        subscription?.cancel()
        feedProfile = profile
        showStatus(R.string.connecting)
        subscription = viewLifecycleOwner.lifecycleScope.launch {
            profileName = withContext(Dispatchers.IO) { ProfileManager.getProfile(profile)?.displayName().orEmpty() }
            ConnectionFeed.subscribe(DataStore.coreBoxApiPort, DataStore.coreBoxApiSecret)
                .conflate()
                .retryWhen { cause, _ ->
                    if (cause !is IOException) return@retryWhen false
                    showStatus(R.string.connections_unavailable)
                    delay(1500)
                    true
                }
                .collect {
                    activeRows = it
                    render()
                    delay(400)
                }
        }
    }

    /** For the UI test: the rows a feed update would bring. */
    @androidx.annotation.VisibleForTesting
    internal fun showConnections(rows: List<ActiveConnection>) {
        activeRows = rows
        render()
    }

    private fun showStatus(text: Int) {
        message.setText(text)
        message.visibility = View.VISIBLE
        list.visibility = View.GONE
    }

    private fun render() {
        if (activeRows.isEmpty()) {
            showStatus(R.string.connections_empty)
            return
        }
        message.visibility = View.GONE
        list.visibility = View.VISIBLE
        val groups = activeRows.groupBy { it.process }
        // A process's connections open inside its own row, not as rows of their own.
        val rows = groups.entries.sortedBy { displayProcess(it.key) }.map { (process, connections) ->
            val open = process in expanded
            val title = "${if (open) "▾" else "▸"}  ${displayProcess(process)} (${connections.size})"
            val route = connections.map { displayRoute(it.route) }.distinct().singleOrNull().orEmpty()
            val traffic = traffic(connections.sumOf { it.upload }, connections.sumOf { it.download })
            Line("group:$process", title, listOf(route, traffic).filter(String::isNotBlank).joinToString("  ·  "), process,
                if (open) connections.map {
                    Child(it.id, it.destination.ifEmpty { "—" }, listOf(it.protocol, displayRoute(it.route), traffic(it.upload, it.download))
                        .filter(String::isNotBlank).joinToString("  ·  "))
                } else emptyList())
        }
        adapter.submitList(rows)
    }

    private data class RuleTarget(val line: String, val label: String)

    private fun showConnectionMenu(anchor: View, process: String, connectionId: String?) {
        val connections = activeRows.filter { it.process == process }
        val connection = if (connectionId == null) null else connections.firstOrNull { it.id == connectionId } ?: return
        val host = connection?.let { SimpleRules.hostOf(it.destination) }.orEmpty()
        val targets = ArrayList<RuleTarget>()
        if (host.isNotBlank()) SimpleRules.lines(host).forEach { targets += RuleTarget(it, SimpleRules.label(it)) }
        val installed = process.isNotBlank() && runCatching {
            requireContext().packageManager.getApplicationInfo(process, 0)
        }.isSuccess
        if (installed) targets += RuleTarget("package:$process", getString(R.string.route_rule_apps) + ": " + displayProcess(process))

        viewLifecycleOwner.lifecycleScope.launch {
            val routeInfo = withContext(Dispatchers.IO) {
                val route = RouteManager.get(RouteManager.activeRouteId()) ?: RouteManager.current()
                val runningGroup = ProfileManager.getProfile(ProfileManager.runningProfileId())?.let { GroupRepo.get(it.groupId) }
                val owner = GroupRepo.get(route.source_gid)
                val blocked = when {
                    RouteSource.of(runningGroup).providerLocked -> true
                    route.is_raw || route.prevent_modifications -> true
                    route.is_remote && route.auto_update -> true
                    owner != null && owner.importSubRoute -> true
                    else -> false
                }
                Triple(route.id, route.name.ifBlank { "#${route.id}" }, blocked)
            }
            if (!isAdded || !anchor.isAttachedToWindow) return@launch
            val popup = PopupMenu(requireContext(), anchor)
            connection?.rule?.takeIf(String::isNotBlank)?.let {
                popup.menu.add(getString(R.string.connections_matched_rule, it.take(100))).isEnabled = false
            }
            if (targets.isNotEmpty()) {
                val root = popup.menu.addSubMenu(getString(R.string.connections_add_rule_to_route, routeInfo.second))
                if (routeInfo.third) {
                    root.add(R.string.connections_route_unavailable).isEnabled = false
                } else {
                    targets.forEach { target ->
                        val choices = root.addSubMenu(target.label)
                        choices.add(R.string.provider_route_direct).setOnMenuItemClickListener {
                            addRule(routeInfo.first, target.line, OutboundIds.DIRECT); true
                        }
                        choices.add(R.string.route_proxy).setOnMenuItemClickListener {
                            addRule(routeInfo.first, target.line, OutboundIds.PROXY); true
                        }
                        choices.add(R.string.connections_block_target).setOnMenuItemClickListener {
                            addRule(routeInfo.first, target.line, OutboundIds.BLOCK); true
                        }
                        if (DataStore.enableWarp) choices.add(R.string.connections_warp_bypass).setOnMenuItemClickListener {
                            addRule(routeInfo.first, target.line, OutboundIds.WARP_BYPASS); true
                        }
                        choices.add(R.string.connections_choose_profile).setOnMenuItemClickListener {
                            pendingRule = routeInfo.first to target.line
                            profilePicker.launch(android.content.Intent(requireContext(), ProfileSelectActivity::class.java))
                            true
                        }
                    }
                }
            }
            if (host.isNotBlank()) popup.menu.add(R.string.connections_copy_address).setOnMenuItemClickListener {
                if (SagerNet.trySetPrimaryClip(host)) snackbar(getString(R.string.connections_copied)).show()
                true
            }
            if (installed) popup.menu.add(R.string.connections_copy_package).setOnMenuItemClickListener {
                if (SagerNet.trySetPrimaryClip(process)) snackbar(getString(R.string.connections_copied)).show()
                true
            }
            if (connection != null) popup.menu.add(R.string.connections_close_one).setOnMenuItemClickListener {
                closeConnections(listOf(connection.id)); true
            } else if (connections.isNotEmpty()) popup.menu.add(getString(R.string.connections_close_app, connections.size)).setOnMenuItemClickListener {
                android.app.AlertDialog.Builder(requireContext())
                    .setMessage(getString(R.string.connections_close_confirm, displayProcess(process), connections.size))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.connections_close_app_button) { _, _ -> closeConnections(connections.map { it.id }) }
                    .show()
                true
            }
            popup.menu.add(R.string.connections_expand_all).setOnMenuItemClickListener {
                activeRows.mapTo(expanded) { it.process }; render(); true
            }
            popup.menu.add(R.string.connections_collapse_all).setOnMenuItemClickListener {
                expanded.clear(); render(); true
            }
            popup.show()
        }
    }

    private fun addRule(routeId: Long, line: String, outbound: Long) {
        viewLifecycleOwner.lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                val route = RouteManager.get(routeId) ?: return@withContext getString(R.string.connections_route_unavailable)
                val profileName = if (outbound > 0) ProfileManager.getProfile(outbound)?.displayName().orEmpty() else ""
                if (outbound > 0) {
                    val issue = RouteRule.outboundProblem(outbound, RuleEnv.storedProfiles())
                    if (issue.isNotEmpty()) return@withContext issue
                }
                if (!SimpleRules.add(route, line, outbound, profileName)) return@withContext line
                RouteManager.save(route)
                ""
            }
            if (error.isNotEmpty()) snackbar(error).show() else needReload()
        }
    }

    private fun closeConnections(ids: List<String>) {
        val port = DataStore.coreBoxApiPort
        val secret = DataStore.coreBoxApiSecret
        viewLifecycleOwner.lifecycleScope.launch {
            val closed = withContext(Dispatchers.IO) { runCatching { ConnectionFeed.close(port, secret, ids) }.getOrDefault(false) }
            if (!closed && view != null) snackbar(getString(R.string.connections_close_failed)).show()
        }
    }

    private fun displayRoute(route: String): String =
        route.split(" → ").joinToString(" → ") {
            if (it == "proxy" && profileName.isNotBlank()) profileName else it
        }

    private fun displayProcess(process: String): String {
        if (process.isBlank()) return getString(R.string.connections_unknown_app)
        return processes.getOrPut(process) {
            val pm = requireContext().packageManager
            try { pm.getApplicationLabel(pm.getApplicationInfo(process, 0)).toString() }
            catch (_: PackageManager.NameNotFoundException) { process }
        }
    }

    private fun traffic(upload: Long, download: Long) =
        "↑ ${Formatter.formatShortFileSize(requireContext(), upload)}  ↓ ${Formatter.formatShortFileSize(requireContext(), download)}"

    private data class Child(val id: String, val title: String, val summary: String)
    private data class Line(val id: String, val title: String, val summary: String, val group: String, val children: List<Child>)

    private class ConnectionAdapter(
        private val toggle: (String) -> Unit,
        private val menu: (View, String, String?) -> Unit,
    ) : ListAdapter<Line, Row>(
        object : DiffUtil.ItemCallback<Line>() {
            override fun areItemsTheSame(oldItem: Line, newItem: Line) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Line, newItem: Line) = oldItem == newItem
            // The numbers change every second: they are taken in place, so a long press is not cut off by a rebind.
            override fun getChangePayload(oldItem: Line, newItem: Line): Any? = PAYLOAD
        },
    ) {
        companion object {
            private val PAYLOAD = Any()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Row(parent.context)
        override fun onBindViewHolder(holder: Row, position: Int) {
            val row = getItem(position)
            holder.title.text = row.title
            holder.summary.text = row.summary
            holder.itemView.setOnClickListener { toggle(row.group) }
            holder.itemView.setOnLongClickListener { menu(it, row.group, null); true }
            holder.bind(row.children) { view, id -> menu(view, row.group, id) }
        }

        override fun onBindViewHolder(holder: Row, position: Int, payloads: MutableList<Any>) {
            val row = getItem(position)
            if (payloads.isNotEmpty() && payloads.all { it === PAYLOAD } && holder.update(row)) return
            onBindViewHolder(holder, position)
        }
    }

    private class Row(context: Context) : RecyclerView.ViewHolder(LinearLayout(context)) {
        val title = TextView(context)
        val summary = TextView(context)
        private val children = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private var boundChildren = emptyList<String>()
        private fun dp(value: Int) = (value * itemView.resources.displayMetrics.density).toInt()

        /** New numbers in place; false when the rows differ in shape and a full bind is needed. */
        fun update(row: Line): Boolean {
            title.text = row.title
            summary.text = row.summary
            // The views answer for the connections they were bound to, so a different set needs a full bind.
            if (row.children.map { it.id } != boundChildren) return false
            if (children.childCount != row.children.size * 2) return false
            for ((index, item) in row.children.withIndex()) {
                val container = children.getChildAt(index * 2 + 1) as? LinearLayout ?: return false
                if (container.childCount != 2) return false
                (container.getChildAt(0) as? TextView)?.text = item.title
                (container.getChildAt(1) as? TextView)?.text = item.summary
            }
            return true
        }

        fun bind(items: List<Child>, menu: (View, String) -> Unit) {
            val context = itemView.context
            boundChildren = items.map { it.id }
            children.removeAllViews()
            children.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            for (item in items) {
                children.addView(View(context).apply {
                    setBackgroundColor(MobilePalette.muted and 0x33FFFFFF)
                    layoutParams = LinearLayout.LayoutParams(-1, 1).apply { setMargins(0, dp(7), 0, dp(7)) }
                })
                children.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = item.title; setTextColor(MobilePalette.text); textSize = 14f
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(TextView(context).apply {
                        text = item.summary; setTextColor(MobilePalette.muted); textSize = 12f
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                    })
                    setOnLongClickListener { menu(it, item.id); true }
                })
            }
        }

        init {
            val row = itemView as LinearLayout
            row.orientation = LinearLayout.VERTICAL
            row.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(16), 0, dp(16), dp(6)) }
            row.background = MobilePalette.rowShape(context)
            row.setPadding(dp(14), dp(9), dp(14), dp(9))
            title.setTextColor(MobilePalette.text)
            title.textSize = 15f
            title.setTypeface(null, android.graphics.Typeface.BOLD)
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
            summary.setTextColor(MobilePalette.muted)
            summary.textSize = 12f
            summary.maxLines = 2
            summary.ellipsize = TextUtils.TruncateAt.END
            row.addView(title)
            row.addView(summary)
            row.addView(children)
            row.isClickable = true
            row.isFocusable = true
        }
    }
}
