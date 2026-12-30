package tkm.vitamin.vpn.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.withContext
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.scan.DefaultIpLists
import tkm.vitamin.vpn.scan.IpList
import tkm.vitamin.vpn.scan.IpListParse
import tkm.vitamin.vpn.scan.IpListUpdater
import tkm.vitamin.vpn.scan.IpListsRepo

/** Vitamin screen for creating and maintaining reusable IP lists; scan workflows can build on the same repository. */
class IpListsActivity : ThemedActivity() {
    private lateinit var rows: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private var lists = emptyList<IpList>()

    private companion object {
        /** A manual file bigger than this is refused: an IP list is text, not a payload. */
        const val MAX_IMPORT_BYTES = 16L * 1024 * 1024
        const val MAX_SHOWN_PROBLEMS = 8
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.iplist_title)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList())
        val empty = android.widget.TextView(this).apply {
            text = getString(R.string.iplist_empty)
            gravity = Gravity.CENTER
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val actions = LinearLayout(this@IpListsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(Button(this@IpListsActivity).apply {
                    text = getString(R.string.iplist_new)
                    setOnClickListener { editList(null) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(this@IpListsActivity).apply {
                    text = getString(R.string.ipscan_open)
                    setOnClickListener { startActivity(Intent(this@IpListsActivity, IpScansActivity::class.java)) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(this@IpListsActivity).apply {
                    text = getString(R.string.iplist_import_files)
                    setOnClickListener { importPick.launch(arrayOf("*/*")) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(this@IpListsActivity).apply {
                    text = getString(R.string.iplist_add_defaults)
                    setOnClickListener { addDefaults() }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(this@IpListsActivity).apply {
                    text = getString(R.string.iplist_refresh_all)
                    setOnClickListener {
                        lifecycleScope.launch(Dispatchers.IO) {
                            IpListUpdater.refreshAll(onlyAuto = false)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@IpListsActivity, R.string.iplist_refresh_started, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(actions)
            addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            rows = ListView(this@IpListsActivity).apply {
                adapter = this@IpListsActivity.adapter
                emptyView = empty
                setOnItemClickListener { _, _, position, _ ->
                    lists.getOrNull(position)?.let { header ->
                        lifecycleScope.launch {
                            val full = withContext(Dispatchers.IO) { IpListsRepo.getIpList(header.id) }
                            full?.let(::editList)
                        }
                    }
                }
                setOnItemLongClickListener { _, _, position, _ ->
                    lists.getOrNull(position)?.let(::confirmDelete)
                    true
                }
            }
            addView(rows, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    /** Puts back the seeded lists (WARP ranges, resolvers) the user deleted; says so when they are all present. */
    private fun addDefaults() {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { DefaultIpLists.ensureAll() }
            if (added == 0) {
                Toast.makeText(this@IpListsActivity, R.string.iplist_defaults_present, Toast.LENGTH_SHORT).show()
                return@launch
            }
            reload()
        }
    }

    private fun reload() {
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { IpListsRepo.getAllIpLists() }
            lists = fresh
            adapter.clear()
            adapter.addAll(fresh.map { list ->
                val remote = if (list.isRemote) getString(R.string.iplist_remote_badge) else getString(R.string.iplist_manual_badge)
                "${list.name}  ·  ${list.entryCount}  ·  $remote"
            })
        }
    }

    private fun editList(existing: IpList?) {
        val name = EditText(this).apply {
            hint = getString(R.string.iplist_name)
            setSingleLine()
            setText(existing?.name.orEmpty())
        }
        val source = EditText(this).apply {
            hint = getString(R.string.iplist_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(existing?.takeIf { it.isRemote }?.source.orEmpty())
        }
        val automatic = CheckBox(this).apply {
            text = getString(R.string.iplist_auto_update)
            isChecked = existing?.autoUpdate == true
        }
        val entries = EditText(this).apply {
            hint = getString(R.string.iplist_entries_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5
            gravity = Gravity.TOP
            setText(existing?.entries?.joinToString("\n", transform = IpListParse::formatEntry).orEmpty())
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(name)
            addView(source)
            addView(automatic)
            addView(entries)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.iplist_new else R.string.iplist_edit)
            .setView(scroll)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val listName = name.text.toString().trim()
                val url = source.text.toString().trim()
                if (listName.isEmpty()) {
                    name.error = getString(R.string.iplist_name_required)
                    return@setOnClickListener
                }
                val parsed = if (url.isEmpty()) IpListParse.parseIpListText(entries.text.toString()) else null
                if (parsed != null && parsed.entries.isEmpty() && entries.text.isNotBlank()) {
                    entries.error = getString(R.string.iplist_error_no_addresses)
                    return@setOnClickListener
                }
                // What the parser dropped is said once, before the list is saved: a typo must not vanish silently.
                if (parsed != null && parsed.rejected > 0) {
                    Toast.makeText(
                        this@IpListsActivity,
                        getString(R.string.iplist_import_skipped, parsed.rejected, parsed.samples.joinToString(", ")),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                dialog.dismiss()
                saveList(existing, listName, url, automatic.isChecked, parsed?.entries.orEmpty())
            }
        }
        dialog.show()
    }

    private fun saveList(existing: IpList?, name: String, source: String, autoUpdate: Boolean, manualEntries: List<tkm.vitamin.vpn.scan.IpListEntry>) {
        lifecycleScope.launch {
            val savedId = withContext(Dispatchers.IO) {
                val list = (existing ?: IpList()).apply {
                    this.name = name
                    role = IpList.Role.User
                    relatedTestId = -1L
                    sourceKind = if (source.isEmpty()) IpList.SourceKind.Manual else IpList.SourceKind.Url
                    this.source = source
                    this.autoUpdate = source.isNotEmpty() && autoUpdate
                    if (source.isEmpty()) {
                        entries = manualEntries
                        entriesLoaded = true
                    }
                }
                val saved = if (list.id < 0) IpListsRepo.addIpList(list) else IpListsRepo.saveHeader(list)
                if (!saved) return@withContext -1L
                if (source.isEmpty() && list.id >= 0 && existing != null && !IpListsRepo.replaceEntries(list.id, manualEntries)) return@withContext -1L
                list.id
            }
            if (savedId < 0) {
                Toast.makeText(this@IpListsActivity, R.string.iplist_error_not_saved, Toast.LENGTH_LONG).show()
            } else {
                if (source.isNotEmpty()) IpListUpdater.refresh(savedId)
                reload()
            }
        }
    }

    private val importPick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) importLists(uris)
    }

    /** importFromFiles: every file becomes a list named after it; what could not be read is said, not dropped. */
    private fun importLists(uris: List<Uri>) {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { importListsNow(uris) }
            if (isFinishing || isDestroyed) return@launch
            AlertDialog.Builder(this@IpListsActivity)
                .setTitle(R.string.iplist_import_title)
                .setMessage(report)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            reload()
        }
    }

    private fun importListsNow(uris: List<Uri>): String {
        val taken = IpListsRepo.getAllIpLists().mapTo(HashSet()) { it.name }
        val problems = ArrayList<String>()
        var created = 0
        var imported = 0L
        for (uri in uris) {
            val fileName = displayNameOf(uri).ifEmpty { getString(R.string.iplist_new) }
            val base = fileName.substringBeforeLast('.', fileName).trim().ifEmpty { getString(R.string.iplist_new) }
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (error: Exception) {
                null
            }
            if (bytes == null) {
                problems.add("$fileName: ${getString(R.string.iplist_import_unreadable)}")
                continue
            }
            if (bytes.size > MAX_IMPORT_BYTES) {
                problems.add("$fileName: ${getString(R.string.iplist_import_too_big, MAX_IMPORT_BYTES / (1024 * 1024))}")
                continue
            }
            val outcome = IpListUpdater.parseImportBytes(bytes)
            if (outcome.error.isNotEmpty()) {
                problems.add("$fileName: ${outcome.error}")
                continue
            }
            if (outcome.entries.isEmpty()) {
                problems.add("$fileName: ${getString(R.string.iplist_error_no_addresses)}")
                continue
            }
            var name = base
            var suffix = 2
            while (name in taken) {
                name = "$base ($suffix)"
                suffix++
            }
            val list = IpList().apply {
                this.name = name
                role = IpList.Role.User
                relatedTestId = -1L
                sourceKind = IpList.SourceKind.Manual
                source = ""
                autoUpdate = false
                entries = outcome.entries
                entriesLoaded = true
            }
            if (!IpListsRepo.addIpList(list)) {
                problems.add("$fileName: ${getString(R.string.iplist_error_not_saved)}")
                continue
            }
            taken.add(name)
            created++
            imported += outcome.entries.size
            if (outcome.rejected > 0) {
                problems.add("$fileName: ${getString(R.string.iplist_import_skipped, outcome.rejected, outcome.samples.joinToString(", "))}")
            }
        }
        return buildString {
            append(getString(R.string.iplist_import_report, created, imported))
            if (problems.isNotEmpty()) {
                append("\n\n")
                append(getString(R.string.iplist_import_problems))
                for (problem in problems.take(MAX_SHOWN_PROBLEMS)) {
                    append("\n• ")
                    append(problem)
                }
            }
        }
    }

    private fun displayNameOf(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun confirmDelete(list: IpList) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.iplist_delete_confirm, list.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    IpListsRepo.detachIpList(list.id)
                    IpListsRepo.deleteIpList(list.id, onlyIfDetached = true)
                    withContext(Dispatchers.Main) { reload() }
                }
            }
            .show()
    }
}
