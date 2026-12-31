package tkm.vitamin.vpn.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.DragEvent
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder as MobileAlertDialogBuilder
import tkm.vitamin.vpn.bg.test.TestSpec
import tkm.vitamin.vpn.ui.profiles.ProfileTests
import tkm.vitamin.vpn.ui.test.CompoundTestDialog
import tkm.vitamin.vpn.ui.test.TestSessionClient
import androidx.room.InvalidationTracker
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.Key
import tkm.vitamin.vpn.Action
import tkm.vitamin.vpn.TrafficFormat
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.database.*
import tkm.vitamin.vpn.group.SubscriptionClient
import tkm.vitamin.vpn.group.SubscriptionQueue
import tkm.vitamin.vpn.group.SubscriptionRenamer
import tkm.vitamin.vpn.ktx.confirmAction
import tkm.vitamin.vpn.utils.AlwaysOnVpn
import tkm.vitamin.vpn.utils.ForeignVpn
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.ui.profile.profileSettingsIntent
import tkm.vitamin.vpn.ui.warp.WarpClient
import tkm.vitamin.vpn.ui.warp.WarpDiagnostics
import tkm.vitamin.vpn.ui.warp.WarpProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import tkm.vitamin.vpn.ktx.snackbar
import kotlinx.coroutines.withContext
import tkm.vitamin.vpn.group.SubscriptionLinks

/** Marks the state cell standing in a removed mode switch's place. */
private const val SWITCH_CELL = "switchCell"

/** Mobile dashboard backed by the existing Room repositories and subscription queue. */
class MobileHomeFragment : ToolbarFragment() {
    /** What the native transport last reported for the running profile; null when none runs. */
    private var nativeConnection: tkm.vitamin.vpn.bg.carrier.NativeConnectionStatus.Snapshot?=null
    private var nativeReceiverRegistered=false
    private val nativeStatusReceiver=object:android.content.BroadcastReceiver() {
        override fun onReceive(context:android.content.Context,intent:android.content.Intent) {
            if(intent.getBooleanExtra("testing",false)) return
            val stage=runCatching { tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.valueOf(intent.getStringExtra("stage").orEmpty()) }.getOrNull() ?: return
            nativeConnection=tkm.vitamin.vpn.bg.carrier.NativeConnectionStatus.Snapshot(intent.getLongExtra("profileId",0),stage)
            updateState()
        }
    }
    // Palette preferences live in SQLite. Read them once per refresh, never once per widget/server.
    private var blue = Color.rgb(87,190,229)
    private var surface = Color.rgb(49,51,54)
    private var muted = Color.rgb(173,182,191)
    private var foregroundColor = Color.rgb(231,234,237)
    private var toolbarColor = Color.rgb(34,35,37)
    private var backgroundColor = Color.rgb(30,30,30)
    private fun readPalette() {
        blue=MobilePalette.accent(requireContext());surface=MobilePalette.surface;muted=MobilePalette.muted
        foregroundColor=MobilePalette.text;toolbarColor=MobilePalette.toolbar;backgroundColor=MobilePalette.background
    }
    private var content: LinearLayout? = null
    private var power: TextView? = null
    private var currentCheck: TextView? = null
    private var modeSwitches: Map<String,androidx.appcompat.widget.SwitchCompat> = emptyMap()
    private fun controlAtBottom()=MobileHomeLayout.controlBottom
    private fun chipAtBottom()=MobileHomeLayout.chipBottom
    private fun chipNearList()=MobileHomeLayout.chipNearList
    private fun homeSwitchesOn()=DataStore.configurationStore.getString("qmobileHomeControl")=="switches"
    /** A switch starts or stops its own mode; turning on the other one moves the running connection over. */
    private fun pickMode(mode: String) {
        // With Root chosen, the TUN switch runs Root's tun.
        val target = tkm.vitamin.vpn.ui.settings.ServiceModes.ofSwitch(mode)
        val state=DataStore.serviceState
        if(powerCovered() || state==tkm.vitamin.vpn.bg.BaseService.State.Stopping) return
        if(state.canStop) {
            host().modeSwitch.request(DataStore.serviceMode, target)
            SagerNet.stopService()
        } else {
            host().modeSwitch.cancel()
            tkm.vitamin.vpn.ui.settings.ServiceModes.store(requireContext(), target)
            host().toggleService()
        }
    }
    private var geoBanner: LinearLayout? = null
    private var geoStatus: TextView? = null
    private var geoProgress: ProgressBar? = null
    private var geoCheck: ImageView? = null
    private fun updateGeoStatus() {
        val states = tkm.vitamin.vpn.route.ProviderGeoAssets.states.value.values
        val active = states.firstOrNull { !it.complete } ?: states.lastOrNull()
        slideGeoBanner(active != null)
        geoProgress?.visibility = if (active != null && !active.complete && active.error.isBlank()) View.VISIBLE else View.GONE
        geoCheck?.visibility = if (active?.complete == true) View.VISIBLE else View.GONE
        geoStatus?.apply {
            text = when {
                active == null -> ""
                active.error.isNotBlank() -> active.error
                active.complete -> getString(R.string.provider_geo_complete)
                else -> getString(R.string.provider_geo_loading) + " " + active.file + if (active.total > 0) "\n${active.bytes * 100 / active.total}% · " + android.text.format.Formatter.formatShortFileSize(requireContext(),active.bytes) + " / " + android.text.format.Formatter.formatShortFileSize(requireContext(),active.total) else ""
            }
        }
    }
    private var geoSlide: android.animation.ValueAnimator? = null
    /** Appearing or leaving, the banner changes height gradually: the list under it never jumps. */
    private fun slideGeoBanner(show: Boolean) {
        val banner=geoBanner ?: return
        if(show==(banner.visibility==View.VISIBLE) && geoSlide==null) return
        geoSlide?.cancel()
        val width=(banner.parent as? View)?.width ?: 0
        if(width==0 || !banner.isAttachedToWindow) { banner.visibility=if(show) View.VISIBLE else View.GONE;return }
        banner.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.AT_MOST),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        val full=banner.measuredHeight
        val from=if(banner.visibility==View.VISIBLE) banner.height else 0
        banner.visibility=View.VISIBLE
        geoSlide=android.animation.ValueAnimator.ofInt(from,if(show) full else 0).apply {
            duration=220;interpolator=android.view.animation.PathInterpolator(.2f,0f,0f,1f)
            addUpdateListener { banner.layoutParams=banner.layoutParams.apply { height=it.animatedValue as Int };banner.alpha=(it.animatedValue as Int).toFloat()/full.coerceAtLeast(1) }
            addListener(object: android.animation.AnimatorListenerAdapter() {
                private var cancelled=false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled=true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if(cancelled) return
                    geoSlide=null
                    banner.layoutParams=banner.layoutParams.apply { height=ViewGroup.LayoutParams.WRAP_CONTENT };banner.alpha=1f
                    banner.visibility=if(show) View.VISIBLE else View.GONE
                }
            })
            start()
        }
    }
    private var currentPing: String? = null
    private var currentPingConnectionAt = 0L
    private var currentTestArmed = false
    private var currentResultJob: Job? = null
    private var lastSubscriptionRefresh = 0L
    private var load: Job? = null
    private var refreshPending = false
    private val refreshSoon = Runnable { refresh() }
    /** A new subscription's first update writes its group and profiles many times in a row; one rebuild instead of a flicker. */
    private fun scheduleRefresh() { activity?.runOnUiThread { view?.run { removeCallbacks(refreshSoon); postDelayed(refreshSoon, 150) } } }
    /** An import writes from the service process, which Room's invalidation does not always report here. */
    private val groupListener = object : GroupRepo.Listener {
        private fun changed() = scheduleRefresh()
        override suspend fun groupAdd(group: ProxyGroup) = changed()
        override suspend fun groupUpdated(group: ProxyGroup) = changed()
        override suspend fun groupRemoved(groupId: Long) = changed()
        override suspend fun groupUpdated(groupId: Long) = changed()
        override suspend fun groupsReordered() = changed()
    }
    private fun reorderActive(active: Boolean) {
        reordering=active
        if(active) load?.cancel() else {
            stopGroupScroll()
            groupStrip?.removeCallbacks(previewHoveredGroup)
            groupDragPreview.finish()?.let { groupScrollPositions[it.groupId]=it.scrollY }
            activeProfileDrag=null
            profileRows.values.forEach { (it.parent as? View)?.visibility=View.VISIBLE }
            if(!profileTransferPending) refresh()
        }
    }
    private var reordering=false
    private var groupReorder: MobileReorder?=null
    private val profileReorders=mutableMapOf<Long,MobileReorder>()
    private fun saveReorder(groupId: Long?, ids: List<Long>) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if(groupId==null) GroupRepo.setDisplayOrder(ids) else ProfileManager.setOrder(groupId,ids)
                }
                // A subscription's servers are named by their position: a hand-made order is numbered again.
                groupId?.let { SubscriptionRenamer.rename(it) }
            } finally { reorderActive(false) }
        }
    }
    private fun moveProfile(id: Long, groupId: Long, beforeId: Long? = null) {
        profileTransferPending=true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val index=withContext(Dispatchers.IO) {
                    ProfileManager.moveToGroup(listOf(id),groupId,beforeId)
                    GroupRepo.setCurrent(groupId)
                    SagerDatabase.proxyDao.getIdsByGroup(groupId).indexOf(id)
                }
                if(index>=0) { profilePages[groupId]=index/MobileProfilePaging.PAGE_SIZE;pendingMovedProfile=id }
            }
            finally { profileTransferPending=false;reorderActive(false) }
        }
    }
    private val latencyViews=mutableMapOf<Long,FrameLayout>()
    /** Subscriptions whose description is shown whole; the rest show two lines, so a long one does not hide the servers. */
    private val openNotes = mutableSetOf<Long>()
    private val knownGroups = mutableSetOf<Long>()
    private var serverScrollView: ScrollView? = null
    /** The focused subscription's header: above the list, so that only the servers scroll. */
    private var serverHeader: FrameLayout? = null
    private val groupHeads=mutableMapOf<Long,View>()
    private var subscriptionTop: View? = null
    private var serverRows: LinearLayout? = null
    private var groupStrip: LinearLayout? = null
    private var groupStripScroll: HorizontalScrollView? = null
    private var groupLeftIndicator: ImageView? = null
    private var groupRightIndicator: ImageView? = null
    private var serverDropArea: FrameLayout? = null
    private var pendingMovedProfile: Long? = null
    private var renderedGroupOrder=emptyList<Long>()
    private val groupDragPreview=MobileGroupDrag()
    private var activeProfileDrag: MobileReorder? = null
    private var profileTransferPending=false
    private var groupDragX=0f
    private val previewHoveredGroup=Runnable {
        if(reordering && groupDragPreview.previewHovered()) refresh()
    }
    private fun hoverGroup(id: Long?) {
        if(!groupDragPreview.hover(id)) return
        groupStrip?.removeCallbacks(previewHoveredGroup)
        if(id!=null) groupStrip?.postDelayed(previewHoveredGroup,180)
    }
    private fun hoveredTab() {
        val scroll=groupStripScroll ?: return
        val x=scroll.scrollX+groupDragX
        val tab=groupStrip?.childrenList()?.firstOrNull { x>=it.left && x<it.right }
        hoverGroup(tab?.tag as? Long)
    }
    private fun updateGroupIndicators() {
        val scroll=groupStripScroll ?: return
        val left=scroll.canScrollHorizontally(-1)
        val right=scroll.canScrollHorizontally(1)
        groupLeftIndicator?.alpha=if(left) 1f else .35f
        groupRightIndicator?.alpha=if(right) 1f else .35f
    }
    private val groupScrollPositions=mutableMapOf<Long,Int>()
    private var renderedGroupId=0L
    private var serverScrollRestorePending = false
    private var groupScrollDirection=0
    private val scrollGroups=object:Runnable {
        override fun run() {
            val scroll=groupStripScroll ?: return
            if(!reordering || groupScrollDirection==0) return
            scroll.scrollBy(dp(9)*groupScrollDirection,0)
            hoveredTab()
            scroll.postOnAnimation(this)
        }
    }
    private fun stopGroupScroll() {
        groupScrollDirection=0
        groupStripScroll?.removeCallbacks(scrollGroups)
    }
    private fun followGroupDrag(zone: View,event: DragEvent) {
        val scroll=groupStripScroll ?: return
        when(event.action) {
            DragEvent.ACTION_DRAG_ENTERED,DragEvent.ACTION_DRAG_LOCATION -> {
                val at=IntArray(2);zone.getLocationOnScreen(at)
                val viewport=IntArray(2);scroll.getLocationOnScreen(viewport)
                val x=at[0]+event.x-viewport[0]
                groupDragX=x.coerceIn(0f,(scroll.width-1).coerceAtLeast(0).toFloat())
                hoveredTab()
                groupScrollDirection=when { x<dp(44) -> -1; x>scroll.width-dp(44) -> 1; else -> 0 }
                scroll.removeCallbacks(scrollGroups)
                if(groupScrollDirection!=0) scroll.postOnAnimation(scrollGroups)
            }
            DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DROP,DragEvent.ACTION_DRAG_ENDED -> {
                stopGroupScroll()
                hoverGroup(null)
            }
        }
    }
    private fun selectGroup(id: Long) {
        if(reordering || id==renderedGroupId) return
        groupScrollPositions[renderedGroupId]=serverScrollView?.scrollY ?: 0
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { GroupRepo.setCurrent(id) }
            refresh()
        }
    }
    private fun sizeGroupTabs() {
        val strip=groupStrip ?: return
        val width=groupStripScroll?.width?.takeIf { it>0 } ?: return
        val visible=minOf(strip.childCount,3,maxOf(1,(width+dp(6))/(dp(144)+dp(6))))
        if(visible==0) return
        val tabWidth=(width-dp(6)*(visible-1))/visible
        strip.childrenList().forEachIndexed { index,tab ->
            val params=tab.layoutParams as LinearLayout.LayoutParams
            val gap=if(index==strip.childCount-1) 0 else dp(6)
            if(params.width!=tabWidth || params.marginEnd!=gap) {
                tab.layoutParams=params.apply { this.width=tabWidth;marginEnd=gap }
            }
        }
        strip.post { updateGroupIndicators() }
    }
    private fun renderGroupStrip(groups: List<ProxyGroup>, selected: Long, profiles: MobileReorder, reorder: MobileReorder) {
        val strip=groupStrip ?: return
        val scroll=groupStripScroll ?: return
        renderedGroupOrder=groups.map { it.id }
        listOfNotNull(groupLeftIndicator,groupRightIndicator).forEach {
            profiles.acceptFrom(it,false,::followGroupDrag,allowSameList=true) { _,_ -> }
        }
        if(reordering && groupDragPreview.origin!=null && strip.childCount==groups.size) {
            strip.childrenList().forEach { tab ->
                tab.isSelected=tab.tag==selected
                tab.background=tile(tab.isSelected)
                MobileFeedback.apply(tab)
            }
            updateGroupIndicators()
            return
        }
        val previous=scroll.scrollX
        val selectionChanged=renderedGroupId!=selected
        strip.removeAllViews()
        var active:View?=null
        groups.forEach { group ->
            val tab=LinearLayout(requireContext()).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(14),dp(8),dp(14),dp(8))
                background=tile(group.id==selected);isFocusable=true;isSelected=group.id==selected
                tag=group.id
                contentDescription=group.displayName()
                addView(text(group.displayName(),14f).apply {
                    setPadding(0,0,0,0);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                },LinearLayout.LayoutParams(-1,-2))
                addView(text(getString(if(group.isSubscription) R.string.subscription else R.string.group_basic),10f,muted).apply {
                    setPadding(0,dp(2),0,0);maxLines=1
                },LinearLayout.LayoutParams(-1,-2))
                setOnClickListener { selectGroup(group.id) };MobileFeedback.apply(this)
            }
            strip.addView(tab,LinearLayout.LayoutParams(dp(144),dp(54)))
            reorder.bind(tab,tab,group.id)
            profiles.acceptFrom(tab,group.id!=selected,::followGroupDrag,allowSameList=true) { id,_ -> moveProfile(id,group.id) }
            if(group.id==selected) active=tab
        }
        sizeGroupTabs()
        reorder.prune()
        strip.doOnPreDraw {
            scroll.scrollTo(previous,0)
            if(selectionChanged) active?.let {
                scroll.smoothScrollTo((it.left-(scroll.width-it.width)/2).coerceAtLeast(0),0)
            }
            updateGroupIndicators()
        }
    }
    private var chromeKey: String? = null
    /** The key's time left, the first block of the card the connect button sits on. */
    private var licenseCard: LicenseCardView? = null
    /** The provider's own name of the profiles on the page, what their flags are read from. */
    private var providerTags: Map<Long, String> = emptyMap()
    private fun tilesAtBottom()=MobileHomeLayout.tilesBottom
    private data class ProfileContent(
        val id: Long, val type: String, val name: String?, val json: String, val testCountry: String?,
    )
    private data class GroupContent(val group: ProxyGroup, val profiles: List<ProfileContent>, val collapsed: Boolean, val page: Int, val colors: List<Int>, val route: String = "")
    private val groupViews = mutableMapOf<Long, Pair<GroupContent, View>>()
    private val profilePages = mutableMapOf<Long, Int>()
    private val refreshButtons = mutableMapOf<Long, ImageButton>()
    private var renderedSelectedProxy = Long.MIN_VALUE
    private var observer: InvalidationTracker.Observer? = null
    private var openSwipe: MobileSwipeTile? = null
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun tile(selected: Boolean = false): android.graphics.drawable.Drawable {
        return if(selected) MobilePalette.selectedShape(requireContext(),blue) else MobilePalette.rowShape(requireContext())
    }
    private fun text(value: String, size: Float = 16f, color: Int = foregroundColor) = TextView(requireContext()).apply {
        text = value; textSize = size; setTextColor(color)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    /**
     * What the screen says while it has no servers at all: the subscription is on its way, or it could not come and
     * the user is offered another try. The app has one subscription and no other, so there is nothing to add here.
     */
    private fun emptyState() = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(16),dp(18),dp(16),dp(14))
        if (tkm.vitamin.vpn.group.BuiltInSubscription.failed.value) {
            addView(text(getString(R.string.qmobile_subscription_unavailable),14f,muted).apply { gravity=Gravity.CENTER })
            addView(action(getString(R.string.qmobile_retry)) { retrySubscription() },LinearLayout.LayoutParams(-2,-2))
        } else {
            addView(android.widget.ProgressBar(requireContext()).apply {
                indeterminateTintList=android.content.res.ColorStateList.valueOf(blue)
            },LinearLayout.LayoutParams(dp(26),dp(26)))
            addView(text(getString(R.string.qmobile_subscription_waiting),14f,muted).apply {
                gravity=Gravity.CENTER;setPadding(0,dp(10),0,0)
            })
        }
    }

    /** Asks for the list of links and for the subscription itself again: the way out of a first launch without a network. */
    private fun retrySubscription() {
        viewLifecycleOwner.lifecycleScope.launch {
            tkm.vitamin.vpn.group.BuiltInSubscription.start(force = true)
            refresh()
        }
    }

    private fun action(label: String, callback: () -> Unit) = text(label, 16f, blue).apply {
        gravity = Gravity.CENTER; minHeight = dp(48)
        isFocusable = true; setOnClickListener { callback() }
    }
    private fun iconAction(icon: Int, description: String, color: Int = Color.TRANSPARENT, callback: () -> Unit) = ImageButton(requireContext()).apply {
        setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(foregroundColor); setBackgroundColor(color); setPadding(dp(if(icon==R.drawable.ic_mobile_add) 14 else 12),dp(12),dp(if(icon==R.drawable.ic_mobile_add) 14 else 12),dp(12))
        contentDescription=description; setOnClickListener { callback() }
        if(color!=Color.TRANSPARENT) {
            background=MobilePalette.actionShape(context,color)
            imageTintList=android.content.res.ColorStateList.valueOf(color)
            MobileFeedback.apply(this)
            // A background's insets replace the view's padding.
            setPadding(dp(20),dp(12),dp(20),dp(12))
        } else MobileFeedback.apply(this, circle=true)
    }
    private fun subscriptionAction(icon: Int, description: String, callback: () -> Unit) =
        iconAction(icon, description, callback = callback).apply {
            background = MobilePalette.subscriptionActionShape(context)
            setPadding(dp(if (icon == R.drawable.ic_mobile_add) 11 else 9), dp(13), dp(if (icon == R.drawable.ic_mobile_add) 11 else 9), dp(13))
            if (icon == R.drawable.ic_mobile_refresh) {
                val glyph = drawable
                setImageDrawable(android.graphics.drawable.RotateDrawable().apply {
                    drawable = glyph
                    fromDegrees = 0f
                    toDegrees = 360f
                })
            }
        }
    private fun ImageButton.showUpdating(updating: Boolean) {
        val icon = drawable as? android.graphics.drawable.RotateDrawable ?: return
        val previous = tag as? android.animation.ObjectAnimator
        if (!updating) { previous?.cancel(); tag=null; icon.level=0; return }
        if (previous != null) return
        tag=android.animation.ObjectAnimator.ofInt(icon, "level", 0, 10_000).apply {
            duration=900;repeatCount=android.animation.ValueAnimator.INFINITE
            interpolator=android.view.animation.LinearInterpolator(); start()
        }
        addOnAttachStateChangeListener(object: View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}
            override fun onViewDetachedFromWindow(view: View) { (view.tag as? android.animation.ObjectAnimator)?.cancel(); view.tag=null; view.rotation=0f }
        })
    }
    private fun updateSubscriptionButtons() {
        refreshButtons.forEach { (id, button) ->
            val updating=SubscriptionClient.states.value.containsKey(id)
            button.isEnabled=!updating; button.showUpdating(updating)
        }
    }
    /** The first flag in the server's name, or a globe. */
    /** No word broken across lines in a narrow box: the text shrinks, to 9 sp at the least, until its longest word fits. */
    private fun fitWords(view: TextView, size: Float) {
        fun fit() {
            val room=view.width-view.totalPaddingLeft-view.totalPaddingRight
            if(room<=0) return
            val paint=android.text.TextPaint(view.paint).apply { textSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,size,resources.displayMetrics) }
            val longest=view.text.split(' ','\n').maxOfOrNull { paint.measureText(it) } ?: 0f
            val target=if(longest>room) (size*room/longest).coerceAtLeast(9f) else size
            if(kotlin.math.abs(view.textSize-android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,target,resources.displayMetrics))>.5f)
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,target)
        }
        view.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> fit() }
        view.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = fit()
        })
    }
    /** The flag of a server: the country the last test found, else the one in the provider's own name. */
    private fun flagBadge(source: String, testCountry: String?): ImageView {
        // The name on the screen is numbered by the subscription's order and no longer says where the server is;
        // the provider's tag, kept in the profile's JSON, does.
        val tested = MobileCountryFlags.countryCode(testCountry)
        val found = MobileCountryFlags.first(source)?.value.orEmpty()
        val first = if (found.isNotEmpty()) found.codePointAt(0) else 0
        val second = if (found.length > Character.charCount(first)) found.codePointAt(Character.charCount(first)) else 0
        val country = first in 0x1f1e6..0x1f1ff && second in 0x1f1e6..0x1f1ff
        var countryCode = ""
        if (tested.isNotEmpty()) {
            countryCode = tested
        } else if (country) {
            countryCode = "${('a'.code + first - 0x1f1e6).toChar()}${('a'.code + second - 0x1f1e6).toChar()}"
        }
        val picture = if (countryCode.isNotEmpty()) MobileCountryFlags.bitmap(requireContext(), countryCode) else null
        val flag = picture ?: if (found.isNotEmpty()) MobileCountryFlags.emoji(requireContext(), found) else null
        return ImageView(requireContext()).apply {
            if (flag != null) {
                setImageBitmap(flag)
                scaleType = ImageView.ScaleType.FIT_XY
                contentDescription = "Flag: ${countryCode.uppercase(java.util.Locale.ROOT).ifEmpty { found }}"
            } else {
                setImageResource(R.drawable.ic_mobile_globe)
                imageTintList = android.content.res.ColorStateList.valueOf(muted)
                setPadding(dp(5), dp(5), dp(5), dp(5))
            }
            background = GradientDrawable().apply { setColor(toolbarColor); cornerRadius = dp(10).toFloat() }
            clipToOutline = true
            // White in a flag would melt into a light theme without an edge, and black into a dark one.
            if (flag != null) foreground = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1).coerceAtLeast(1), androidx.core.graphics.ColorUtils.setAlphaComponent(
                    MobilePalette.muted, if (MobilePalette.light) 70 else 110))
            }
        }
    }
    private var groupChip: TextView? = null
    private var groupTabs: View? = null
    private var pickerGroups: List<ProxyGroup> = emptyList()
    private var groupPickerSheet: MobileSheetDialog? = null
    private var sheetDown: TextView? = null
    private var sheetUp: TextView? = null
    private var sheetSpeed: View? = null
    private var lastDown = 0L
    private var lastUp = 0L
    private fun rateText(value: Long) = android.text.format.Formatter.formatShortFileSize(requireContext(),value)+"/s"
    private fun revealGroupTabs(show: Boolean) {
        val tabs=groupTabs ?: return
        android.animation.ValueAnimator.ofInt(tabs.height,if(show) dp(60) else 0).apply {
            duration=220;interpolator=android.view.animation.PathInterpolator(.2f,0f,0f,1f)
            addUpdateListener { tabs.layoutParams=tabs.layoutParams.apply { height=it.animatedValue as Int } }
            start()
        }
    }
    /** The new style's subscriptions: one sheet to switch between them. */
    private fun groupPicker() {
        if (groupPickerSheet != null || !isResumed) return
        val sheet=MobileSheetDialog(requireContext())
        groupPickerSheet = sheet
        sheet.setOnDismissListener { if (groupPickerSheet === sheet) groupPickerSheet = null }
        val current=renderedGroupId
        val body=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(8),dp(16),dp(16)) }
        val handle=View(requireContext()).apply { background=GradientDrawable().apply { setColor(muted);cornerRadius=dp(2).toFloat() } }
        body.addView(handle,LinearLayout.LayoutParams(dp(36),dp(4)).apply { gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(14) })
        val list=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
        val scroller=androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply { addView(list) }
        val drag=MobileReorder(list,scroller,{ reorderActive(it) },{ saveReorder(null,it) },{ first,second -> (first in pinnedGroups())==(second in pinnedGroups()) })
        var opened: MobileSwipeTile?=null
        pickerGroups.forEachIndexed { index,group ->
            val row=LinearLayout(requireContext()).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(60);setPadding(dp(16),dp(8),dp(12),dp(8))
                background=tile(group.id==current);isFocusable=true
                addView(text(group.displayName(),15f).apply { setTypeface(typeface,Typeface.BOLD);setPadding(0,0,0,dp(2));maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END })
                addView(text(getString(if(group.isSubscription) R.string.subscription else R.string.group_basic),12f,muted).apply { setPadding(0,0,0,0) })
                setOnClickListener { sheet.dismiss();selectGroup(group.id) }
                MobileFeedback.apply(this)
            }
            val swipe=MobileSwipeTile(requireContext(),row,null,
                iconAction(R.drawable.ic_mobile_copy_outline,getString(R.string.action_copy),Color.rgb(60,132,190)) { opened?.let { shareGroup(group,it) } },
                iconAction(R.drawable.ic_mobile_delete,getString(R.string.qmobile_delete),Color.rgb(220,66,61)) {
                    if(SubscriptionLinks.isBuiltIn(group.url)) { Toast.makeText(requireContext(),R.string.subscription_locked,Toast.LENGTH_LONG).show();return@iconAction }
                    val tile=opened
                    viewLifecycleOwner.lifecycleScope.launch {
                        val deleted=withContext(Dispatchers.IO) { GroupRepo.delete(group.id,groupAfterRemoval(renderedGroupOrder,group.id)) }
                        if(!deleted) { Toast.makeText(requireContext(),R.string.qmobile_delete_failed,Toast.LENGTH_LONG).show();tile?.closeActions() }
                        else {
                            list.removeView(tile);drag.prune()
                            if(list.childCount==0) sheet.dismiss()
                        }
                    }
                }).apply { onOpened={ tile -> opened?.takeIf { it!==tile }?.closeActions();opened=tile } }
            drag.bind(row,swipe,group.id)
            list.addView(swipe,LinearLayout.LayoutParams(-1,-2).apply { if(index>0) topMargin=dp(6) })
        }
        body.addView(scroller,LinearLayout.LayoutParams(-1,-2,1f))
        body.addView(LinearLayout(requireContext()).apply {
            isBaselineAligned=false
            fun action(label: String, callback: (View) -> Unit)=text(label,14f).apply {
                gravity=Gravity.CENTER;minHeight=dp(52);setPadding(dp(10),dp(8),dp(10),dp(8));background=tile();isFocusable=true
                setOnClickListener(callback);MobileFeedback.apply(this)
            }
            addView(action(getString(R.string.qmobile_manage_groups)) { sheet.dismiss();host().displayFragmentWithId(R.id.nav_group) },LinearLayout.LayoutParams(-1,-1))
        },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12) })
        sheet.setContentView(body)
        sheet.show()
    }
    /** The routing of the subscription in use, for the chip beside it; set off the main thread by refresh(). */
    private fun routeText(info: tkm.vitamin.vpn.route.RouteSource.Info, xrayFull: Boolean = false)=RouteLabel.text(requireContext(),info,xrayFull)
    /** The card's routing line: every subscription, and a plain group only when it has a routing profile of its own. */
    private fun routeLabel(group: ProxyGroup, server: ProxyEntity?)=RouteLabel.of(requireContext(),group,server)
    /** The chip shows the routing the subscription in use really runs with. */
    private fun routeChipText(info: tkm.vitamin.vpn.route.RouteSource.Info?): String? = when(info?.kind) {
        null -> null
        tkm.vitamin.vpn.route.RouteSource.Kind.PROVIDER -> info.name
        tkm.vitamin.vpn.route.RouteSource.Kind.PROVIDER_OFF -> getString(R.string.qmobile_route_chip_provider)
        else -> info.name
    }
    private fun openProviderRouting() {
        val gid=GroupRepo.currentId()
        if(gid>0) startActivity(Intent(requireContext(),ProviderRoutingActivity::class.java).putExtra("groupId",gid))
    }
    private fun useProviderRouting(name: String) {
        val gid=GroupRepo.currentId()
        viewLifecycleOwner.lifecycleScope.launch {
            tkm.vitamin.vpn.ui.route.RouteQuickSwitch.useProvider(gid)
            refresh()
            snackbar(getString(R.string.route_switched,name)).show()
        }
    }
    private fun useClientRoute(id: Long, name: String, providerLocked: Boolean) {
        val gid=GroupRepo.currentId()
        viewLifecycleOwner.lifecycleScope.launch {
            val switch=tkm.vitamin.vpn.ui.route.RouteQuickSwitch
            val kept=if(providerLocked) switch.leaveProvider(gid,id) else switch.switchTo(id)
            refresh()
            snackbar(switch.switchedMessage(this@MobileHomeFragment,name,kept)).show()
        }
    }
    /** What decides the routing of the subscription in use, and where to change it, above the profiles. */
    private fun routeSourceNotice(source: tkm.vitamin.vpn.route.RouteSource.Info, close: () -> Unit)=LinearLayout(requireContext()).apply {
        // The card pads itself, as the rows under it do: text() padding on top set its text deeper than theirs.
        orientation=LinearLayout.VERTICAL;minimumHeight=dp(52);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(12));background=tile(source.providerLocked)
        val offered=source.provider.takeUnless { source.providerLocked }
        addView(text(offered?.let { getString(R.string.qmobile_route_label_provider_named,it) } ?: routeText(source),15f).apply { setTypeface(typeface,Typeface.BOLD);setPadding(0,0,0,0) })
        addView(text(getString(when { source.providerLocked -> R.string.qmobile_route_locked;offered!=null -> R.string.qmobile_route_offered;else -> R.string.qmobile_route_group_hint }),12f,muted).apply { setPadding(0,dp(4),0,0) })
        if(source.provider!=null) { isFocusable=true;setOnClickListener { close();if(offered!=null) useProviderRouting(offered) else openProviderRouting() };MobileFeedback.apply(this) }
    }
    /** The routing profiles as the subscriptions' sheet shows them: switch, add, manage; hold one to move it, in the same order as the routing settings. */
    private fun routePicker() {
        viewLifecycleOwner.lifecycleScope.launch {
            val (routes,source)=withContext(Dispatchers.IO) { RouteManager.usable() to runCatching { tkm.vitamin.vpn.route.RouteSource.of(GroupRepo.get(GroupRepo.currentId())) }.getOrNull() }
            if(!isAdded) return@launch
            val sheet=MobileSheetDialog(requireContext())
            val locked=source?.providerLocked==true
            val body=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(8),dp(16),dp(16)) }
            val handle=View(requireContext()).apply { background=GradientDrawable().apply { setColor(muted);cornerRadius=dp(2).toFloat() } }
            body.addView(handle,LinearLayout.LayoutParams(dp(36),dp(4)).apply { gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(14) })
            val list=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
            val scroller=androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply { addView(list) }
            if(source!=null && (source.kind!=tkm.vitamin.vpn.route.RouteSource.Kind.CLIENT || source.provider!=null)) body.addView(routeSourceNotice(source) { sheet.dismiss() },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
            val drag=MobileReorder(list,scroller,{},{ ids ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    // Profiles the sheet does not show keep their places.
                    val moved=ids.iterator()
                    RouteManager.saveOrder(RouteManager.all().map { if(it.id in ids && moved.hasNext()) moved.next() else it.id })
                }
            })
            routes.forEachIndexed { index,route ->
                val row=LinearLayout(requireContext()).apply {
                    // One line each, the current one lit: a caption under it only made that row taller than the rest.
                    orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(52);setPadding(dp(16),dp(6),dp(16),dp(6))
                    // While the provider's routing decides, no client profile is shown as the current one.
                    background=tile(!locked && route.id==DataStore.currentRouteId);isFocusable=true
                    contentDescription=route.name+if(!locked && route.id==DataStore.currentRouteId) ", "+getString(R.string.route_profile_current) else ""
                    addView(text(route.name,15f).apply { setTypeface(typeface,Typeface.BOLD);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,0,0,0) })
                    setOnClickListener {
                        sheet.dismiss()
                        useClientRoute(route.id,route.name,locked)
                    }
                    MobileFeedback.apply(this)
                }
                drag.bind(row,row,route.id)
                list.addView(row,LinearLayout.LayoutParams(-1,-2).apply { if(index>0) topMargin=dp(6) })
            }
            body.addView(scroller,LinearLayout.LayoutParams(-1,-2,1f))
            body.addView(LinearLayout(requireContext()).apply {
                isBaselineAligned=false
                fun action(label: String, callback: (View) -> Unit)=text(label,14f).apply {
                    gravity=Gravity.CENTER;minHeight=dp(52);setPadding(dp(10),dp(8),dp(10),dp(8));background=tile();isFocusable=true
                    setOnClickListener(callback);MobileFeedback.apply(this)
                }
                addView(action(getString(R.string.qmobile_route_profile_add)) {
                    sheet.dismiss();startActivity(Intent(requireContext(),tkm.vitamin.vpn.ui.route.RouteProfileActivity::class.java))
                },LinearLayout.LayoutParams(0,-1,1f).apply { marginEnd=dp(6) })
                addView(action(getString(R.string.qmobile_route_manage)) { sheet.dismiss();host().displayFragmentWithId(R.id.nav_route) },LinearLayout.LayoutParams(0,-1,1f).apply { marginStart=dp(6) })
            },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12) })
            sheet.setContentView(body)
            sheet.show()
        }
    }
    /** Live speed in the closed sheet, like the classic notification shows it. */
    fun updateSpeed(down: Long, up: Long) {
        if(!isAdded) return
        lastDown=down;lastUp=up
        sheetSpeed?.visibility=View.VISIBLE
        sheetDown?.text="↓ "+rateText(down)
        sheetUp?.text="↑ "+rateText(up)
    }
    private fun powerCovered(): Boolean {
        return power?.hasWindowFocus()==false ||
            android.os.SystemClock.uptimeMillis()-MobileSheetDialog.closedAt<350
    }
    private fun host() = requireActivity() as MainActivity
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        readPalette()
        val scroll = FrameLayout(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            background = MobileHomeBackdrop()
        }
        content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(20))
        }
        scroll.addView(content, FrameLayout.LayoutParams(-1,-1))
        scroll.setOnDragListener { _,event ->
            val state=event.localState as? MobileReorder ?: return@setOnDragListener false
            when(event.action) {
                DragEvent.ACTION_DRAG_STARTED -> if(state.movable) {
                    // A drag reorders the servers of the subscription in use. The strip of other subscriptions that
                    // used to open for a drop no longer does: it covered the list the drag was about.
                    activeProfileDrag=state
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    revealGroupTabs(false)
                    stopGroupScroll()
                    state.endDrag(event.result)
                }
            }
            true
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        return scroll
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        // Only changes are broadcast, so a screen made anew starts from what the service last wrote down.
        androidx.core.content.ContextCompat.registerReceiver(requireContext(),nativeStatusReceiver,
            android.content.IntentFilter(tkm.vitamin.vpn.bg.carrier.NativeConnectionStatus.action()),requireContext().packageName+".SERVICE",null,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        nativeReceiverRegistered=true
        viewLifecycleOwner.lifecycleScope.launch {
            nativeConnection=withContext(Dispatchers.IO) { tkm.vitamin.vpn.bg.carrier.NativeConnectionStatus.read() }
            updateState()
        }
        // The screen appears whole, not piece by piece: nothing is drawn before its first render, for a second at most.
        val shownAt=android.os.SystemClock.uptimeMillis()
        view.viewTreeObserver.addOnPreDrawListener(object: android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if(renderedStructure==null && !isHidden && android.os.SystemClock.uptimeMillis()-shownAt<1000) return false
                view.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        state?.getLongArray("knownGroups")?.let { knownGroups.addAll(it.toList()) }
        state?.let { saved -> saved.getLongArray("pageGroups")?.zip(saved.getIntArray("profilePages")?.toList().orEmpty())?.let { profilePages.putAll(it) } }
        state?.let { saved -> saved.getLongArray("scrollGroups")?.zip(saved.getIntArray("groupScrollPositions")?.toList().orEmpty())?.let { groupScrollPositions.putAll(it) } }
        observer = object : InvalidationTracker.Observer("groups", "profiles") {
            override fun onInvalidated(tables: Set<String>) = scheduleRefresh()
        }.also { SagerDatabase.instance.invalidationTracker.addObserver(it) }
        GroupRepo.addListener(groupListener)
        viewLifecycleOwner.lifecycleScope.launch { tkm.vitamin.vpn.group.BuiltInSubscription.failed.collect { refresh() } }
        viewLifecycleOwner.lifecycleScope.launch { SubscriptionClient.states.collect { updateSubscriptionButtons() } }
        viewLifecycleOwner.lifecycleScope.launch { tkm.vitamin.vpn.route.ProviderGeoAssets.states.collect { updateGeoStatus() } }
        viewLifecycleOwner.lifecycleScope.launch { TestSessionClient.queuedProfiles.collect { updateLatencies() } }
        viewLifecycleOwner.lifecycleScope.launch { TestSessionClient.state.collect {
            updateLatencies()
            if(currentTestArmed && DataStore.serviceState.connected && it.testCurrent && !it.running) {
                val ping=it.rows.values.firstOrNull { row -> row.ok && row.latency>0 }?.latency
                // The number stays with its unit when the line wraps.
                val pingLine=if(ping!=null && !it.cancelled) getString(R.string.qmobile_ping_success,ping).let { text -> text.substringBeforeLast(' ')+'\u00A0'+text.substringAfterLast(' ') } else getString(R.string.qmobile_unavailable)
                currentPing=pingLine
                currentCheck?.text=currentPing
                currentTestArmed=false
                updateState()
                currentResultJob?.cancel()
                currentResultJob=viewLifecycleOwner.lifecycleScope.launch {
                    // The exit address says where the tunnel really goes; it is fetched only when a ping succeeded.
                    if (ping != null && !it.cancelled) {
                        val ip = withContext(Dispatchers.IO) { lookupCurrentExitIp() }
                        if (!ip.isNullOrEmpty() && DataStore.serviceState.connected) {
                            currentPing = "$pingLine\n$ip"
                            currentCheck?.text = currentPing
                        }
                    }
                    kotlinx.coroutines.delay(5000)
                    currentPing=null
                    currentCheck?.text=getString(R.string.qmobile_check_connection)
                }
            }
        } }
        viewLifecycleOwner.lifecycleScope.launch {
            while(true) { updateState(); kotlinx.coroutines.delay(1000) }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLongArray("knownGroups", knownGroups.toLongArray())
        outState.putLongArray("pageGroups", profilePages.keys.toLongArray())
        outState.putIntArray("profilePages", profilePages.values.toIntArray())
        outState.putLongArray("scrollGroups",groupScrollPositions.keys.toLongArray())
        outState.putIntArray("groupScrollPositions",groupScrollPositions.values.toIntArray())
        super.onSaveInstanceState(outState)
    }
    private var focusConnectOnRender = true
    override fun onResume() {
        super.onResume(); focusConnectOnRender = true; refresh()
    }

    /**
     * Tells that another app's VPN holds the slot and offers the settings page where it is switched off; [onProceed]
     * adds the way past the warning, for a measurement the user still wants. False when there was nothing to warn.
     */
    private fun warnForeignVpn(message: Int, onProceed: (() -> Unit)? = null): Boolean {
        if (!ForeignVpn.active(requireContext())) return false
        MobileAlertDialogBuilder(requireContext())
            .setTitle(R.string.vpn_other_title)
            .setMessage(message)
            .setPositiveButton(R.string.vpn_other_open) { _, _ -> AlwaysOnVpn.openSettings(requireContext()) }
            .apply {
                if (onProceed != null) setNegativeButton(R.string.vpn_other_continue) { _, _ -> onProceed() }
                else setNegativeButton(android.R.string.cancel, null)
            }
            .show()
        return true
    }

    /**
     * A new WARP identity replaces the profile row the running tunnel was built from, so the tunnel is stopped
     * first: this warns and offers to stop it. True when the action was held back.
     */
    private fun holdWhileVpnRuns(): Boolean {
        if (!DataStore.serviceState.canStop) return false
        MobileAlertDialogBuilder(requireContext())
            .setTitle(R.string.warp_vpn_running_title)
            .setMessage(R.string.warp_vpn_running_sum)
            .setPositiveButton(R.string.vpn_turn_off) { _, _ ->
                requireContext().sendBroadcast(Intent(Action.CLOSE).setPackage(requireContext().packageName))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return true
    }
    override fun onPause() {
        activeProfileDrag?.cancel()
        groupReorder?.cancel();profileReorders.values.forEach { it.cancel() }
        load?.cancel()
        power?.scaleX=1f; power?.scaleY=1f
        super.onPause()
    }
    override fun onDestroyView() {
        if(nativeReceiverRegistered) { requireContext().unregisterReceiver(nativeStatusReceiver);nativeReceiverRegistered=false }
        groupPickerSheet?.dismiss()
        groupPickerSheet = null
        activeProfileDrag?.cancel()
        groupReorder?.cancel();groupReorder=null;profileReorders.values.forEach { it.cancel() };profileReorders.clear();reordering=false
        groupChip = null; groupTabs = null; sheetDown = null; sheetUp = null
        geoBanner = null; geoStatus = null; geoProgress = null; geoCheck = null
        GroupRepo.removeListener(groupListener)
        observer?.let { SagerDatabase.instance.invalidationTracker.removeObserver(it) }
        observer = null; load?.cancel(); content = null; power = null
        currentResultJob?.cancel(); currentResultJob=null
        if(!currentTestArmed) currentPing=null
        openSwipe=null; renderedStructure=null
        stopGroupScroll()
        serverScrollView=null; serverRows=null; chromeKey=null; subscriptionTop=null
        serverHeader=null; groupHeads.clear(); licenseCard=null
        groupStrip?.removeCallbacks(previewHoveredGroup)
        groupStrip=null;groupStripScroll=null;groupLeftIndicator=null;groupRightIndicator=null;serverDropArea=null;renderedGroupId=0L
        serverScrollRestorePending = false
        pendingMovedProfile=null;renderedGroupOrder=emptyList()
        groupViews.clear(); refreshButtons.clear(); latencyViews.clear(); profileRows.clear()
        super.onDestroyView()
    }
    private val profileRows=mutableMapOf<Long,View>()
    /** Whether this screen already asked for the built-in WARP server; the row itself says the rest. */
    private var warpRequested=false
    private var renderedStructure: List<GroupContent>? = null
    private var pinnedProfileIds=emptySet<Long>()
    private fun ViewGroup.childrenList(): List<View> = (0 until childCount).map { getChildAt(it) }
    /**
     * The list of a subscription carries the app's own WARP server (WarpProfile): this screen is that list, so its
     * first render asks for the row. Once per screen - and once per process after the row was deleted by hand - so a
     * WARP server the user removed stays removed until the next launch, which builds it again.
     */
    private suspend fun ensureWarpServer() {
        if(warpRequested) return
        val subscription=withContext(Dispatchers.IO) { GroupRepo.get(GroupRepo.currentId())?.isSubscription == true }
        if(!subscription) return
        warpRequested=true
        WarpProfile.ensure(viewLifecycleOwner, requireContext())
    }
    /**
     * The subscription on the screen (the dashboard's loading, 1.3.1): names, test results and traffic for every
     * member, but the full rows only for the page that is drawn — and for the selected server, whose address the card
     * names under the ping. A group of thousands no longer parses thousands of outbound documents to show a hundred.
     */
    private fun focusedProfiles(groupId: Long, page: Int?, selected: Long, pinned: Set<Long>): List<ProxyEntity> {
        val rows = SagerDatabase.proxyDao.getWithoutDataByGroup(groupId).sortedBy { it.userOrder }
        if (rows.isEmpty()) return emptyList()
        val names = SagerDatabase.proxyDao.getNamesByGroup(groupId).associateBy { it.id }
        rows.forEach { row -> names[row.id]?.let { name -> row.type = name.type; row.name = name.name } }
        // The auto selector leads, the app's own WARP server goes right after it, then the pinned ones.
        val ordered = rows.sortedBy { row ->
            when {
                row.type == "autoselector" -> 0
                WarpProfile.isWarp(row.id) -> 1
                row.id in pinned -> 2
                else -> 3
            }
        }
        val window = MobileProfilePaging.window(ordered.map { it.id }, page, selected)
        val visible = ordered.subList(window.start, window.end).mapTo(HashSet()) { it.id }
        if (selected > 0) visible.add(selected)
        val full = SagerDatabase.proxyDao.getEntities(visible.toList()).associateBy { it.id }
        return ordered.map { full[it.id] ?: it }
    }

    fun refresh() {
        val previewGroup=groupDragPreview.previewGroupId
        if (content == null || !isAdded || !isResumed || isHidden || profileTransferPending ||
            (reordering && (previewGroup==null || previewGroup==renderedGroupId))) return
        if(load?.isActive==true) { refreshPending=true;return }
        refreshPending=false
        readPalette()
        val colors=listOf(surface,blue,foregroundColor,muted,toolbarColor,backgroundColor)
        val pageSnapshot=profilePages.toMap()
        val previousStructure=renderedStructure
        load = viewLifecycleOwner.lifecycleScope.launch {
            var completed=false
            ensureWarpServer()
            val nextLatencyViews=latencyViews.toMutableMap()
            val nextProfileRows=profileRows.toMutableMap()
            val nextGroupViews=groupViews.toMutableMap()
            val nextRefreshButtons=refreshButtons.toMutableMap()
            val nextProfileReorders=profileReorders.toMutableMap()
            try {
            val selected=withContext(Dispatchers.IO) { DataStore.selectedProxy }
            val focusedGroup=withContext(Dispatchers.IO) { previewGroup ?: GroupRepo.currentId() }
            val (loaded,providerFlags)=withContext(Dispatchers.IO) {
                val pinned=pinnedGroups()
                val pinnedServers=pinnedProfiles().also { pinnedProfileIds=it }
                val groups=GroupRepo.all().sortedBy { if(it.id in pinned) 0 else 1 }.map {
                    // Pinned servers lead their group; the rest keep the group's order.
                    it to if(it.id==focusedGroup) focusedProfiles(it.id,pageSnapshot[it.id],selected,pinnedServers) else emptyList()
                }.filterNot { (group,profiles) ->
                    false
                }
                val windows=groups.associate { (group,profiles) -> group.id to MobileProfilePaging.window(profiles.map { it.id },pageSnapshot[group.id],selected) }
                val keys=groups.map { (group,profiles) -> GroupContent(group.copy(subOptions=group.subOptions.copy()),profiles.map { ProfileContent(it.id,it.type,it.name,it.outboundJson,it.testCountry) },false,windows.getValue(group.id).page,colors,
                    // Only the cards on the screen carry the line: grouped, that is the focused subscription alone.
                    if(group.id==focusedGroup) routeLabel(group,profiles.firstOrNull { it.id==selected } ?: profiles.firstOrNull()) else "") }
                // Parse only displayed profiles off the UI thread. A collapsed subscription creates no rows.
                // The provider's own name goes with them: the numbered name on the screen no longer names a country.
                val flags=mutableMapOf<Long,String>()
                if(previousStructure != keys) groups.forEach { (group,profiles) ->
                    if(group.id==focusedGroup) {
                        val window=windows.getValue(group.id)
                        profiles.subList(window.start,window.end).forEach {
                            it.displayName();it.displayProtocol();flags[it.id]=it.providerName()
                        }
                    }
                }
                Triple(groups,keys,windows) to flags
            }
            val (groups,structure,windows)=loaded
            providerTags=providerFlags
            if((reordering && previewGroup==null) || (previewGroup!=null && previewGroup!=groupDragPreview.previewGroupId)) return@launch
            val column = content ?: return@launch
            groups.forEach { (group, _) -> knownGroups.add(group.id) }
            val landscape=resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val groupHeaderJoined = MobileHomeLayout.groupHeaderJoined(landscape)
            val tilesBottom=tilesAtBottom()
            val tilesNear = MobileHomeLayout.tilesNearList && tilesBottom == (controlAtBottom() && !landscape)
            // Failure flags change empty-state actions without changing the profile rows; include them in the render key
            // so an unsuccessful first subscription/WARP attempt replaces its spinner immediately with retry actions.
            val emptyStateKey = "${tkm.vitamin.vpn.group.BuiltInSubscription.failed.value}:${WarpProfile.needsGenerateRow()}"
            val tilesKey="$tilesBottom:$tilesNear:${homeSwitchesOn()}:${controlAtBottom()}:${chipAtBottom()}:${chipNearList()}:"+
                "${MobileHomeLayout.scrollParts}:${MobileHomeLayout.compactControl}:${MobileHomeLayout.compactTiles}:${MobileHomeLayout.hiddenSwitch}:${MobileHomeLayout.proxySwitchFirst}:${MobileHomeLayout.chipHidden}:$groupHeaderJoined:$emptyStateKey:${DataStore.showServerAddress}"
            // A moved tile bar rebuilds the screen even when the server list is the same.
            val unchanged=withContext(Dispatchers.Default) { previousStructure == structure } && renderedGroupId==focusedGroup && chromeKey?.endsWith(":$tilesKey")!=false
            if (unchanged) {
                groups.forEach { (_, profiles) -> profiles.forEach { profile ->
                    nextLatencyViews[profile.id]?.tag = profile.latency
                } }
                updateLatencies()
                updateState()
                completed=true
                return@launch
            }
            // Both styles and both list modes: nothing to show is the lone server list with nothing in it.
            val hasServers = groups.size>1 || groups.any { it.second.isNotEmpty() || it.first.isSubscription }
            val hwid = tkm.vitamin.vpn.group.RequestIdentity.applyCustomHwidParams(tkm.vitamin.vpn.group.DeviceDetails.get(),DataStore.subCustomHwidParams).hwid
            val nextChromeKey="$surface:$blue:$hasServers:$hwid:$tilesKey"
            val previousScroll = serverScrollView
            val previousGroup = renderedGroupId
            val previousPosition = previousScroll?.scrollY
            // A round button of the home screen: the subscription's four and the add button of the chip.
            fun headerIcon(icon: Int, description: String, callback: (View) -> Unit) = ImageButton(requireContext()).apply {
                setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(foregroundColor); background = tile(); setPadding(dp(9),dp(9),dp(9),dp(9))
                contentDescription = description; setOnClickListener { callback(it) }; MobileFeedback.apply(this)
            }
            if(chromeKey != nextChromeKey) {
                chromeKey=nextChromeKey
                groupReorder=null;nextProfileReorders.clear()
                groupStrip=null;groupStripScroll=null;groupLeftIndicator=null;groupRightIndicator=null;serverDropArea=null
                column.removeAllViews(); nextLatencyViews.clear(); nextProfileRows.clear(); nextGroupViews.clear(); nextRefreshButtons.clear()
                // Landscape: the header and the power button in a side column, so the server list keeps the full height.
                column.orientation=if(landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                val side0=if(landscape) LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL } else column
                val body=if(landscape) LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL } else column
                val side=side0
                sheetSpeed=null
                if(landscape) {
                    column.addView(ScrollView(requireContext()).apply { isVerticalScrollBarEnabled=false;addView(side,FrameLayout.LayoutParams(-1,-2)) },LinearLayout.LayoutParams(dp(280),-1))
                    column.addView(body,LinearLayout.LayoutParams(0,-1,1f).apply { marginStart=dp(12) })
                }
                openSwipe=null
                modeSwitches=emptyMap();groupChip=null
                // The subscription in use, as one card with a list behind it, and adding beside it.
                val chipBottom=chipAtBottom() && !landscape
                val chipShown=MobileHomeLayout.SHOW_GROUP_CHIP && !MobileHomeLayout.chipHidden
                if(!chipShown) groupChip=null
                val chipRow=if(!chipShown) null else LinearLayout(requireContext()).apply {
                    gravity=Gravity.CENTER_VERTICAL;setTag(R.id.home_part,"chip")
                    groupChip=text("",16f).apply {
                        setTypeface(typeface,Typeface.BOLD);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;gravity=Gravity.CENTER_VERTICAL
                        setPadding(dp(16),0,dp(12),0);background=tile();isFocusable=true
                        val arrow=androidx.core.content.ContextCompat.getDrawable(requireContext(),R.drawable.ic_mobile_chevron)?.mutate()
                        arrow?.setBounds(0,0,dp(22),dp(22))
                        setCompoundDrawablesRelative(null,null,android.graphics.drawable.RotateDrawable().apply { drawable=arrow;fromDegrees=90f;toDegrees=90f;level=1;setBounds(0,0,dp(22),dp(22)) },null)
                        setOnClickListener { groupPicker() };MobileFeedback.apply(this)
                    }
                    addView(groupChip,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(8) })
                    // Beside the subscription's name, never in the button row.
                    addView(headerIcon(R.drawable.ic_mobile_add,getString(R.string.qmobile_add)) { addMenu(it) },LinearLayout.LayoutParams(dp(48),dp(48)))
                }
                val chipNear=chipNearList()
                if(!chipBottom && !chipNear) chipRow?.let { side.addView(it,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(14) }) }
                val centre = FrameLayout(requireContext()).apply { setTag(R.id.home_part,"control") }
                var statusRow: LinearLayout?=null
                val dockBottom=controlAtBottom() && !landscape
                // One card holds the key's time and the connect button: the screen opens with it, without a gap
                // between the time left and the button the way a card of its own above the screen had.
                val hero=LinearLayout(requireContext()).apply {
                    orientation=LinearLayout.VERTICAL
                    // Docked at the bottom the button brings its own glass: the time left keeps a card of its own there.
                    if(!dockBottom) background=MobilePalette.cardShape(requireContext())
                    setPadding(dp(12),if(dockBottom) 0 else dp(10),dp(12),if(dockBottom) 0 else dp(8))
                    setTag(R.id.home_part,"control")
                }
                licenseCard=LicenseCardView(requireContext()).apply {
                    if(dockBottom) {
                        background=MobilePalette.cardShape(context)
                        setPadding(dp(12),dp(10),dp(12),dp(10))
                    }
                }.also { hero.addView(it,LinearLayout.LayoutParams(-1,-2)) }
                val controlParent=hero
                var dockLeft: FrameLayout?=null
                if(homeSwitchesOn()) {
                    val rows=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;setTag(R.id.home_part,"control") }
                    // Side by side in one row: the server list keeps the room the button took.
                    val pair=LinearLayout(requireContext()).apply { isBaselineAligned=false;if(landscape) orientation=LinearLayout.VERTICAL }
                    val hiddenSwitch=MobileHomeLayout.hiddenSwitch
                    val switchHeight=dp(if(MobileHomeLayout.compactControl) 44 else 52)
                    val orderedSwitches = MobileHomeLayout.modeSwitches()
                    val switches=orderedSwitches.filter { it.first!=hiddenSwitch }.mapIndexed { index,(mode,label) ->
                        // The switch only shows the state of the service, so a declined VPN request leaves it off.
                        val switch=androidx.appcompat.widget.SwitchCompat(requireContext()).apply {
                            isClickable=false;isFocusable=false
                            // The style's own drawables, set here: taken from the theme while the screen is rebuilt for
                            // a new look, the switch could show the stock one until its state next changed.
                            setThumbResource(R.drawable.mobile_switch_thumb_drop)
                            setTrackResource(R.drawable.mobile_switch_track_new)
                            thumbTintList=androidx.core.content.ContextCompat.getColorStateList(requireContext(),
                                R.color.mobile_switch_thumb_alpha)
                            thumbTintMode=android.graphics.PorterDuff.Mode.MULTIPLY
                            trackTintList=null
                            jumpDrawablesToCurrentState()
                        }
                        pair.addView(LinearLayout(requireContext()).apply {
                            gravity=Gravity.CENTER_VERTICAL;minimumHeight=switchHeight;setPadding(dp(14),dp(2),dp(8),dp(2));background=tile();isFocusable=true
                            addView(text(getString(label),14f).apply { setPadding(0,dp(4),dp(6),dp(4)) },LinearLayout.LayoutParams(0,-2,1f))
                            addView(switch)
                            setOnClickListener { pickMode(mode) }
                            MobileFeedback.apply(this)
                        },(if(landscape) LinearLayout.LayoutParams(-1,-2).apply { if(index>0) topMargin=dp(6) } else LinearLayout.LayoutParams(0,-1,1f).apply { if(index>0) marginStart=dp(8) }))
                        mode to switch
                    }
                    rows.addView(pair,LinearLayout.LayoutParams(-1,-2))
                    modeSwitches=switches.toMap()
                    // The state, the subscription and the server, a line each in one size (updateState trims each line).
                    power=text("",12f,muted).apply { gravity=Gravity.CENTER;maxLines=3;includeFontPadding=false }
                    power?.setOnClickListener { openConnections() }
                    if(switches.size==1) {
                        // The removed switch's half shows the state and the server in use, so no gap is left.
                        power?.let { cell ->
                            cell.tag=SWITCH_CELL;cell.gravity=Gravity.START or Gravity.CENTER_VERTICAL;cell.setPadding(dp(10),dp(2),dp(6),dp(2));cell.minimumHeight=switchHeight
                            cell.maxLines=4;cell.ellipsize=android.text.TextUtils.TruncateAt.END
                            // Free room, not a button: the text sits on the screen beside the remaining switch.
                            cell.background=null
                            val slot = orderedSwitches.indexOfFirst { it.first == hiddenSwitch }
                            if (slot == 0) (pair.getChildAt(0).layoutParams as LinearLayout.LayoutParams).apply {
                                if (landscape) topMargin = dp(6) else marginStart = dp(8)
                            }
                            pair.addView(cell, slot, if(landscape) LinearLayout.LayoutParams(-1,-2).apply { if(slot>0) topMargin=dp(6) } else LinearLayout.LayoutParams(0,-1,1f).apply { if(slot>0) marginStart=dp(8) })
                        }
                    }
                    // Docked at the bottom, the state and the server in use sit above the switches, read first.
                    else if(dockBottom) rows.addView(power,0,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(6) })
                    else rows.addView(power,LinearLayout.LayoutParams(-1,-2))
                    controlParent.addView(rows,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
                } else {
                power = action("") { if(!powerCovered()) { host().toggleService() } }.apply {
                    contentDescription = getString(R.string.qmobile_connect)
                    background = MobileOrbArtwork(requireContext(), getString(R.string.qmobile_orb_idle), MobileHomeLayout.compactControl)
                    // A remote or keyboard has no ripple to show where it stands.
                    setOnFocusChangeListener { button,focused -> (button.background as? MobilePowerArtwork)?.focused=focused }
                    var pressAnimator: android.animation.ValueAnimator? = null
                    var serverTouch = false
                    setOnTouchListener { _, event ->
                        val orb = background as? MobileOrbArtwork
                        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
                            serverTouch = orb?.hitsServer(event.x, event.y) == true
                        if (serverTouch) {
                            if (event.actionMasked == android.view.MotionEvent.ACTION_UP && orb?.hitsServer(event.x, event.y) == true)
                                openConnections()
                            if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                                event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) serverTouch = false
                            return@setOnTouchListener true
                        }
                        // The new button spans its row for the line under it: only a touch on the disc presses it.
                        if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN) {
                            val disc=dp(MobileHomeLayout.orbSize(true))
                            val reach=MobileOrbArtwork.radius(disc)*1.35f
                            val dx=event.x-width/2f; val dy=event.y-MobileOrbArtwork.centerY(disc)
                            if(dx*dx+dy*dy>reach*reach) return@setOnTouchListener true
                        }
                        val artwork=background as? MobilePowerArtwork
                        val target=when(event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> .92f
                            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> 1f
                            else -> null
                        }
                        if(artwork!=null && target!=null) {
                            pressAnimator?.cancel()
                            pressAnimator=android.animation.ValueAnimator.ofFloat(artwork.pressScale,target).apply {
                                duration=if(target<1f) 90 else 150
                                interpolator=android.view.animation.DecelerateInterpolator()
                                addUpdateListener { artwork.pressScale=it.animatedValue as Float }
                                start()
                            }
                        }
                        false
                    }
                }
                run {
                    // A smaller button right under the subscription: the servers and the subscription's actions keep the screen.
                    // The view spans the row and is 16 dp taller than the disc: the subscription and server line has the width.
                    val orb=MobileHomeLayout.orbSize(true)
                    val button = power
                    val artwork=button?.background as? MobileOrbArtwork
                    artwork?.discSize=dp(orb)
                    centre.addView(button, FrameLayout.LayoutParams(-1, dp(orb+16), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
                    if(dockBottom) {
                        centre.background=MobileDockGlass(MobilePalette.cardDp*resources.displayMetrics.density,MobileOrbArtwork.centerY(dp(orb)),MobileOrbArtwork.radius(dp(orb))*1.26f,dp(104*orb/190).toFloat())
                        // The check and the speed hold the dock's lower corners: the line keeps between them.
                        button?.addOnLayoutChangeListener { view,_,_,_,_,_,_,_,_ -> artwork?.textRoom=(view.width-2*dp(14+92+6)).toFloat() }
                    }
                    controlParent.addView(centre, LinearLayout.LayoutParams(-1, dp(if(dockBottom) orb+20 else orb+16)).apply { topMargin=dp(4) })
                    // The subscription and the server on two lines when one is too narrow for them: the button grows by that line.
                    artwork?.linesChanged={ lines -> centre.post {
                        if (button == null || button !== power || !centre.isAttachedToWindow) return@post
                        val extra=if(lines==2) dp(16) else 0
                        button.layoutParams=button.layoutParams.apply { height=dp(orb+16)+extra }
                        centre.layoutParams=centre.layoutParams.apply { height=dp(if(dockBottom) orb+20 else orb+16)+extra }
                    } }
                }
                }
                if(!dockBottom) side.addView(hero,LinearLayout.LayoutParams(-1,-2))
                run {
                    sheetDown=text("↓ "+rateText(lastDown),12f,muted).apply { setPadding(dp(6),dp(2),dp(6),dp(2));maxLines=1 }
                    sheetUp=text("↑ "+rateText(lastUp),12f,muted).apply { setPadding(dp(6),dp(2),dp(6),dp(2));maxLines=1 }
                    // A fixed height: one line or two beside the speed, the list under it stays put.
                    if(dockBottom && !homeSwitchesOn()) {
                        // Either side of the caption in the panel, the same distance from its edges.
                        dockLeft=FrameLayout(requireContext())
                        centre.addView(dockLeft,FrameLayout.LayoutParams(dp(92),-2,Gravity.START or Gravity.BOTTOM).apply { marginStart=dp(14);bottomMargin=dp(14) })
                        val speed=LinearLayout(requireContext()).apply {
                            orientation=LinearLayout.VERTICAL
                            for(label in listOf(sheetDown,sheetUp)) { label?.gravity=Gravity.END or Gravity.CENTER_VERTICAL;addView(label,LinearLayout.LayoutParams(-1,dp(22))) }
                        }
                        sheetSpeed=speed
                        centre.addView(speed,FrameLayout.LayoutParams(dp(92),-2,Gravity.END or Gravity.BOTTOM).apply { marginEnd=dp(14);bottomMargin=dp(14) })
                    } else {
                    // Speed changes every second: in fixed boxes that repaints two labels, not the layout of the whole screen.
                    statusRow=LinearLayout(requireContext()).apply {
                        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),0,dp(6),0);setTag(R.id.home_part,"control")
                        for(label in listOf(sheetDown,sheetUp)) { label?.gravity=Gravity.END or Gravity.CENTER_VERTICAL;addView(label,LinearLayout.LayoutParams(dp(84),dp(24))) }
                    }
                    sheetSpeed=statusRow
                    // At the bottom the check and speed stay above the switches, next to the list.
                    // Two lines of the check fit; no taller, so no empty band under it.
                    if(dockBottom) controlParent.addView(statusRow,0,LinearLayout.LayoutParams(-1,dp(34)))
                    else side.addView(statusRow,LinearLayout.LayoutParams(-1,dp(34)))
                    }
                }
                updateState()
                val imports = LinearLayout(requireContext())
                fun importButton(label: String, icon: Int, callback: () -> Unit) = LinearLayout(requireContext()).apply {
                    gravity=Gravity.CENTER; isFocusable=true; contentDescription=label
                    setOnClickListener { callback() }
                    background=tile()
                    addView(ImageView(requireContext()).apply { setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(foregroundColor); importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(24),dp(24)).apply { marginEnd=dp(10) })
                    addView(text(label,14f).apply { setPadding(0,0,0,0); importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                }
                imports.addView(importButton(getString(R.string.qmobile_clipboard), R.drawable.ic_mobile_clipboard) { importClipboard() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
                imports.addView(importButton(getString(R.string.qmobile_qr), R.drawable.ic_mobile_qr) { startActivity(Intent(requireContext(), ScannerActivity::class.java)) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
                if (hasServers) {
                    val above=FrameLayout(requireContext())
                    currentCheck=text(currentPing ?: getString(R.string.qmobile_check_connection),12f,muted).apply {
                        id = R.id.current_connection_check
                        // Text taller than its box gets a scroll bar on some phones, so it always fits.
                        setLines(2);includeFontPadding=false;setPadding(dp(2),0,dp(2),0);gravity=Gravity.BOTTOM
                        isFocusable=true
                        tag=MobileFeedback.NONE
                        setOnClickListener { checkCurrentConnection() }
                    }
                    above.addView(currentCheck,FrameLayout.LayoutParams(-2,-2,Gravity.START or Gravity.CENTER_VERTICAL))
                    subscriptionTop=above
                    above.layoutParams=LinearLayout.LayoutParams(-1,dp(64))
                    updateState()
                } else { currentCheck=null;subscriptionTop=null }
                geoBanner = LinearLayout(requireContext()).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12),dp(8),dp(12),dp(8)); minimumHeight = dp(48)
                    background = tile()
                    visibility = View.GONE
                    // A tap hides the card; a new download shows it again.
                    contentDescription = getString(R.string.update_action_hide)
                    setOnClickListener { tkm.vitamin.vpn.route.ProviderGeoAssets.dismiss() }
                }
                geoStatus = text("",14f).apply { setPadding(0,0,dp(12),0) }
                geoProgress = ProgressBar(requireContext()).apply { isIndeterminate = true; indeterminateTintList = android.content.res.ColorStateList.valueOf(blue); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                geoCheck = ImageView(requireContext()).apply { setImageResource(R.drawable.ic_baseline_check_circle_24); imageTintList = android.content.res.ColorStateList.valueOf(Color.rgb(76,175,80)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                geoBanner!!.addView(geoStatus,LinearLayout.LayoutParams(0,-2,1f))
                geoBanner!!.addView(geoProgress,LinearLayout.LayoutParams(dp(24),dp(24)))
                geoBanner!!.addView(geoCheck,LinearLayout.LayoutParams(dp(24),dp(24)))
                // Under the decoration, right above the subscriptions it is about.
                // In the new style the check sits beside the speed, under the button.
                subscriptionTop?.let { if(dockLeft!=null) { currentCheck?.setLines(3); currentCheck?.let { check -> fitWords(check,12f) }; it.layoutParams=FrameLayout.LayoutParams(-1,-2); dockLeft?.addView(it) } else if(statusRow!=null) {
                    // A narrow column (tablets, split screen) wraps the label onto a third line the row cuts off: it shrinks instead.
                    it.layoutParams=LinearLayout.LayoutParams(0,-1,1f); statusRow?.addView(it,0)
                    currentCheck?.let { check -> check.layoutParams=FrameLayout.LayoutParams(-1,-1); check.gravity=Gravity.START or Gravity.CENTER_VERTICAL; androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(check,8,12,1,android.util.TypedValue.COMPLEX_UNIT_SP) }
                } else body.addView(it) }
                if(!chipBottom && chipNear) chipRow?.let { side.addView(it,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6);bottomMargin=dp(6) }) }
                updateGeoStatus()
                val serverPanel=LinearLayout(requireContext()).apply {
                    orientation=LinearLayout.VERTICAL;clipToOutline=true
                }
                run {
                    val area=FrameLayout(requireContext()).also { serverDropArea=it }
                    area.addView(serverPanel,FrameLayout.LayoutParams(-1,-2))
                    body.addView(area,LinearLayout.LayoutParams(-1,0,1f))
                    val tabs=LinearLayout(requireContext()).apply { gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(6),0,0) }
                    fun indicator(left: Boolean)=ImageView(requireContext()).apply {
                        setImageResource(R.drawable.ic_mobile_chevron)
                        imageTintList=android.content.res.ColorStateList.valueOf(blue)
                        rotation=if(left) 180f else 0f
                        scaleType=ImageView.ScaleType.CENTER_INSIDE
                        alpha=.35f
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    groupLeftIndicator=indicator(true)
                    groupRightIndicator=indicator(false)
                    val strip=LinearLayout(requireContext()).apply { orientation=LinearLayout.HORIZONTAL }
                    val stripScroll=HorizontalScrollView(requireContext()).apply {
                        isHorizontalScrollBarEnabled=false;isFillViewport=true
                        addView(strip,FrameLayout.LayoutParams(-2,-2))
                        val viewport=this
                        val taps=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener() {
                            override fun onSingleTapUp(event:MotionEvent):Boolean {
                                if(reordering) return false
                                val x=viewport.scrollX+event.x
                                return strip.childrenList().firstOrNull { x>=it.left && x<it.right }?.performClick() ?: false
                            }
                        })
                        setOnTouchListener { _,event -> taps.onTouchEvent(event);false }
                        setOnScrollChangeListener { _,_,_,_,_ -> updateGroupIndicators() }
                        addOnLayoutChangeListener { _,left,_,right,_,oldLeft,_,oldRight,_ ->
                            if(right-left!=oldRight-oldLeft) sizeGroupTabs()
                            updateGroupIndicators()
                        }
                    }
                    groupStrip=strip;groupStripScroll=stripScroll
                    tabs.addView(groupLeftIndicator,LinearLayout.LayoutParams(dp(14),dp(20)))
                    tabs.addView(stripScroll,LinearLayout.LayoutParams(0,dp(54),1f))
                    tabs.addView(groupRightIndicator,LinearLayout.LayoutParams(dp(14),dp(20)))
                    // The new style opens these only while a server is being dragged to another subscription.
                    groupTabs=tabs
                    serverPanel.addView(tabs,LinearLayout.LayoutParams(-1,0))
                    serverPanel.addView(geoBanner,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(5),dp(4),dp(5),0) })
                }
                val serverColumn=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
                val serverScroll=ScrollView(requireContext()).apply {
                    isVerticalScrollBarEnabled=false; isHorizontalScrollBarEnabled=false
                    clipToPadding=true
                    // Rows melt away at the edges of the list instead of being cut off.
                    isVerticalFadingEdgeEnabled=true;setFadingEdgeLength(dp(20))
                    addView(serverColumn,FrameLayout.LayoutParams(-1,-2))
                    setOnScrollChangeListener { scroll, _, y, _, _ ->
                        if (scroll === serverScrollView && !serverScrollRestorePending) groupScrollPositions[renderedGroupId]=y
                    }
                }
                serverHeader=FrameLayout(requireContext()).also { serverPanel.addView(it,LinearLayout.LayoutParams(-1,-2)) }
                serverPanel.addView(serverScroll,LinearLayout.LayoutParams(-1,-2))
                serverRows=serverColumn; serverScrollView=serverScroll
                if(!hasServers) {
                    body.addView(View(requireContext()), LinearLayout.LayoutParams(-1,0,1f))
                    val identity=LinearLayout(requireContext()).apply { gravity=Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL }
                    identity.addView(text("HWID: $hwid",14f,muted).apply { setPadding(dp(4),dp(4),dp(4),dp(4));maxLines=1;maxWidth=(resources.displayMetrics.widthPixels-dp(96)).coerceAtLeast(dp(120));ellipsize=android.text.TextUtils.TruncateAt.MIDDLE;contentDescription="HWID: $hwid" },LinearLayout.LayoutParams(-2,-2))
                    identity.addView(iconAction(R.drawable.ic_mobile_copy_outline,"Скопировать HWID") { SagerNet.trySetPrimaryClip(hwid) }.apply {
                        imageTintList=android.content.res.ColorStateList.valueOf(blue)
                        setPadding(dp(13),dp(13),dp(13),dp(13))
                    },LinearLayout.LayoutParams(dp(40),dp(40)))
                    body.addView(identity,LinearLayout.LayoutParams(-1,-2))
                    body.addView(emptyState(),LinearLayout.LayoutParams(-1,-2))
                    if (MobileHomeLayout.SHOW_ADD) body.addView(imports,LinearLayout.LayoutParams(-1,dp(48)))
                }
                if(chipBottom && chipNear) chipRow?.let { body.addView(it,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) }) }
                if(dockBottom) body.addView(controlParent,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
                if(chipBottom && !chipNear) chipRow?.let { body.addView(it,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) }) }
                // With the switches the state line and the check-and-speed line are one row, without a second half-empty line:
                // the state and the server on the left, the check and the speed on the right.
                val status=statusRow
                val stateLine=power
                if(homeSwitchesOn() && status!=null && stateLine!=null && stateLine.tag!=SWITCH_CELL) {
                    (stateLine.parent as? ViewGroup)?.removeView(stateLine)
                    val check=status.childrenList().firstOrNull { it!==sheetDown && it!==sheetUp }
                    status.removeAllViews()
                    stateLine.tag=SWITCH_CELL;stateLine.gravity=Gravity.START or Gravity.CENTER_VERTICAL;stateLine.setPadding(0,0,dp(8),0)
                    status.addView(stateLine,LinearLayout.LayoutParams(0,-1,1f))
                    val speeds=LinearLayout(requireContext()).apply { gravity=Gravity.END;listOfNotNull(sheetDown,sheetUp).forEach { addView(it,LinearLayout.LayoutParams(dp(78),dp(20))) } }
                    status.addView(LinearLayout(requireContext()).apply {
                        orientation=LinearLayout.VERTICAL;gravity=Gravity.END or Gravity.CENTER_VERTICAL
                        check?.let { addView(it,LinearLayout.LayoutParams(dp(156),-2)); currentCheck?.gravity=Gravity.END or Gravity.CENTER_VERTICAL }
                        addView(speeds,LinearLayout.LayoutParams(-2,-2))
                    },LinearLayout.LayoutParams(-2,-1))
                    // updateState() may have hidden this row before it became the shared state container.
                    status.visibility=View.VISIBLE
                    // Only the speed hides while disconnected; the state stays readable.
                    sheetSpeed=speeds
                    // As tall as its three lines or the check over the speed, whichever is taller.
                    status.minimumHeight=dp(46);status.setPadding(status.paddingLeft,dp(4),status.paddingRight,dp(4))
                    status.layoutParams=status.layoutParams.apply { height=-2 }
                }
                // The parts chosen in the editor move from above the list into its own scroll, in their order; the others
                // stay on the screen. What belongs to no part (the check line, the geo notice) goes with the list.
                val listHolder=serverDropArea
                val listIndex=listHolder?.let { column.indexOfChild(it) } ?: -1
                val scrollParts=MobileHomeLayout.scrollParts
                if (groupHeaderJoined || (scrollParts.isNotEmpty() && !landscape && listIndex > 0)) {
                    val head=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
                    (0 until if (landscape) 0 else listIndex).map { column.getChildAt(it) }.filter { (it.getTag(R.id.home_part) as? String).let { part -> part==null || part in scrollParts } }.forEach { child ->
                        val params=child.layoutParams;column.removeView(child);head.addView(child,params)
                    }
                    val scrolled=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
                    // The subscription's heading keeps its own padding: no extra gap under the parts.
                    scrolled.addView(head,LinearLayout.LayoutParams(-1,-2))
                    // The subscription's own heading goes with it, above its servers.
                    if (groupHeaderJoined) serverHeader?.let { heading ->
                        (heading.parent as? ViewGroup)?.removeView(heading)
                        scrolled.addView(heading, LinearLayout.LayoutParams(-1, -2))
                    }
                    serverScroll.removeView(serverColumn)
                    scrolled.addView(serverColumn,LinearLayout.LayoutParams(-1,-2))
                    serverScroll.addView(scrolled,FrameLayout.LayoutParams(-1,-2))
                }
            }
            val serverColumn=serverRows ?: return@launch
            val serverScroll=serverScrollView ?: return@launch
            val groupDrag=groupReorder ?: MobileReorder(groupStrip!!,groupStripScroll!!,
                { reorderActive(it) },{ saveReorder(null,it) },
                { first,second -> (first in pinnedGroups())==(second in pinnedGroups()) },
                {},{}).also { groupReorder=it }
            val desired=mutableListOf<View>()
            val liveIds=groups.filter { it.first.id==focusedGroup }.flatMap { it.second }.map { it.id }.toSet()
            nextLatencyViews.keys.retainAll(liveIds); nextProfileRows.keys.retainAll(liveIds)
            val liveGroups=groups.map { it.first.id }.toSet()
            nextGroupViews.keys.retainAll(liveGroups); nextRefreshButtons.keys.retainAll(liveGroups)
            nextProfileReorders.keys.retainAll(liveGroups)
            profilePages.keys.retainAll(liveGroups)
            groupScrollPositions.keys.retainAll(liveGroups)
            nextGroupViews.keys.retainAll(setOf(focusedGroup))
            nextProfileReorders.keys.retainAll(setOf(focusedGroup))

            var firstGroup = true
            for ((groupIndex, pair) in groups.withIndex()) {
                val (group,profiles)=pair
                if(group.id!=focusedGroup) continue
                val signature=structure[groupIndex]
                val window=windows.getValue(group.id)
                if(profilePages[group.id]==pageSnapshot[group.id]) profilePages[group.id]=window.page
                val visibleProfiles=if(signature.collapsed) emptyList() else profiles.subList(window.start,window.end)
                val retainedEntry=nextGroupViews[group.id]
                val retained=if(withContext(Dispatchers.Default) { retainedEntry?.first==signature }) retainedEntry?.second else null
                if(retained != null) {
                    val retainedBox=retained as LinearLayout
                    val retainedRows=retainedBox.getChildAt(retainedBox.childCount-1) as LinearLayout
                    visibleProfiles.forEachIndexed { index,profile ->
                        val swipe=nextProfileRows[profile.id]?.parent as? MobileSwipeTile
                        if(swipe!=null && swipe.parent===retainedRows && retainedRows.getChildAt(index)!==swipe) {
                            retainedRows.removeView(swipe);retainedRows.addView(swipe,index)
                        }
                    }
                    desired.add(retained); firstGroup=false
                    profiles.forEach { nextLatencyViews[it.id]?.tag=it.latency }
                    continue
                }
                // A collapsed group or another page must release its old row references as well as its views.
                profiles.forEach { nextLatencyViews.remove(it.id);nextProfileRows.remove(it.id) }
                val box = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
                // The full list keeps each group's header with its rows; one subscription at a time pins it.
                val head = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
                val rows =LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
                // The auto selector leads the list and stays there: it is not bound to the drag, so no server can be dropped on it.
                val selectorId=profiles.firstOrNull { it.type=="autoselector" }?.id
                val visibleIds=visibleProfiles.map { p -> p.id }
                val profileDrag=MobileReorder(rows,serverScroll,{ reorderActive(it) },{ reordered ->
                    val full=if(selectorId!=null && selectorId in visibleIds) listOf(selectorId)+reordered else reordered
                    saveReorder(group.id,MobileProfilePaging.reorder(profiles.map { p -> p.id },visibleIds,full))
                }, onHoldMenu = { id -> openProfileMenu(id, group) })
                profileDrag.movable=true
                val receiveProfile: (Long,Long?) -> Unit = { id,before ->
                    moveProfile(id,group.id,before ?: profiles.getOrNull(window.end)?.id)
                }
                profileDrag.acceptFrom(box,positioned=true,receive=receiveProfile)
                serverDropArea?.let {
                    profileDrag.acceptFrom(it,allowSameList=true,positioned=true,receive=receiveProfile)
                }
                nextProfileReorders[group.id]=profileDrag
                val title = LinearLayout(requireContext()).apply { gravity = Gravity.CENTER_VERTICAL }
                val arrow = ImageView(requireContext()).apply {
                    setImageResource(R.drawable.ic_mobile_chevron); imageTintList=android.content.res.ColorStateList.valueOf(muted); rotation=if(signature.collapsed) 0f else 90f
                    visibility=View.GONE
                }
                val heading = LinearLayout(requireContext()).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(dp(12), 0, 0, 0)
                    minimumHeight = dp(48)
                    isFocusable = true
                }
                heading.addView(arrow,LinearLayout.LayoutParams(dp(20),dp(20)))
                val names=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL; setPaddingRelative(dp(10),dp(8),dp(4),dp(8)) }
                names.addView(text(group.displayName(), 17f).apply {
                    setPadding(0, 0, 0, 0)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    maxLines = 3
                    breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
                })
                if(group.isSubscription && group.subLastUpdate>0) names.addView(text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(group.subLastUpdate*1000)),10f,muted).apply { setPadding(0,dp(3),0,0) })
                heading.addView(names,LinearLayout.LayoutParams(0,-2,1f))
                run {
                    val chipHidden = MobileHomeLayout.chipHidden
                    MobileSubscriptionSwipe.bind(
                        heading,
                        if (chipHidden) ::groupPicker else null,
                        { editGroup(group, true) },
                        if (chipHidden) null else ({ host().displayFragmentWithId(R.id.nav_group) }),
                    ) { direction ->
                        val siblings = pickerGroups
                        val index = siblings.indexOfFirst { it.id == group.id }
                        if (index >= 0) siblings.getOrNull(index + direction)?.let { selectGroup(it.id) }
                    }
                }
                if (MobileHomeLayout.SHOW_GROUP_HEADER) {
                    title.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
                    if (MobileHomeLayout.SHOW_ADD && MobileHomeLayout.chipHidden) title.addView(subscriptionAction(R.drawable.ic_mobile_add,getString(R.string.qmobile_add)) { addMenu(title) },LinearLayout.LayoutParams(dp(40),dp(48)))
                    if (group.isSubscription) title.addView(subscriptionAction(R.drawable.ic_mobile_refresh,getString(R.string.qmobile_refresh)) { SubscriptionClient.refreshGroup(group.id,false) }.apply { isEnabled=!SubscriptionClient.states.value.containsKey(group.id); alpha=1f;nextRefreshButtons[group.id]=this },LinearLayout.LayoutParams(dp(40),dp(48)))
                    title.addView(subscriptionAction(R.drawable.ic_mobile_test,getString(R.string.qmobile_tests)) { testMenu(profiles.map { it.id }.toLongArray(),group.displayName(),group.id,true) },LinearLayout.LayoutParams(dp(40),dp(48)))
                    lateinit var more: ImageButton
                    more=subscriptionAction(R.drawable.ic_mobile_more,getString(R.string.qmobile_more)) { groupMenu(group,more) }
                    title.addView(more,LinearLayout.LayoutParams(dp(40),dp(48)))
                    head.addView(title)
                }
                // When the subscription's servers were last downloaded: the line above the routing.
                // The date the subscription was updated and, under it, the routing: the four buttons stand at their right,
                // the way the original Rawline had them, rather than in a bar of their own at the top.
                val meta = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
                if (group.isSubscription && group.subLastUpdate > 0 && !MobileHomeLayout.SHOW_GROUP_HEADER) meta.addView(text(getString(R.string.qmobile_subscription_updated_at, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(group.subLastUpdate * 1000))), 11f, muted).apply {
                    maxLines = 1
                    setPaddingRelative(0, dp(4), dp(10), dp(2)); compoundDrawablePadding = dp(6)
                    val clock = androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ic_mobile_clock)?.mutate()?.apply { setTint(muted); setBounds(0, 0, dp(14), dp(14)) }
                    setCompoundDrawablesRelative(clock, null, null, null)
                }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(2) })
                // Which routing this subscription's servers run with, one line above its card and notes.
                // As wide as its text, so a press lights the line itself and not the whole width of the card.
                if (signature.route.isNotEmpty()) meta.addView(text(signature.route,11f,muted).apply {
                    // Wraps rather than cutting the Xray part of the label off.
                    maxLines=3
                    setPaddingRelative(0,dp(4),dp(10),dp(4));compoundDrawablePadding=dp(6);gravity=Gravity.CENTER_VERTICAL
                    val icon=androidx.core.content.ContextCompat.getDrawable(requireContext(),R.drawable.ic_mobile_route)?.mutate()?.apply { setTint(muted);setBounds(0,0,dp(14),dp(14)) }
                    setCompoundDrawablesRelative(icon,null,null,null)
                    contentDescription=signature.route
                    isFocusable=true;setOnClickListener { routePicker() };MobileFeedback.apply(this,radius=12f)
                },LinearLayout.LayoutParams(-2,-2).apply { bottomMargin=dp(4) })
                // Refresh, latency test, the menu and the settings, right of the lines above. They are the buttons the
                // subscription's row has always had: a thin frame on the screen, the same size, not a filled tile.
                val actions = LinearLayout(requireContext()).apply { gravity = Gravity.CENTER_VERTICAL; setTag(R.id.home_part,"tiles") }
                actions.addView(subscriptionAction(R.drawable.ic_mobile_refresh,getString(R.string.qmobile_refresh)) { SubscriptionClient.refreshGroup(group.id,false) }.apply {
                    // A group without a subscription has nothing to update.
                    if (group.isSubscription) { isEnabled = !SubscriptionClient.states.value.containsKey(group.id); alpha = 1f; nextRefreshButtons[group.id] = this }
                    else { isEnabled = false; alpha = .4f }
                }, LinearLayout.LayoutParams(dp(40), dp(48)))
                actions.addView(subscriptionAction(R.drawable.ic_mobile_test,getString(R.string.qmobile_ping)) { pingGroup(group) }, LinearLayout.LayoutParams(dp(40),dp(48)))
                lateinit var groupMore: ImageButton
                groupMore = subscriptionAction(R.drawable.ic_mobile_more,getString(R.string.qmobile_more)) { groupMenu(group, groupMore) }
                actions.addView(groupMore, LinearLayout.LayoutParams(dp(40),dp(48)))
                actions.addView(subscriptionAction(R.drawable.ic_mobile_settings,getString(R.string.qmobile_settings)) { host().displayFragmentWithId(R.id.nav_settings) }, LinearLayout.LayoutParams(dp(40),dp(48)))
                // The lines keep the width, the buttons their place; a subscription without them still shows the buttons.
                val metaRow = LinearLayout(requireContext()).apply { gravity = Gravity.CENTER_VERTICAL; setPaddingRelative(heading.paddingStart + names.paddingStart, 0, 0, 0) }
                metaRow.addView(meta, LinearLayout.LayoutParams(0,-2,1f))
                metaRow.addView(actions, LinearLayout.LayoutParams(-2,-2).apply { marginStart = dp(2) })
                head.addView(metaRow, LinearLayout.LayoutParams(-1,-2))
                if (group.isSubscription && group.subOptions.showInfoCard) {
                    val quota=group.subInfo
                    // The traffic bar only when the provider sends a quota: "unknown" is a row of nothing.
                    if (quota.valid && quota.hasQuota) {
                        val traffic=LinearLayout(requireContext()).apply { gravity=Gravity.CENTER_VERTICAL; setPadding(dp(12),0,dp(12),dp(8)) }
                        traffic.addView(iconAction(R.drawable.ic_mobile_info,getString(R.string.qmobile_subscription_info)) {
                            // The app's own subscription keeps its address to itself: only the provider's page opens.
                            val url = quota.webUrl.ifBlank { if (SubscriptionLinks.isBuiltIn(group.url)) "" else group.url }
                            val uri = android.net.Uri.parse(url)
                            if (uri.scheme == "https" || uri.scheme == "http") runCatching {
                                startActivity(Intent(Intent.ACTION_VIEW, uri))
                            }
                        },LinearLayout.LayoutParams(dp(32),dp(32)))
                        val bar=FrameLayout(requireContext()).apply { background=GradientDrawable().apply { setColor(toolbarColor); cornerRadius=dp(MobilePalette.rowDp).toFloat(); setStroke(1,MobilePalette.outline) } }
                        val upload=quota.upload.coerceAtLeast(0); val download=quota.download.coerceAtLeast(0)
                        val bytes=if(download>Long.MAX_VALUE-upload) Long.MAX_VALUE else upload+download
                        val used=TrafficFormat.format(bytes)
                        val total=if(quota.total>0) TrafficFormat.format(quota.total) else "\u221e"
                        val usage="$used / $total"
                        bar.addView(text(usage,11f).apply {
                            gravity=Gravity.CENTER; setPadding(dp(6),dp(2),dp(6),dp(2))
                            setSingleLine(true)
                            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this,9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                        },FrameLayout.LayoutParams(-1,-1))
                        traffic.addView(bar,LinearLayout.LayoutParams(0,dp(28),1f).apply { marginStart=dp(8) })
                        if (quota.supportUrl.isNotBlank()) traffic.addView(iconAction(R.drawable.ic_mobile_globe,getString(R.string.qmobile_subscription_info)) {
                            val uri = android.net.Uri.parse(quota.supportUrl)
                            if (uri.scheme == "https" || uri.scheme == "http") runCatching { startActivity(Intent(Intent.ACTION_VIEW,uri)) }
                        },LinearLayout.LayoutParams(dp(32),dp(32)))
                        // The provider's own figures are hidden: they describe a foreign subscription, not ours.
                        traffic.visibility = android.view.View.GONE
                        head.addView(traffic)
                    }
                    if (quota.expire > 0) head.addView(text(getString(R.string.qmobile_expiry,java.text.DateFormat.getDateInstance().format(java.util.Date(quota.expire*1000))),11f,muted).apply { setPadding(dp(14),0,dp(14),dp(8)); visibility = android.view.View.GONE })
                    if (quota.announce.isNotBlank()) head.addView(text(quota.announce,12f,muted).apply {
                        setPadding(dp(14),0,dp(14),dp(10))
                        visibility = android.view.View.GONE
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        maxLines=if(group.id in openNotes) Int.MAX_VALUE else 2
                        setOnClickListener {
                            if(!openNotes.add(group.id)) openNotes.remove(group.id)
                            maxLines=if(group.id in openNotes) Int.MAX_VALUE else 2
                        }
                    })
                }
                // Where the WARP server stands while it is missing: the row that brings it back.
                // Offered once there is something to restore or a try failed - not on a fresh install - and in
                // every group, so a list that lost its WARP server says the same wherever it is shown.
                var warpRowAdded = !WarpProfile.needsGenerateRow()
                for ((profileIndex,profile) in visibleProfiles.withIndex()) {
                    if(!warpRowAdded && profile.type!="autoselector") {
                        warpRowAdded=true
                        rows.addView(warpGenerateRow(group),LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(8),0,dp(8),dp(3)) })
                    }
                    // Give input and animation callbacks a turn even when a page contains complex rows.
                    if(previousStructure!=null && profileIndex>0 && profileIndex%12==0) kotlinx.coroutines.delay(1)
                    val row = LinearLayout(requireContext()).apply {
                        gravity = Gravity.CENTER_VERTICAL; background = tile(profile.id == selected)
                        minimumHeight = dp(48)
                        isFocusable = true
                        setOnClickListener {
                            val previous = DataStore.selectedProxy
                            if (previous == profile.id) return@setOnClickListener
                            DataStore.selectedProxy = profile.id
                            if (DataStore.serviceState.canStop) requireContext().sendBroadcast(Intent(Action.SWITCH_PROFILE).setPackage(requireContext().packageName).putExtra(Action.EXTRA_PROFILE_ID, profile.id))
                            updateState()
                        }
                    }
                    nextProfileRows[profile.id]=row
                    val displayName=profile.displayName().trim()
                    // The first flag of the name moves to the badge, wherever it stands.
                    val shownFlag=MobileCountryFlags.first(displayName)
                    val badge=flagBadge(providerTags[profile.id].orEmpty().ifEmpty { displayName },profile.testCountry)
                    row.addView(badge,LinearLayout.LayoutParams(dp(28),dp(28)).apply { marginStart=dp(10) })
                    val labels = LinearLayout(requireContext()).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(8), dp(5), dp(6), dp(5))
                    }
                    val title = shownFlag?.let { displayName.removeRange(it.range).replace("  ", " ").trim() } ?: displayName
                    labels.addView(text(title, 15f).apply {
                        setTypeface(typeface, Typeface.BOLD)
                        includeFontPadding = false
                        setPadding(0, 0, 0, dp(2))
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (DataStore.showServerAddress) {
                        val address = profile.displayAddress()
                        if (address.isNotEmpty()) {
                            labels.addView(text(address, 11.5f, muted).apply {
                                alpha = 0.85f
                                includeFontPadding = false
                                setPadding(0, 0, 0, dp(2))
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            })
                        }
                    }
                    labels.addView(text(profile.displayProtocol(), 12f, muted).apply {
                        includeFontPadding = false
                        setPadding(0, 0, 0, 0)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                    val pinnedServer=profile.id in pinnedProfileIds
                    if(pinnedServer) row.addView(ImageView(requireContext()).apply { setImageResource(R.drawable.ic_mobile_pin); imageTintList=android.content.res.ColorStateList.valueOf(muted); contentDescription=getString(R.string.qmobile_pinned) },LinearLayout.LayoutParams(dp(16),dp(16)))
                    val latency=FrameLayout(requireContext()).apply { tag=profile.latency }
                    nextLatencyViews[profile.id]=latency
                    row.addView(latency,LinearLayout.LayoutParams(dp(62),dp(32)))
                    // The selector's panel has a button of its own.
                    if(profile.type=="autoselector") row.addView(ImageView(requireContext()).apply { setImageResource(R.drawable.ic_baseline_show_chart_24); imageTintList=android.content.res.ColorStateList.valueOf(muted); setPadding(dp(6),dp(6),dp(6),dp(6)); contentDescription=getString(R.string.autosel_stats_title); setOnClickListener { startActivity(AutoSelectorStatusActivity.intent(requireContext(),profile.id)) } },LinearLayout.LayoutParams(dp(32),dp(32)))
                    // Only the auto selector has settings of its own; an ordinary server is not to be edited.
                    if(profile.type=="autoselector") row.addView(ImageView(requireContext()).apply { setImageResource(R.drawable.ic_mobile_settings); setPadding(dp(6),dp(6),dp(6),dp(6)); contentDescription=getString(R.string.qmobile_edit); setOnClickListener { startActivity(profile.profileSettingsIntent(requireContext(),group.isSubscription)) } },LinearLayout.LayoutParams(dp(32),dp(32)))
                    // The app's own WARP server is managed the same way: a menu of its own, and nothing else.
                    val warpRow=profile.type!="autoselector" && WarpProfile.isWarp(profile.id)
                    if(warpRow) row.addView(ImageView(requireContext()).apply {
                        setImageResource(R.drawable.ic_mobile_more); imageTintList=android.content.res.ColorStateList.valueOf(muted)
                        setPadding(dp(6),dp(6),dp(6),dp(6)); contentDescription=getString(R.string.qmobile_more)
                        setOnClickListener { warpMenu(it,profile,group) }
                    },LinearLayout.LayoutParams(dp(32),dp(32)))
                    if(profile.type=="autoselector") {
                        // Nothing to swipe to on the auto selector: its row is plain.
                        rows.addView(row, LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(8),0,dp(8),dp(3)) })
                    } else {
                        // A server swipes to its latency test and to pinning it above the rest of the group.
                        val pinLabel = if (pinnedServer) R.string.qmobile_unpin else R.string.qmobile_pin
                        val swipe = MobileSwipeTile(requireContext(), row, { buildList<View> {
                            add(iconAction(R.drawable.ic_mobile_test,getString(R.string.qmobile_ping),Color.rgb(36,171,85)) { openSwipe?.closeActions(); testMenu(longArrayOf(profile.id),profile.displayName(),group.id) })
                            // A pin moves the WARP server nowhere: it always follows the auto selector.
                            if(!warpRow) add(iconAction(R.drawable.ic_mobile_pin,getString(pinLabel),Color.rgb(124,107,242)) {
                                openSwipe?.closeActions()
                                PinnedServers.toggle(profile.id)
                                pinnedProfileIds = PinnedServers.ids()
                                refresh()
                            })
                        } }).apply {
                            trailingActionCount = if(warpRow) 1 else 2
                            autoCloseMs = 3000
                            onOpened={ opened -> openSwipe?.takeIf { it!==opened }?.closeActions(); openSwipe=opened }
                        }
                        // Nor is it dragged: the stored order never decides where it stands.
                        if(!warpRow) profileDrag.bind(row,swipe,profile.id)
                        if(activeProfileDrag?.draggedId==profile.id) swipe.visibility=View.INVISIBLE
                        rows.addView(swipe, LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(8),0,dp(8),dp(3)) })
                    }
                }
                if(!warpRowAdded) {
                    warpRowAdded=true
                    rows.addView(warpGenerateRow(group),LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(8),0,dp(8),dp(3)) })
                }
                if(!signature.collapsed && profiles.size>MobileProfilePaging.PAGE_SIZE) {
                    val paging=LinearLayout(requireContext()).apply { gravity=Gravity.CENTER_VERTICAL }
                    fun pageButton(label:Int,target:Int,enabled:Boolean)=action(getString(label)) {
                        profilePages[group.id]=target;refresh()
                    }.apply { isEnabled=enabled;alpha=if(enabled) 1f else .4f;setPadding(dp(8),dp(12),dp(8),dp(12)) }
                    paging.addView(pageButton(R.string.dashboard_previous_servers,window.page-1,window.hasPrevious),LinearLayout.LayoutParams(-2,-2))
                    paging.addView(text(getString(R.string.dashboard_server_page,window.start+1,window.end,window.total),12f,muted).apply { gravity=Gravity.CENTER;setPadding(dp(4),dp(12),dp(4),dp(12)) },LinearLayout.LayoutParams(0,-2,1f))
                    paging.addView(pageButton(R.string.dashboard_next_servers,window.page+1,window.hasNext),LinearLayout.LayoutParams(-2,-2))
                    rows.addView(paging)
                }
                rows.visibility=if(signature.collapsed) View.GONE else View.VISIBLE
                if(hasServers && profiles.isEmpty()) rows.addView(emptyState(),LinearLayout.LayoutParams(-1,-2))
                box.addView(rows)

                box.layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=if(firstGroup) 0 else dp(16) }
                nextGroupViews[group.id]=signature to box
                groupHeads[group.id]=head
                desired.add(box)
                firstGroup = false
            }
            // A retained box keeps its header, which has to follow it into a rebuilt screen.
            serverHeader?.let { pinned ->
                groupHeads.keys.retainAll(setOf(focusedGroup))
                val head=groupHeads[focusedGroup]
                if(head==null) pinned.removeAllViews()
                else if(head.parent!==pinned) {
                    (head.parent as? ViewGroup)?.removeView(head)
                    pinned.removeAllViews()
                    pinned.addView(head,FrameLayout.LayoutParams(-1,-2))
                }
            }
            val restorePosition = if (previousGroup == focusedGroup) {
                if (previousScroll === serverScroll && !serverScrollRestorePending) serverScroll.scrollY
                else groupScrollPositions[focusedGroup] ?: previousPosition ?: 0
            } else groupScrollPositions[focusedGroup] ?: 0
            serverColumn.childrenList().filter { it !in desired }.forEach { serverColumn.removeView(it) }
            desired.forEachIndexed { index, box ->
                (box.layoutParams as LinearLayout.LayoutParams).topMargin=if(index==0) 0 else dp(16)
                if(serverColumn.getChildAt(index) !== box) {
                    (box.parent as? ViewGroup)?.removeView(box)
                    serverColumn.addView(box,index)
                }
            }
            // Publish the selection only after its description and profile list are ready to draw.
            pickerGroups=groups.map { it.first }
            groupChip?.text=pickerGroups.firstOrNull { it.id==focusedGroup }?.displayName().orEmpty()
            groupDrag.prune()
            nextProfileReorders[focusedGroup]?.let { renderGroupStrip(pickerGroups,focusedGroup,it,groupDrag) }
            renderedGroupId=focusedGroup
            groupScrollPositions[focusedGroup] = restorePosition
            serverScrollRestorePending = true
            // Restore before drawing, after layout knows the new row heights.
            serverScroll.viewTreeObserver.addOnPreDrawListener(object: android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    serverScroll.viewTreeObserver.removeOnPreDrawListener(this)
                    if (serverScroll !== serverScrollView || renderedGroupId != focusedGroup ||
                        !serverScrollRestorePending || groupScrollPositions[focusedGroup] != restorePosition) return true
                    serverScroll.scrollTo(0,restorePosition)
                    groupScrollPositions[focusedGroup] = serverScroll.scrollY
                    serverScrollRestorePending = false
                    pendingMovedProfile?.let { nextProfileRows[it] }?.let { row ->
                        pendingMovedProfile=null
                        row.post { row.requestRectangleOnScreen(android.graphics.Rect(0,0,row.width,row.height),false) }
                    }
                    return true
                }
            })
            latencyViews.clear();latencyViews.putAll(nextLatencyViews)
            profileRows.clear();profileRows.putAll(nextProfileRows)
            groupViews.clear();groupViews.putAll(nextGroupViews)
            refreshButtons.clear();refreshButtons.putAll(nextRefreshButtons)
            profileReorders.clear();profileReorders.putAll(nextProfileReorders)
            updateSubscriptionButtons()
            updateLatencies()
            updateState()
            // Commit only a completed render: a cancelled page build must be retried.
            renderedStructure=structure
            if (focusConnectOnRender && resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) {
                focusConnectOnRender=false
                power?.takeIf { it.isClickable }?.post { power?.requestFocus() }
            }
            completed=true
            } finally {
                if(!completed) { renderedStructure=null;if(!reordering) chromeKey=null }
                if(refreshPending) {
                    refreshPending=false
                    view?.post { refresh() }
                }
            }
        }
    }
    private fun checkCurrentConnection() {
        if(!DataStore.serviceState.connected || currentTestArmed) return
        val session=TestSessionClient.state.value
        val accepted=if(session.running) session.testCurrent && session.kind==TestSpec.KIND_URL
            else TestSessionClient.startCurrent(TestSpec.KIND_URL)
        if(!accepted) return
        currentResultJob?.cancel(); currentResultJob=null
        currentTestArmed=true
        currentPing=getString(R.string.qmobile_ping_checking)
        currentCheck?.text=currentPing
        updateState()
    }
    fun updateState() {
        if(!isAdded || !isResumed || isHidden || power==null) return
        // The card reads the key on its own schedule: the words it shows change by hours, not by seconds.
        licenseCard?.update()
        if(renderedSelectedProxy != DataStore.selectedProxy) {
            val previous = renderedSelectedProxy
            renderedSelectedProxy=DataStore.selectedProxy
            for (id in listOf(previous, renderedSelectedProxy)) profileRows[id]?.let { row ->
                row.background = tile(id == renderedSelectedProxy)
                MobileFeedback.apply(row)
            }
        }
        val state = DataStore.serviceState
        if(!state.connected || currentPingConnectionAt != DataStore.mobileConnectedAt || lastSubscriptionRefresh != SubscriptionReportDialog.refreshEpoch) {
            lastSubscriptionRefresh = SubscriptionReportDialog.refreshEpoch
            currentPing=null; currentTestArmed=false
            currentResultJob?.cancel(); currentResultJob=null
            currentPingConnectionAt=if(state.connected) DataStore.mobileConnectedAt else 0L
            currentCheck?.text=getString(R.string.qmobile_check_connection)
        }
        power?.isEnabled = state != tkm.vitamin.vpn.bg.BaseService.State.Stopping
        // The row under the button holds nothing while disconnected: it gives its room to the list; the dock's speeds keep theirs.
        sheetSpeed?.visibility=if(state.connected) View.VISIBLE else if(sheetSpeed?.getTag(R.id.home_part)!=null) View.GONE else View.INVISIBLE
        if(!state.connected) { lastDown=0L;lastUp=0L }
        val pendingMode = host().modeSwitch.pendingMode
        modeSwitches.forEach { (mode,switch) ->
            switch.isChecked = (state.canStop || (pendingMode != null && state == tkm.vitamin.vpn.bg.BaseService.State.Stopping)) &&
                (pendingMode ?: DataStore.serviceMode) == mode
        }
        val test=TestSessionClient.state.value
        val testing=test.running && test.kind==TestSpec.KIND_URL
        // A native transport reports its own steps, so a slow start no longer reads as one endless «Connecting…».
        val stage=nativeConnection?.takeIf { it.profileId==(if(state.connected) DataStore.currentProfile else DataStore.selectedProxy) }?.stage
        val caption=if(state == tkm.vitamin.vpn.bg.BaseService.State.Stopping) getString(R.string.stopping)
        else if(testing || state.canStop || state.connected) getString(when(stage) {
            tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.AUTHORIZING -> R.string.qmobile_carrier_authorizing
            tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.CAPTCHA -> R.string.qmobile_carrier_captcha
            tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.WAITING -> R.string.qmobile_carrier_waiting
            tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.RECONNECTING -> R.string.qmobile_reconnecting
            tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.PREPARING, tkm.vitamin.vpn.bg.carrier.NativeConnectionStage.CONNECTING ->
                R.string.qmobile_connecting
            else -> if(testing || currentTestArmed) R.string.qmobile_ping_checking else if(state.connected) R.string.qmobile_connected else R.string.qmobile_connecting
        }) else ""
        val description=getString(R.string.qmobile_connect) + ", " + caption.ifEmpty { getString(R.string.qmobile_disconnected) }
        power?.setTextColor(muted)
        (power?.background as? MobilePowerArtwork)?.connecting=state==tkm.vitamin.vpn.bg.BaseService.State.Connecting
        currentCheck?.visibility=if(state.connected) View.VISIBLE else View.INVISIBLE
        power?.apply {
            val artwork = background as? MobilePowerArtwork
            val accessibleLabel = if (artwork == null && state.connected) getString(R.string.home_connections) else description
            if (contentDescription != accessibleLabel) contentDescription = accessibleLabel
            if (artwork == null) {
                isClickable = state.connected
                isFocusable = state.connected
            } else if (artwork.connected != state.connected) {
                artwork.connected = state.connected
                val action = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CONTEXT_CLICK
                if (state.connected) androidx.core.view.ViewCompat.replaceAccessibilityAction(this, action, getString(R.string.home_connections)) { _, _ -> openConnections(); true }
                else androidx.core.view.ViewCompat.removeAccessibilityAction(this, action.id)
            }
            // The cell in a removed switch's place keeps its own alignment.
            if(tag!=SWITCH_CELL) { textSize=13f;gravity=Gravity.CENTER;setPadding(0,if(background is MobilePowerArtwork) dp(75*MobileHomeLayout.orbSize(false)/188) else dp(8),0,0) }
            val seconds=((android.os.SystemClock.elapsedRealtime()-DataStore.mobileConnectedAt)/1000).coerceAtLeast(0)
            if(background !is MobilePowerArtwork) {
                val elapsed=String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
                val server=if(state.connected) runningServer().second else ""
                // A line each, cut to the width on its own: a long subscription name no longer pushes the server out.
                val room=(width-totalPaddingLeft-totalPaddingRight).toFloat()
                val first=caption.ifEmpty { getString(R.string.qmobile_orb_idle) }+(if(state.connected) "  $elapsed" else "")
                // Half a row is narrow for the state and the time: the time alone then, it says connected by itself.
                // The server alone: the subscription's own name says nothing the screen does not already say.
                val label=listOf(if(state.connected && room>0f && paint.measureText(first)>room) elapsed else first,server)
                    .filter { it.isNotEmpty() }
                    .joinToString("\n") { if(room>0f && tag != SWITCH_CELL) android.text.TextUtils.ellipsize(it,paint,room,android.text.TextUtils.TruncateAt.END).toString() else it }
                if(text.toString()!=label) text=label
            }
            val fontSize=textSize
            (background as? MobilePowerArtwork)?.apply {
                captionSize=fontSize
                statusText=caption
                elapsedText=String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
                if(this is MobileOrbArtwork) {
                    // The selected subscription and server, connected or not, on their own line under the button.
                    groupText="";serverText=runningServer().second
                } else serverText=if(state.connected) runningServer().let { (group,server) -> if(group.isEmpty()) server else "[$group] $server" } else ""
            }
        }
    }
    private var runningServerCache: Pair<Pair<Long,Long>,Pair<String,String>>?=null
    private fun openConnections() {
        if (DataStore.serviceState.connected && !powerCovered())
            host().displayFragment(CurrentConnectionsFragment())
    }
    /** The subscription and the server in use, looked up once per selection. */
    private fun runningServer(): Pair<String,String> {
        // The choice first: the running profile changes only once the service has reloaded, a second later.
        val id=DataStore.selectedProxy.takeIf { it>0 } ?: DataStore.currentProfile
        // A running auto selector names the server it chose and that server's own subscription: without the
        // notification (Android TV has none) nothing else tells where the traffic goes.
        val selector=tkm.vitamin.vpn.bg.autoselector.AutoSelectorClient.status.value
        val chosen=selector.selectedId.takeIf { selector.selectorId==id && it>0 } ?: -1L
        runningServerCache?.takeIf { it.first==(id to chosen) }?.let { return it.second }
        val names=runCatching {
            val dao=tkm.vitamin.vpn.database.SagerDatabase.proxyDao
            val profile=dao.getById(id) ?: return@runCatching "" to ""
            val member=if(chosen>0) dao.getById(chosen) else null
            val shown=member ?: profile
            tkm.vitamin.vpn.database.SagerDatabase.groupDao.getById(shown.groupId)?.displayName().orEmpty() to
                (if(member!=null) profile.displayName()+" → "+member.displayName() else profile.displayName())
        }.getOrNull() ?: ("" to "")
        runningServerCache=(id to chosen) to names
        return names
    }
    private fun updateLatencies() {
        val state=TestSessionClient.state.value
        latencyViews.forEach { (id, holder) ->
            val result=state.rows[id].takeUnless { state.testCurrent }
            val busy=id in TestSessionClient.queuedProfiles.value || (state.running && result != null && result.phase != tkm.vitamin.vpn.ui.test.RowPhase.DONE)
            val serviceCheck = busy && state.kind == TestSpec.KIND_SERVICE
            // An IP test marks the row with the exit address, a speed test with the measured rates.
            val ipText = if (state.kind == TestSpec.KIND_IP && result?.ok == true) {
                listOf(tkm.vitamin.vpn.ui.test.TestFormat.flag(result.country), result.ip)
                    .filter { it.isNotEmpty() }.joinToString(" ")
            } else ""
            val speedText = if (state.kind == TestSpec.KIND_SPEED && result?.ok == true) {
                listOfNotNull(
                    result.dlSpeed.takeIf { it.isNotEmpty() }?.let { "\u2193$it" },
                    result.ulSpeed.takeIf { it.isNotEmpty() }?.let { "\u2191$it" },
                ).joinToString(" ")
            } else ""
            val pingResult = result.takeUnless { state.kind == TestSpec.KIND_SERVICE }
            val latency=pingResult?.takeIf { it.ok }?.latency ?: (holder.tag as? Int ?: 0)
            // A failed test is stored as -1: the mark stays after the session that made it is gone.
            val unavailable=pingResult?.failed==true || (pingResult?.error?.isNotEmpty()==true && !ProxyEntity.isTestAborted(pingResult.error)) ||
                (pingResult==null && !busy && holder.tag as? Int == -1)
            val label=when {
                unavailable -> getString(R.string.qmobile_unavailable)
                ipText.isNotEmpty() -> ipText
                speedText.isNotEmpty() -> speedText
                latency > 0 -> "$latency ms"
                else -> ""
            }
            val marker = if (serviceCheck) "service:$label" else if (busy) "busy" else label
            val previous=holder.contentDescription?.toString()
            if(previous==marker) return@forEach
            holder.contentDescription=marker
            val maxLabelDp = if (ipText.isNotEmpty() || speedText.isNotEmpty()) 156 else 90
            val labelWidth = if (label.isEmpty()) 0 else
                (android.text.TextPaint().apply { textSize=12f*resources.displayMetrics.scaledDensity }.measureText(label)+dp(10)).toInt().coerceAtMost(dp(maxLabelDp))
            holder.layoutParams=holder.layoutParams.apply {
                width = if (serviceCheck) dp(24) + labelWidth else if (busy) dp(28) else labelWidth
            }
            holder.removeAllViews()
            if (serviceCheck) holder.addView(LinearLayout(requireContext()).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ServiceCheckIndicator(context), LinearLayout.LayoutParams(dp(24), dp(24)))
                if (labelWidth > 0) addView(text(label, 12f, ProxyEntity.latencyColor(latency)).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, 0)
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(labelWidth, -1))
            }, FrameLayout.LayoutParams(-1, -1))
            else if(busy) holder.addView(ProgressBar(requireContext()).apply {
                indeterminateTintList=android.content.res.ColorStateList.valueOf(blue)
            },FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
            else holder.addView(text(label,12f,when {
                unavailable -> muted
                ipText.isNotEmpty() || speedText.isNotEmpty() -> ProxyEntity.latencyColor(50)
                else -> ProxyEntity.latencyColor(latency)
            }).apply {
                gravity=Gravity.CENTER;setPadding(0,0,0,0);includeFontPadding=false;maxLines=1
                ellipsize=android.text.TextUtils.TruncateAt.END
                if(previous=="busy") { alpha=0f;animate().alpha(1f).setDuration(120).start() }
            },FrameLayout.LayoutParams(-1,-1))
        }
    }
    /**
     * Holding a server without dragging it opens its actions: the tests that used to hide in the swipe, its
     * settings, pinning and removal. A swipe still does the two most common ones in one move.
     */
    private fun openProfileMenu(profileId: Long, group: ProxyGroup) {
        viewLifecycleOwner.lifecycleScope.launch {
            val profile = withContext(Dispatchers.IO) { ProfileManager.getProfile(profileId) } ?: return@launch
            if (!isAdded) return@launch
            val dialog = MobileSheetDialog(requireContext())
            val body = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, dp(16), dp(24))
            }
            val handle = FrameLayout(requireContext()).apply {
                addView(View(requireContext()).apply {
                    background = GradientDrawable().apply { setColor(muted); cornerRadius = dp(2).toFloat() }
                }, FrameLayout.LayoutParams(dp(36), dp(4), Gravity.CENTER))
            }
            body.addView(handle, LinearLayout.LayoutParams(-1, dp(48)))
            body.addView(text(profile.displayName(), 18f).apply {
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(4))
            })
            fun entry(label: CharSequence, icon: Int, action: () -> Unit) {
                val row = LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56)
                    background = tile()
                    isFocusable = true
                    contentDescription = label
                    setOnClickListener { dialog.dismiss(); action() }
                    MobileFeedback.apply(this)
                }
                row.addView(ImageView(requireContext()).apply {
                    setImageResource(icon)
                    imageTintList = android.content.res.ColorStateList.valueOf(blue)
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(14) })
                row.addView(text(label.toString(), 16f).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(12), 0, dp(12), 0)
                }, LinearLayout.LayoutParams(-1, -2))
                body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            entry(getString(R.string.qmobile_ping), R.drawable.ic_mobile_test) {
                testMenu(longArrayOf(profile.id), profile.displayName(), group.id)
            }
            entry(getString(R.string.test_panel_kind_ip), R.drawable.ic_mobile_globe) {
                if (!TestSessionClient.startProfiles(TestSpec.KIND_IP, listOf(profile.id), group.id)) {
                    Toast.makeText(requireContext(), R.string.profiles_test_busy, Toast.LENGTH_SHORT).show()
                }
            }
            entry(getString(R.string.test_panel_kind_speed), R.drawable.ic_baseline_speed_24) {
                if (!TestSessionClient.startProfiles(TestSpec.KIND_SPEED, listOf(profile.id), group.id)) {
                    Toast.makeText(requireContext(), R.string.profiles_test_busy, Toast.LENGTH_SHORT).show()
                }
            }
            entry(getString(R.string.service_check), R.drawable.ic_baseline_check_circle_24) {
                startServiceCheck(listOf(profile.id), group.id)
            }
            val pinned = profile.id in pinnedProfiles()
            entry(getString(if (pinned) R.string.qmobile_unpin else R.string.qmobile_pin), R.drawable.ic_mobile_pin) {
                PinnedServers.toggle(profile.id)
                pinnedProfileIds = PinnedServers.ids()
                refresh()
            }
            entry(getString(R.string.qmobile_edit), R.drawable.ic_mobile_settings) {
                startActivity(profile.profileSettingsIntent(requireContext(), group.isSubscription))
            }
            entry(getString(R.string.qmobile_delete), R.drawable.ic_mobile_delete) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        ProfileManager.batchDeleteProfiles(listOf(profile.id), stopRunning = true)
                    }
                    if (!result.ok) {
                        Toast.makeText(requireContext(), R.string.qmobile_delete_failed, Toast.LENGTH_LONG).show()
                    } else refresh()
                }
            }
            dialog.setContentView(
                androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply {
                    isHorizontalScrollBarEnabled = false
                    clipToPadding = false
                    addView(body, FrameLayout.LayoutParams(-1, -2))
                },
            )
            dialog.show()
        }
    }

    /** The latency test of every server in a subscription (the home screen's button and the menu's entry). */
    private fun pingGroup(group: ProxyGroup) {
        viewLifecycleOwner.lifecycleScope.launch {
            // Ids alone: a subscription of tens of thousands of servers must not have its JSON read for a ping.
            val ids=withContext(Dispatchers.IO) { ProfileManager.memberIds(group.id).toLongArray() }
            testMenu(ids,group.displayName(),group.id,true)
        }
    }

    private fun startServiceCheck(ids: List<Long>, groupId: Long) {
        if (!TestSessionClient.startProfiles(TestSpec.KIND_SERVICE, ids, groupId)) {
            Toast.makeText(requireContext(), R.string.profiles_test_busy, Toast.LENGTH_SHORT).show()
        }
    }

    private fun testMenu(ids: LongArray, label: String, gid: Long, wholeGroup: Boolean=false) {
        // Before the test, never after: under another VPN the number would be that tunnel's, not this server's.
        if (warnForeignVpn(R.string.vpn_other_ping) { startTestMenu(ids, label, gid, wholeGroup) }) return
        startTestMenu(ids, label, gid, wholeGroup)
    }

    private fun startTestMenu(ids: LongArray, label: String, gid: Long, wholeGroup: Boolean) {
        TestSessionClient.start(TestSpec(TestSpec.KIND_URL, profileIds=ids,scopeLabel=label,sortGroupId=if(wholeGroup) gid else 0L),gid)
        // A repeated ping starts its spinner over at once.
        ids.forEach { latencyViews[it]?.contentDescription=null }
        updateLatencies()
    }
    private val importFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) SubscribeFlows.importFile(requireActivity(), uri)
    }
    private fun importClipboard() {
        val clip = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val value = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(requireContext())?.toString()
        if (!value.isNullOrBlank()) SubscribeFlows.importText(requireActivity(), value)
        else Toast.makeText(requireContext(), R.string.qmobile_clipboard_empty, Toast.LENGTH_SHORT).show()
    }
    private fun pinnedGroups() = DataStore.mobilePinnedGroups.split(',').mapNotNull { it.toLongOrNull() }.toSet()
    private fun pinnedProfiles() = PinnedServers.ids()
    private fun shareChoice(swipe:MobileSwipeTile,label:String,icon:Int,callback:()->Unit):View {
        val ink=foregroundColor
        return LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;isFocusable=true;contentDescription=label;background=MobilePalette.actionShape(context,Color.rgb(105,93,176))
            setOnClickListener { swipe.closeActions();callback() }
            addView(ImageView(requireContext()).apply { setImageResource(icon);imageTintList=android.content.res.ColorStateList.valueOf(ink);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },LinearLayout.LayoutParams(dp(23),dp(23)))
            addView(text(label,10f,ink).apply { setPadding(0,dp(4),0,0);maxLines=1;includeFontPadding=false;gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        }
    }
    /** The ways to pass a subscription on: its address, a QR code, or the profiles it holds. */
    private fun shareGroup(group:ProxyGroup,swipe:MobileSwipeTile) {
        fun copy(value:String) { Toast.makeText(requireContext(),if(SagerNet.trySetPrimaryClip(value)) R.string.action_export_msg else R.string.action_export_err,Toast.LENGTH_SHORT).show() }
        fun copyLinks(deep:Boolean) {
            viewLifecycleOwner.lifecycleScope.launch {
                copy(withContext(Dispatchers.IO) {
                    ProfileManager.members(group.id).map { if(deep) it.exportJsonLink() else it.exportLink() }.filter { it.isNotEmpty() }.joinToString("\n")
                })
            }
        }
        val choices=mutableListOf<View>()
        // One subscription: the links it is made of are the app's own, so they are not passed on.
        if(group.isSubscription && group.url.isNotBlank() && !SubscriptionLinks.isBuiltIn(group.url)) {
            choices+=shareChoice(swipe,"URL",R.drawable.ic_mobile_link) { copy(group.url) }
            choices+=shareChoice(swipe,getString(R.string.qmobile_qr),R.drawable.ic_mobile_qr) { tkm.vitamin.vpn.widget.QRCodeDialog(group.url,group.displayName()).show(parentFragmentManager,"group-qr") }
        }
        choices+=shareChoice(swipe,getString(R.string.qmobile_group_profiles),R.drawable.ic_mobile_copy_outline) { copyLinks(false) }
        choices+=shareChoice(swipe,"JSON",R.drawable.ic_mobile_json) { copyLinks(true) }
        swipe.showShareChoices(*choices.toTypedArray())
    }
    /** The three-dot menu of the home screen, in the order its entries are listed. */
    private fun groupMenu(group: ProxyGroup, anchor: View) {
        val dialog=MobileSheetDialog(requireContext())
        val body=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(12),dp(16),dp(24)); setBackgroundColor(backgroundColor)
        }
        val handle=FrameLayout(requireContext()).apply {
            contentDescription=getString(android.R.string.cancel);isFocusable=true;setOnClickListener { dialog.dismiss() }
            addView(View(requireContext()).apply { background=GradientDrawable().apply { setColor(muted);cornerRadius=dp(2).toFloat() } },
                FrameLayout.LayoutParams(dp(40),dp(4),Gravity.CENTER))
        }
        body.addView(handle,LinearLayout.LayoutParams(-1,dp(48)))
        body.addView(text(group.displayName(),18f).apply { setTypeface(typeface,Typeface.BOLD) })
        fun entry(label:String,icon:Int,action:()->Unit) {
            val row=LinearLayout(requireContext()).apply { gravity=Gravity.CENTER_VERTICAL; minimumHeight=dp(56);background=tile(); isFocusable=true; contentDescription=label; setOnClickListener { dialog.dismiss();action() }; MobileFeedback.apply(this) }
            row.addView(ImageView(requireContext()).apply { setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(blue) },LinearLayout.LayoutParams(dp(26),dp(26)).apply { marginStart=dp(14) })
            row.addView(text(label,17f).apply { gravity=Gravity.CENTER_VERTICAL; setTypeface(typeface,Typeface.BOLD) },LinearLayout.LayoutParams(-1,-2))
            body.addView(row,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        }
        if(group.isSubscription) entry(getString(R.string.qmobile_refresh),R.drawable.ic_mobile_refresh) { SubscriptionClient.refreshGroup(group.id,false) }
        entry(getString(R.string.qmobile_ping),R.drawable.ic_mobile_test) { pingGroup(group) }
        entry(getString(R.string.service_check), R.drawable.ic_baseline_check_circle_24) {
            viewLifecycleOwner.lifecycleScope.launch {
                val ids = withContext(Dispatchers.IO) { ProfileManager.memberIds(group.id) }
                if (ids.isEmpty()) return@launch
                ProfileTests.confirmService(requireContext(), ids.size) { startServiceCheck(ids, group.id) }
            }
        }
        entry(getString(R.string.compound_test), R.drawable.ic_baseline_layers_24) {
            viewLifecycleOwner.lifecycleScope.launch {
                val ids = withContext(Dispatchers.IO) { ProfileManager.memberIds(group.id) }
                CompoundTestDialog.start(requireContext(), ids, group.id) {
                    Toast.makeText(context ?: return@start, R.string.profiles_test_busy, Toast.LENGTH_SHORT).show()
                }
            }
        }
        entry(getString(R.string.qmobile_search),R.drawable.ic_baseline_manage_search_24) { searchGroup(group) }
        if(group.isSubscription) entry(getString(R.string.profiles_resolve_domains),R.drawable.ic_action_dns) {
            requireContext().confirmAction(getString(R.string.confirm_resolve_domains),getString(R.string.confirm_resolve_domains_message,group.displayName()),R.string.confirm_resolve) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val report=try { SubscriptionClient.groupAction(group.id,SubscriptionQueue.ACTION_RESOLVE_DOMAINS) } catch(e:Exception) { tkm.vitamin.vpn.ktx.Logs.w(e);e.readableMessage }
                    if(report.isNotBlank()) MobileAlertDialogBuilder(requireContext()).setMessage(report).setPositiveButton(android.R.string.ok,null).show()
                    refresh()
                }
            }
        }
        entry(getString(R.string.settings),R.drawable.ic_mobile_settings) { editGroup(group,true) }
        entry(getString(R.string.connection_test_clear_results),R.drawable.ic_mobile_clear_test) {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { ProfileManager.clearGroupTestResults(group.id) }
                refresh()
            }
        }
        entry(getString(R.string.clear_traffic_statistics),R.drawable.ic_mobile_clear_stats) {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    val ids=ProfileManager.memberIds(group.id).toLongArray()
                    runCatching { host().connection.service?.resetTraffic(ids) }.onFailure { tkm.vitamin.vpn.ktx.Logs.w(it) }
                    ProfileManager.resetTraffic(ids)
                }
                refresh()
            }
        }
        // The menus of the tiles that used to stand in the corners, in the order the home screen lists them.
        entry(getString(R.string.service_mode),R.drawable.ic_mobile_tun) { anchor.post { modeMenu(anchor) } }
        entry(getString(R.string.route_profile_quick_switch),R.drawable.ic_mobile_route) { anchor.post { routingMenu(anchor) } }
        entry(getString(R.string.qmobile_groups_menu),R.drawable.ic_mobile_subscriptions) { host().displayFragmentWithId(R.id.nav_group) }
        entry(getString(R.string.qmobile_updates),R.drawable.ic_mobile_update) { UpdatesSheet.show(this) }
        // No "pin" here either: one subscription, nothing to keep on top of the list.
        // No "delete" here: the app brings one subscription and the user is not meant to remove it. The swipe
        // action in the group list still deletes the groups it is meant for.
        dialog.setContentView(androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply {
            isHorizontalScrollBarEnabled=false
            clipToPadding=false
            addView(body,FrameLayout.LayoutParams(-1,-2))
        })
        val bars=view?.let { ViewCompat.getRootWindowInsets(it)?.getInsets(WindowInsetsCompat.Type.systemBars()) }
        val height=view?.height?.takeIf { it>0 } ?: resources.displayMetrics.heightPixels
        dialog.behavior.maxHeight=(height-(bars?.top ?: 0)-(bars?.bottom ?: 0)-dp(16)).coerceAtLeast(1)
        dialog.behavior.state=com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
    private val SEARCH_LIMIT = 200

    /** The group's servers matching a name or address, picked as a tap on the list picks them. */
    private fun searchGroup(group: ProxyGroup) {
        val dialog=MobileSheetDialog(requireContext())
        val body=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(16),dp(16),dp(24)); setBackgroundColor(backgroundColor) }
        body.addView(text(group.displayName(),18f).apply { setTypeface(typeface,Typeface.BOLD) })
        val field=EditText(requireContext()).apply {
            hint=getString(R.string.qmobile_search_hint); isSingleLine=true; setTextColor(foregroundColor); setHintTextColor(muted)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        body.addView(field,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        val results=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
        body.addView(results,LinearLayout.LayoutParams(-1,-2))
        var profiles=emptyList<ProxyEntity>()
        fun show() {
            val query=field.text.toString().trim()
            val found=if(query.isEmpty()) profiles else profiles.filter { it.displayName().contains(query,true) || it.outbound.displayAddress().contains(query,true) }
            results.removeAllViews()
            if(found.isEmpty()) { results.addView(text(getString(R.string.qmobile_search_nothing),15f,muted).apply { setPadding(dp(4),dp(16),dp(4),dp(8)) }); return }
            // A few hundred rows keep the sheet quick; the query narrows the rest.
            for(profile in found.take(SEARCH_LIMIT)) {
                val row=LinearLayout(requireContext()).apply {
                    orientation=LinearLayout.VERTICAL; background=tile(profile.id==DataStore.selectedProxy); isFocusable=true
                    setPadding(dp(16),dp(10),dp(16),dp(10)); minimumHeight=dp(56); gravity=Gravity.CENTER_VERTICAL; contentDescription=profile.displayName()
                    setOnClickListener {
                        dialog.dismiss()
                        DataStore.selectedProxy=profile.id
                        if(DataStore.serviceState.canStop) requireContext().sendBroadcast(Intent(Action.SWITCH_PROFILE).setPackage(requireContext().packageName).putExtra(Action.EXTRA_PROFILE_ID,profile.id))
                        refresh();updateState()
                    }
                    MobileFeedback.apply(this)
                }
                row.addView(text(profile.displayName(),15f).apply { setTypeface(typeface,Typeface.BOLD); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END; setPadding(0,0,0,0) })
                // The row pads itself: text() padding on top of it made each server twice as tall.
                row.addView(text(profile.outbound.displayAddress(),12f,muted).apply { maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END; setPadding(0,dp(2),0,0) })
                results.addView(row,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
            }
            if(found.size>SEARCH_LIMIT) results.addView(text(getString(R.string.qmobile_search_more,found.size-SEARCH_LIMIT),13f,muted).apply { setPadding(dp(4),dp(10),dp(4),0) })
        }
        field.addTextChangedListener(object: android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = show()
        })
        dialog.setContentView(androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply {
            isHorizontalScrollBarEnabled=false
            clipToPadding=false
            addView(body,FrameLayout.LayoutParams(-1,-2))
        })
        dialog.behavior.state=com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        viewLifecycleOwner.lifecycleScope.launch {
            profiles=withContext(Dispatchers.IO) { ProfileManager.members(group.id) }
            show()
            field.requestFocus()
        }
    }
    private fun editGroup(group: ProxyGroup, settings: Boolean) {
        startActivity(Intent(requireContext(), if(settings) GroupSettingsActivity::class.java else SubscriptionEditorActivity::class.java)
            .putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
            .putExtra(GroupSettingsActivity.EXTRA_SETTINGS, settings))
    }
    /**
     * The app's own WARP server (WarpProfile): a new identity in the same row, the profile editor, or the row gone -
     * and gone for this launch, since the next one builds it from the stored identity again.
     */
    private fun warpMenu(anchor: View, profile: ProxyEntity, group: ProxyGroup) {
        val popup=androidx.appcompat.widget.PopupMenu(requireContext(),anchor)
        popup.menu.add(R.string.qmobile_ping).setOnMenuItemClickListener {
            testMenu(longArrayOf(profile.id),profile.displayName(),group.id);true
        }
        popup.menu.add(R.string.warp_diagnostics).setOnMenuItemClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val report=WarpDiagnostics.report(profile.id)
                WarpDiagnostics.show(requireContext(),report)
            }
            true
        }
        popup.menu.add(R.string.warp_regenerate).setOnMenuItemClickListener {
            if (holdWhileVpnRuns()) return@setOnMenuItemClickListener true
            viewLifecycleOwner.lifecycleScope.launch {
                val done=withContext(Dispatchers.IO) { WarpProfile.regenerate(profile.groupId) }
                if(!done) snackbar(R.string.warp_identity_failed).show()
                else { snackbar(R.string.warp_regenerated).show(); refresh() }
            }
            true
        }
        // WireGuard needs UDP 2408, which a network can drop; MASQUE rides on HTTP/3 with an HTTP/2 fallback over
        // TCP, the way Usque works. The mode is the same setting the WARP hop of the routing uses.
        val mode=popup.menu.addSubMenu(R.string.warp_mode)
        for (value in SettingsRegistry.WARP_MODES) {
            mode.add(WarpClient.modeName(value)).apply {
                isCheckable=true;isChecked=DataStore.warpMode==value
                setOnMenuItemClickListener {
                    if(holdWhileVpnRuns()) return@setOnMenuItemClickListener true
                    if(DataStore.warpMode!=value) {
                        DataStore.warpMode=value
                        viewLifecycleOwner.lifecycleScope.launch {
                            // The row is built from the keys already at hand, so a mode that was used before switches
                            // over at once and with no network. Only one that was never used here is registered.
                            val identity=withContext(Dispatchers.IO) { WarpClient.isGenerated() }
                            if(!identity) snackbar(R.string.warp_identity_creating).show()
                            val done=withContext(Dispatchers.IO) {
                                if(identity) WarpProfile.create(profile.groupId)
                                else WarpProfile.regenerate(profile.groupId)
                            }
                            if(!done) snackbar(R.string.warp_identity_failed).show() else refresh()
                        }
                    }
                    true
                }
            }
        }
        popup.menu.add(R.string.edit).setOnMenuItemClickListener {
            startActivity(profile.profileSettingsIntent(requireContext(),group.isSubscription));true
        }
        popup.menu.add(R.string.delete).setOnMenuItemClickListener {
            val context=requireContext()
            context.confirmAction(
                context.resources.getQuantityString(R.plurals.confirm_remove_profiles,1,1),
                profile.displayName(),R.string.delete) {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { WarpProfile.remove() }
                    snackbar(R.string.warp_removed).show()
                    refresh()
                }
            }
            true
        }
        popup.show()
    }
    /**
     * The row standing where the WARP server would be while the list has none (deleted, or its registration never
     * finished): tapping it registers the identity and puts the row back.
     */
    private fun warpGenerateRow(group: ProxyGroup): View {
        val row=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            background=tile();minimumHeight=dp(48);isFocusable=true
            setPadding(dp(10),0,dp(10),0)
            setOnClickListener {
                if(holdWhileVpnRuns()) return@setOnClickListener
                WarpProfile.generate(viewLifecycleOwner,requireContext(),group.id) {
                    snackbar(R.string.warp_regenerated).show()
                }
                refresh()
            }
        }
        row.addView(ImageView(requireContext()).apply {
            setImageResource(R.drawable.ic_mobile_globe);imageTintList=android.content.res.ColorStateList.valueOf(muted)
            setPadding(dp(5),dp(5),dp(5),dp(5));contentDescription=null
        },LinearLayout.LayoutParams(dp(28),dp(28)).apply { marginStart=0 })
        val labels=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(5),dp(6),dp(5)) }
        labels.addView(text(getString(R.string.warp_row_generate),15f).apply {
            setTypeface(typeface,Typeface.BOLD);includeFontPadding=false;setPadding(0,0,0,dp(2))
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        })
        labels.addView(text(getString(R.string.warp_row_generate_sum),12f,muted).apply {
            includeFontPadding=false;setPadding(0,0,0,0);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        })
        row.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
        return row
    }
    private fun addMenu(anchor: View) {
        val popup = androidx.appcompat.widget.PopupMenu(requireContext(), anchor)
        popup.menu.add(getString(R.string.qmobile_clipboard)).setOnMenuItemClickListener { importClipboard(); true }
        popup.menu.add(getString(R.string.qmobile_qr)).setOnMenuItemClickListener { startActivity(Intent(requireContext(), ScannerActivity::class.java)); true }
        popup.menu.add(getString(R.string.qmobile_file)).setOnMenuItemClickListener { importFile.launch("*/*");true }
        popup.menu.add(getString(R.string.qmobile_manual)).setOnMenuItemClickListener { manualProfile();true }
        popup.menu.add(getString(R.string.qmobile_paste_json)).setOnMenuItemClickListener { importClipboard();true }
        popup.menu.add(getString(R.string.qmobile_copy_json)).setOnMenuItemClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val json=withContext(Dispatchers.IO) {
                    org.json.JSONArray().apply { SagerDatabase.proxyDao.getAll().forEach { put(org.json.JSONObject(it.outbound.exportToJson().toCompact())) } }.toString(2)
                }
                SagerNet.trySetPrimaryClip(json)
            };true
        }
        popup.show()
    }
    private fun routingMenu(anchor: View) {
        viewLifecycleOwner.lifecycleScope.launch {
            val (routes,source)=withContext(Dispatchers.IO) { RouteManager.usable() to runCatching { tkm.vitamin.vpn.route.RouteSource.of(GroupRepo.get(GroupRepo.currentId())) }.getOrNull() }
            if(!anchor.isAttachedToWindow) return@launch
            val popup=androidx.appcompat.widget.PopupMenu(requireContext(),anchor)
            val locked=source?.providerLocked==true
            // Provider routing can be switched back on directly; opening its settings remains available while active.
            source?.provider?.let { provider ->
                popup.menu.add(0, android.view.Menu.NONE, android.view.Menu.NONE, if(locked) routeChipText(source) else provider).apply { isCheckable=true;isChecked=locked }
                    .setOnMenuItemClickListener { if(locked) openProviderRouting() else useProviderRouting(provider);true }
            }
            routes.forEach { route ->
                popup.menu.add(1, android.view.Menu.NONE, android.view.Menu.NONE, route.name).apply {
                    isCheckable=true;isChecked=!locked && route.id==DataStore.currentRouteId
                    setOnMenuItemClickListener { useClientRoute(route.id,route.name,locked);true }
                }
            }
            androidx.core.view.MenuCompat.setGroupDividerEnabled(popup.menu,true)
            popup.menu.add(2, android.view.Menu.NONE, android.view.Menu.NONE, R.string.warp_enable).apply {
                isCheckable=true;isChecked=DataStore.enableWarp
                setOnMenuItemClickListener { tkm.vitamin.vpn.ui.route.RouteQuickSwitch.setWarpEnabled(this@MobileHomeFragment,!isChecked);true }
            }
            popup.menu.add(2, android.view.Menu.NONE, android.view.Menu.NONE, R.string.qmobile_enable_adblock).apply {
                isCheckable=true;isChecked=DataStore.adblockEnable
                setOnMenuItemClickListener {
                    DataStore.adblockEnable = !isChecked
                    if (DataStore.serviceState.started) SagerNet.reloadService()
                    true
                }
            }
            popup.menu.add(3, android.view.Menu.NONE, android.view.Menu.NONE, R.string.settings).setOnMenuItemClickListener {
                host().openSettingsScreen(tkm.vitamin.vpn.ui.settings.RoutingSettingsFragment::class.java.name,getString(R.string.settings_routing));true
            }
            popup.menu.add(3, android.view.Menu.NONE, android.view.Menu.NONE, R.string.xray_geo_download_title).setOnMenuItemClickListener {
                host().openSettingsScreen(tkm.vitamin.vpn.ui.settings.XrayGeoSettingsFragment::class.java.name, getString(R.string.xray_geo_download_title));true
            }
            popup.show()
        }
    }
    private fun modeMenu(anchor: View) {
        val popup=androidx.appcompat.widget.PopupMenu(requireContext(),anchor)
        listOf(Key.MODE_VPN to R.string.service_mode_vpn, Key.MODE_PROXY to R.string.service_mode_proxy).forEach { (mode,label) ->
            popup.menu.add(label).apply {
                isCheckable=true;isChecked=DataStore.serviceMode==mode
                setOnMenuItemClickListener {
                    if (DataStore.serviceMode != mode) {
                        if (DataStore.serviceState.started) SagerNet.stopService()
                        DataStore.serviceMode=mode
                    }
                    true
                }
            }
        }
        popup.show()
    }
    private fun manualProfile() {
        val sheet=MobileSheetDialog(requireContext())
        val body=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),0)
            setBackgroundColor(backgroundColor)
        }
        body.addView(View(requireContext()).apply {
            background=GradientDrawable().apply { setColor(muted);cornerRadius=dp(2).toFloat() }
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },LinearLayout.LayoutParams(dp(40),dp(4)).apply {
            gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(20)
        })
        body.addView(text(getString(R.string.qmobile_manual),20f).apply {
            setTypeface(typeface,Typeface.BOLD)
        },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
        val protocols=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;setPadding(0,0,0,dp(24))
        }
        // Nested scrolling lets the sheet consume a downward drag only at the top of the list.
        // The handle and title stay outside the scrolling content.
        body.addView(androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(requireContext())).apply {
            isFillViewport=true
            addView(protocols,ViewGroup.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,0,1f))
        val nativeTypes = listOf("openflux" to "OpenFlux", "openfluxkey" to "OpenFlux Key", "olcrtc" to "olcRTC",
            "masterdns" to "MasterDNS", "cottendns" to "CottenDNS", "soar" to "Soar", "vaydns" to "VayDNS", "dnstt" to "DNSTT", "slipstream" to "SlipStream", "s3bypass" to "S3 Bypass", "aivpn" to "AIVPN", "sstp" to "SSTP", "l2tp" to "L2TP/IPsec", "ikev2" to "IKEv2")
        // Keep the same editors and localized labels as the original manual-entry menu.
        val originalTypes = listOf(
            "autoselector" to R.string.action_auto_selector,
            "socks" to R.string.action_socks,
            "http" to R.string.action_http,
            "shadowsocks" to R.string.action_shadowsocks,
            "shadowsocksr" to R.string.action_shadowsocksr,
            "vmess" to R.string.action_vmess,
            "vless" to R.string.action_vless,
            "xrayvless" to R.string.action_vless_xray,
            "trojan" to R.string.action_trojan,
            "mieru" to R.string.action_mieru,
            "naive" to R.string.action_naive,
            "hysteria" to R.string.action_hysteria,
            "tuic" to R.string.action_tuic,
            "juicity" to R.string.action_juicity,
            "shadowtls" to R.string.action_shadowtls,
            "anytls" to R.string.action_anytls,
            "trusttunnel" to R.string.action_trusttunnel,
            "snell" to R.string.action_snell,
            "ssh" to R.string.action_ssh,
            "wireguard" to R.string.action_wireguard,
            "masque" to R.string.action_masque,
            "openvpn" to R.string.action_openvpn,
            "openconnect" to R.string.action_openconnect,
            "direct" to R.string.action_direct,
            "custom" to R.string.custom_config,
            "chain" to R.string.proxy_chain,
        ).map { (type, title) -> type to getString(title) }
        for((type, title) in nativeTypes + originalTypes) {
            protocols.addView(androidx.appcompat.widget.AppCompatButton(requireContext()).apply {
                text=title;isAllCaps=false;textSize=16f;setTypeface(typeface,Typeface.BOLD)
                setTextColor(foregroundColor);background=tile();stateListAnimator=null
                supportBackgroundTintList=null
                gravity=Gravity.CENTER_VERTICAL or Gravity.START;includeFontPadding=false
                minimumHeight=dp(48);setPadding(dp(12),dp(8),dp(12),dp(8))
                MobileFeedback.apply(this)
                setOnClickListener {
                    isEnabled=false
                    sheet.dismiss()
                    viewLifecycleOwner.lifecycleScope.launch {
                        val target=withContext(Dispatchers.IO) { SubscribeFlows.targetGroupId() }
                        startActivity(Intent(requireContext(),tkm.vitamin.vpn.ui.profile.settingsActivityFor(type))
                            .putExtra("qmobileProfileType",type).putExtra("qmobileGroupId",target))
                    }
                }
            },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(8) })
        }
        sheet.setContentView(body,ViewGroup.LayoutParams(-1,(resources.displayMetrics.heightPixels*.9f).toInt()))
        sheet.setOnShowListener {
            val panel=sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            val available=(panel?.parent as? View)?.height?.takeIf { it>0 }
                ?: resources.displayMetrics.heightPixels
            body.layoutParams=body.layoutParams.apply { height=(available*.9f).toInt() }
            sheet.behavior.apply {
                skipCollapsed=true
                state=com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            }
        }
        sheet.show()
    }

    private var cachedExitIp: String? = null
    private var cachedExitIpAt = 0L
    private var cachedExitProfileId = -1L

    /**
     * The address the traffic exits through, as the tunnel sees it: two public services answer it, and a value is kept
     * for half a minute per profile so a ping does not turn into a request storm. Runs off the main thread.
     */
    private fun lookupCurrentExitIp(): String? {
        // Nothing to look up while the tunnel is down: the answer would be the carrier's own address.
        if (!DataStore.serviceState.connected) return null
        val now = System.currentTimeMillis()
        val profileId = DataStore.currentProfile
        if (profileId == cachedExitProfileId && now - cachedExitIpAt < 30_000L && !cachedExitIp.isNullOrEmpty()) {
            return cachedExitIp
        }
        val client = tkm.vitamin.vpn.ktx.newHttpClient(viaProxy = true, timeoutSeconds = 4)
        for (url in listOf("https://ipwho.is/", "https://ipinfo.io/json")) {
            try {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val json = JsonInput.parseObject(response.body?.string().orEmpty())
                        val ip = json.string("ip").trim()
                        if (ip.isNotEmpty()) {
                            val code = json.string("country_code").ifBlank { json.string("country") }.trim().uppercase()
                            val flag = countryCodeToFlag(code)
                            val formatted = if (flag.isNotEmpty()) "$flag $ip" else ip
                            cachedExitIp = formatted
                            cachedExitIpAt = now
                            cachedExitProfileId = profileId
                            return formatted
                        }
                    }
                }
            } catch (_: Throwable) {
                // A blocked probe is not an error of the tunnel: try the next service, else show nothing.
            }
        }
        return null
    }

    /** A two-letter country code as its flag, empty when the code is not one. */
    private fun countryCodeToFlag(code: String): String {
        if (code.length != 2 || !code[0].isLetter() || !code[1].isLetter()) return ""
        val upper = code.uppercase()
        val first = Character.toChars(0x1F1E6 + (upper[0] - 'A'))
        val second = Character.toChars(0x1F1E6 + (upper[1] - 'A'))
        return String(first) + String(second)
    }
}
