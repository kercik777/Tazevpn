package tkm.vitamin.vpn.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.ProxyEntity
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.widget.applyInsetMargin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Picks the profile a screen refers to. The list is built here rather than handed to a selection fragment: the picker
 * opened from a dialog is a full screen and needs the group switch and the search field of its own (Rawline 1.3).
 */
class ProfileSelectActivity : ThemedActivity(R.layout.layout_current_connections) {

    companion object {
        const val EXTRA_SELECTED = "selected"
        const val EXTRA_PROFILE_ID = "id"
        const val EXTRA_ALLOW_AUTO_SELECTORS = "allowAutoSelectors"
    }

    private lateinit var list: ListView
    private lateinit var groupButton: TextView
    private lateinit var empty: TextView
    private var groups = emptyList<ProxyGroup>()
    private var profiles = emptyList<ProxyEntity>()
    private var groupIndex = 0
    private var query = ""
    private var selectedId = 0L
    private var allowAutoSelectors = false
    private var load: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val selected = intent.getParcelableExtra<ProxyEntity>(EXTRA_SELECTED)
        selectedId = selected?.id ?: DataStore.selectedProxy
        allowAutoSelectors = intent.getBooleanExtra(EXTRA_ALLOW_AUTO_SELECTORS, false)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.select_profile)
        toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
        toolbar.navigationIcon?.setTint(MobilePalette.text)
        toolbar.setNavigationOnClickListener { finish() }

        val oldList = findViewById<View>(R.id.current_connection_list)
        val frame = oldList.parent as ViewGroup
        frame.removeView(oldList)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        frame.addView(page, 0, ViewGroup.LayoutParams(-1, -1))
        page.applyInsetMargin(bottom = true, horizontal = true, ime = true)

        empty = findViewById(R.id.current_connection_message)
        empty.setText(R.string.profiles_empty)
        empty.setTextColor(MobilePalette.muted)
        empty.visibility = View.GONE

        groupButton = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(MobilePalette.text)
            background = MobilePalette.rowShape(context)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(12))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            val arrow = ContextCompat.getDrawable(context, R.drawable.ic_baseline_expand_more_24)?.mutate()?.apply {
                setTint(MobilePalette.muted)
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
            compoundDrawablePadding = dp(8)
            MobileFeedback.apply(this, radius = MobilePalette.rowDp.toFloat())
            setOnClickListener {
                if (groups.size > 1) MobileSelector.show(
                    this@ProfileSelectActivity, getString(R.string.menu_group),
                    groups.map { it.displayName() as CharSequence }, groupIndex, ::showGroup,
                )
            }
        }
        page.addView(groupButton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val search = EditText(this).apply {
            hint = getString(R.string.search_apps)
            setTextColor(MobilePalette.text)
            setHintTextColor(MobilePalette.muted)
            textSize = 14f
            setSingleLine()
            background = GradientDrawable().apply {
                setColor(MobilePalette.well)
                cornerRadius = MobilePalette.wellDp * resources.displayMetrics.density
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(42)
            MobilePalette.tintCursor(this)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    render()
                }
            })
        }
        page.addView(search, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        list = ListView(MobilePalette.scrollContext(this)).apply {
            divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            dividerHeight = dp(8)
            clipToPadding = false
            setPadding(0, 0, 0, dp(8))
            MobilePalette.showScrollIndicator(this)
        }
        page.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        list.emptyView = empty

        lifecycleScope.launch {
            val (loaded, activeGroup) = withContext(Dispatchers.IO) {
                val allGroups = GroupRepo.all()
                val targetGroup = selected?.groupId ?: ProfileManager.getProfile(DataStore.selectedProxy)?.groupId
                allGroups to targetGroup
            }
            groups = loaded
            val index = loaded.indexOfFirst { it.id == activeGroup }.coerceAtLeast(0)
            showGroup(index)
        }.holdFirstFrame(window.decorView)
    }

    private fun showGroup(index: Int) {
        val group = groups.getOrNull(index) ?: return
        groupIndex = index
        groupButton.text = group.displayName()
        load?.cancel()
        val opening = load == null
        val loading = lifecycleScope.launch {
            profiles = withContext(Dispatchers.IO) {
                SagerDatabase.proxyDao.getByGroup(group.id)
                    .filter { allowAutoSelectors || it.type != "autoselector" }
                    .onEach { it.displayName() }
            }
            render()
        }
        load = loading
        if (opening) loading.holdFirstFrame(window.decorView)
    }

    private fun render() {
        if (!::list.isInitialized) return
        val q = query.trim()
        val shown = if (q.isEmpty()) profiles else profiles.filter {
            it.displayName().contains(q, ignoreCase = true) || it.displayProtocol().contains(q, ignoreCase = true)
        }
        list.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = getItem(position).id
            override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                val row = (old as? ProfileRow) ?: ProfileRow(parent.context)
                val profile = getItem(position)
                val name = profile.displayName()
                val flag = MobileCountryFlags.first(name)
                row.flag.text = flag?.value ?: "◎"
                row.title.text = flag?.let { name.removeRange(it.range).trim() } ?: name
                row.summary.text = profile.displayProtocol()
                val ping = profile.latency
                if (ping > 0) {
                    row.ping.visibility = View.VISIBLE
                    row.ping.text = "$ping ms"
                    row.ping.setTextColor(
                        when {
                            ping < 100 -> 0xFF4ADE80.toInt()
                            ping < 250 -> 0xFFFACC15.toInt()
                            else -> 0xFFF87171.toInt()
                        }
                    )
                } else {
                    row.ping.visibility = View.GONE
                }
                val isSelected = profile.id == selectedId
                row.background = if (isSelected) MobilePalette.selectedShape(parent.context) else MobilePalette.rowShape(parent.context)
                return row
            }
        }
        list.setOnItemClickListener { _, _, index, _ -> returnProfile(shown[index].id) }
    }

    private fun returnProfile(profileId: Long) {
        setResult(RESULT_OK, Intent().apply {
            putExtra(EXTRA_PROFILE_ID, profileId)
        })
        finish()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private inner class ProfileRow(context: Context) : LinearLayout(context) {
        val flag = TextView(context)
        val title = TextView(context)
        val summary = TextView(context)
        val ping = TextView(context)

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(14), dp(10))
            minimumHeight = dp(58)
            flag.gravity = Gravity.CENTER
            flag.textSize = 19f
            flag.background = MobilePalette.rowShape(context)
            addView(flag, LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) })

            val labels = LinearLayout(context).apply { orientation = VERTICAL }
            title.setTextColor(MobilePalette.text)
            title.textSize = 15f
            title.typeface = Typeface.DEFAULT_BOLD
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
            summary.setTextColor(MobilePalette.muted)
            summary.textSize = 12f
            summary.maxLines = 1
            summary.ellipsize = TextUtils.TruncateAt.END
            labels.addView(title)
            labels.addView(summary)
            addView(labels, LayoutParams(0, -2, 1f))

            ping.textSize = 12f
            ping.gravity = Gravity.END
            addView(ping, LayoutParams(-2, -2).apply { marginStart = dp(10) })
        }
    }
}
