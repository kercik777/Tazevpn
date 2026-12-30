package tkm.vitamin.vpn.ui

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.outbound.types.Dnstt
import tkm.vitamin.vpn.outbound.types.MasterDns
import tkm.vitamin.vpn.outbound.types.XrayVless
import tkm.vitamin.vpn.scan.IpListsRepo
import tkm.vitamin.vpn.scan.IpScan
import tkm.vitamin.vpn.scan.IpScanRunner
import tkm.vitamin.vpn.scan.IpScansRepo
import tkm.vitamin.vpn.scan.WarpScanIdentity
import java.util.UUID

/**
 * Runs resumable passes over saved IP lists through the active core's safe physical egress: a WARP handshake with the
 * stored identity, a DNS-tunnel profile's own probe, or plain TCP reachability.
 */
class IpScansActivity : ThemedActivity() {
    private lateinit var rows: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private var scans: List<IpScan> = emptyList()
    private val jobs = HashMap<Long, Job>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.ipscan_title)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList())
        val notice = TextView(this).apply {
            text = getString(R.string.ipscan_tcp_notice) + "\n" + getString(R.string.ipscan_controls_hint)
            setPadding(24, 12, 24, 12)
        }
        rows = ListView(this).apply {
            adapter = this@IpScansActivity.adapter
            setOnItemClickListener { _, _, position, _ -> scans.getOrNull(position)?.let(::toggleScan) }
            setOnItemLongClickListener { _, _, position, _ -> scans.getOrNull(position)?.let(::confirmDelete); true }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(notice)
            addView(Button(this@IpScansActivity).apply {
                text = getString(R.string.ipscan_new)
                setOnClickListener { createScan() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(rows, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            scans = withContext(Dispatchers.IO) { IpScansRepo.getAll() }
            adapter.clear()
            adapter.addAll(scans.map { scan ->
                val status = getString(statusString(scan.status))
                val summary = getString(R.string.ipscan_row_summary, scan.name, status, scan.cursor, scan.total, scan.found)
                if (scan.lastError.isBlank()) summary else "$summary\n${getString(R.string.ipscan_row_error, scan.lastError.take(160))}"
            })
        }
    }

    private fun statusString(status: IpScan.Status): Int = when (status) {
        IpScan.Status.Idle -> R.string.ipscan_status_idle
        IpScan.Status.Running -> R.string.ipscan_status_running
        IpScan.Status.Paused -> R.string.ipscan_status_paused
        IpScan.Status.Completed -> R.string.ipscan_status_completed
        IpScan.Status.Failed -> R.string.ipscan_status_failed
    }

    private fun createScan() {
        lifecycleScope.launch {
            val lists = withContext(Dispatchers.IO) { IpListsRepo.getAllIpLists() }
            if (lists.isEmpty()) {
                Toast.makeText(this@IpScansActivity, R.string.ipscan_no_lists, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val resolverProfiles = withContext(Dispatchers.IO) {
                SagerDatabase.proxyDao.getAll().filter { profile ->
                    when (val outbound = profile.outbound) {
                        is Dnstt, is MasterDns -> true
                        is XrayVless -> outbound.streamSetting.isXdns()
                        else -> false
                    }
                }
            }
            val name = EditText(this@IpScansActivity).apply {
                hint = getString(R.string.ipscan_name)
                setSingleLine()
            }
            val stopAfterInput = EditText(this@IpScansActivity).apply {
                hint = getString(R.string.ipscan_stop_after)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setSingleLine()
            }
            val spinner = Spinner(this@IpScansActivity).apply {
                adapter = ArrayAdapter(this@IpScansActivity, android.R.layout.simple_spinner_dropdown_item,
                    lists.map { "${it.name} (${it.entryCount})" })
            }
            val scanKinds = buildList {
                add(getString(R.string.ipscan_kind_warp_handshake))
                if (resolverProfiles.isNotEmpty()) add(getString(R.string.ipscan_kind_resolver_dns))
            }
            val kindSpinner = Spinner(this@IpScansActivity).apply {
                adapter = ArrayAdapter(this@IpScansActivity, android.R.layout.simple_spinner_dropdown_item, scanKinds)
            }
            val profileSpinner = Spinner(this@IpScansActivity).apply {
                adapter = ArrayAdapter(
                    this@IpScansActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    resolverProfiles.map { "${it.name ?: it.displayName()} · ${it.displayType()}" },
                )
            }
            val profilePicker = LinearLayout(this@IpScansActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                addView(TextView(this@IpScansActivity).apply { text = getString(R.string.ipscan_resolver_profile) })
                addView(profileSpinner)
            }
            kindSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    profilePicker.visibility = if (position == 1) View.VISIBLE else View.GONE
                }
            }
            val content = LinearLayout(this@IpScansActivity).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(name)
                addView(TextView(this@IpScansActivity).apply { text = getString(R.string.ipscan_kind_label) })
                addView(kindSpinner)
                addView(profilePicker)
                addView(TextView(this@IpScansActivity).apply { text = getString(R.string.ipscan_stop_after_label) })
                addView(stopAfterInput)
                addView(TextView(this@IpScansActivity).apply {
                    text = getString(R.string.ipscan_base_list)
                    gravity = Gravity.START
                    setPadding(0, pad / 2, 0, 0)
                })
                addView(spinner)
            }
            val dialog = AlertDialog.Builder(this@IpScansActivity)
                .setTitle(R.string.ipscan_new)
                .setView(content)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val scanName = name.text.toString().trim()
                    if (scanName.isEmpty()) {
                        name.error = getString(R.string.ipscan_name_required)
                        return@setOnClickListener
                    }
                    val source = lists.getOrNull(spinner.selectedItemPosition) ?: return@setOnClickListener
                    val kind = if (kindSpinner.selectedItemPosition == 1) IpScan.Kind.Resolver else IpScan.Kind.Warp
                    val config = IpScan.defaultConfig(kind)
                    val stopAfterText = stopAfterInput.text.toString().trim()
                    if (stopAfterText.isNotEmpty()) {
                        val stopAfter = stopAfterText.toIntOrNull()
                        if (stopAfter == null || stopAfter !in 0..1_000_000_000) {
                            stopAfterInput.error = getString(R.string.ipscan_stop_after_invalid)
                            return@setOnClickListener
                        }
                        config.stopAfter = stopAfter
                    }
                    if (kind == IpScan.Kind.Warp) {
                        when (WarpScanIdentity.blocker()) {
                            WarpScanIdentity.Blocker.Masque -> {
                                Toast.makeText(this@IpScansActivity, R.string.ipscan_warp_masque, Toast.LENGTH_LONG).show()
                                return@setOnClickListener
                            }

                            WarpScanIdentity.Blocker.Missing -> {
                                Toast.makeText(this@IpScansActivity, R.string.ipscan_warp_missing, Toast.LENGTH_LONG).show()
                                return@setOnClickListener
                            }

                            null -> Unit
                        }
                    }
                    if (kind == IpScan.Kind.Resolver) {
                        val resolver = resolverProfiles.getOrNull(profileSpinner.selectedItemPosition)
                        if (resolver == null) {
                            Toast.makeText(this@IpScansActivity, R.string.ipscan_resolver_required, Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        config.resolverProfileId = resolver.id
                    }
                    val scan = IpScan(
                        name = scanName,
                        kind = kind,
                        baseListId = source.id,
                        config = config,
                    )
                    lifecycleScope.launch(Dispatchers.IO) {
                        val saved = IpScansRepo.create(scan)
                        withContext(Dispatchers.Main) {
                            dialog.dismiss()
                            if (!saved) Toast.makeText(this@IpScansActivity, R.string.ipscan_create_failed, Toast.LENGTH_LONG).show()
                            reload()
                        }
                    }
                }
            }
            dialog.show()
        }
    }

    private fun toggleScan(scan: IpScan) {
        jobs[scan.id]?.let { job ->
            job.cancel(CancellationException("User paused the scan"))
            return
        }
        if (scan.status == IpScan.Status.Running) {
            Toast.makeText(this, R.string.ipscan_status_running, Toast.LENGTH_SHORT).show()
            return
        }
        val sessionId = UUID.randomUUID().toString()
        jobs[scan.id] = lifecycleScope.launch {
            try {
                val outcome = IpScanRunner.runInitial(scan.id, sessionId)
                Toast.makeText(
                    this@IpScansActivity,
                    getString(R.string.ipscan_run_result, getString(statusString(outcome.status)), outcome.cursor, outcome.total),
                    Toast.LENGTH_LONG,
                ).show()
            } catch (_: CancellationException) {
                // The runner persisted Paused; the screen may be rotating or the user paused it.
            } catch (e: Exception) {
                Toast.makeText(this@IpScansActivity, e.message ?: getString(R.string.ipscan_status_failed), Toast.LENGTH_LONG).show()
            } finally {
                jobs.remove(scan.id)
                reload()
            }
        }
        reload()
    }

    private fun confirmDelete(scan: IpScan) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.ipscan_delete_confirm, scan.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    jobs[scan.id]?.let { job ->
                        job.cancel(CancellationException("Scan deleted"))
                        job.cancelAndJoin()
                    }
                    withContext(Dispatchers.IO) { IpScansRepo.delete(scan.id) }
                    reload()
                }
            }
            .show()
    }
}
