package tkm.vitamin.vpn.ui

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.RemoteException
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePaddingRelative
import androidx.core.view.WindowCompat
import androidx.preference.PreferenceDataStore
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder as MobileAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import tkm.vitamin.vpn.BuildConfig
import tkm.vitamin.vpn.Key
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.activation.ActivationActivity
import tkm.vitamin.vpn.activation.ActivationManager
import tkm.vitamin.vpn.activation.TimeGuard
import tkm.vitamin.vpn.onboarding.Onboarding
import tkm.vitamin.vpn.onboarding.OnboardingPermissionsActivity
import tkm.vitamin.vpn.group.BuiltInSubscription
import tkm.vitamin.vpn.group.InlineSubscriptions
import tkm.vitamin.vpn.aidl.ISagerNetService
import tkm.vitamin.vpn.aidl.SpeedDisplayData
import tkm.vitamin.vpn.aidl.TrafficDataBatch
import tkm.vitamin.vpn.bg.BaseService
import tkm.vitamin.vpn.bg.SagerConnection
import tkm.vitamin.vpn.bg.test.TestSpec
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.SettingsRegistry
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.preference.OnPreferenceDataStoreChangeListener
import tkm.vitamin.vpn.database.backup.BackupEntry
import tkm.vitamin.vpn.databinding.LayoutMainBinding
import tkm.vitamin.vpn.ktx.alert
import tkm.vitamin.vpn.ktx.isPreview
import tkm.vitamin.vpn.ktx.onMainDispatcher
import tkm.vitamin.vpn.database.SettingsMapper
import tkm.vitamin.vpn.outbound.`import`.ProfileImport
import tkm.vitamin.vpn.ui.route.RouteImports
import tkm.vitamin.vpn.ui.settings.DnsSettingsFragment
import tkm.vitamin.vpn.ui.settings.XrayGeoSettingsFragment
import tkm.vitamin.vpn.ui.test.TestSessionClient
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.runOnDefaultDispatcher
import tkm.vitamin.vpn.ui.MessageStore
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.database.RouteManager
import tkm.vitamin.vpn.utils.PlatformNotifications
import tkm.vitamin.vpn.utils.Theme
import tkm.vitamin.vpn.utils.WifiStateAccess
import tkm.vitamin.vpn.widget.bars
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.drawerlayout.widget.DrawerLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ThemedActivity(),
    SagerConnection.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationView.OnNavigationItemSelectedListener {

    companion object {
        /** Texts to import (the QR scanner): URLs and deep links one by one, the rest as one import. */
        const val EXTRA_IMPORT_TEXTS = "importTexts"

        /** The top notice on screen now, if any, so a second one replaces it instead of stacking. */
        private const val TAG_TOP_NOTICE = "topNotice"
    }

    lateinit var binding: LayoutMainBinding
    lateinit var navigation: NavigationView
    private var currentMainFragment: ToolbarFragment? = null
    internal var modeSwitch = MobileModeSwitch()
        private set
    private var modeSwitchForeground = false

    private fun finishModeSwitch(state: BaseService.State) {
        if (!modeSwitchForeground) return
        val mode = modeSwitch.takeAfterStop(state) ?: return
        tkm.vitamin.vpn.ui.settings.ServiceModes.store(this, mode)
        tkm.vitamin.vpn.ui.test.TestSessionClient.stop()
        startFromUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingServiceMode", modeSwitch.pendingMode)
        outState.putLong("wireGuardExportProfile", wireGuardExportProfile)
    }

    private var wireGuardExportProfile = 0L
    private val wireGuardDocument = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val id = wireGuardExportProfile
        wireGuardExportProfile = 0L
        if (uri == null || id == 0L) return@registerForActivityResult
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val profile = tkm.vitamin.vpn.database.SagerDatabase.proxyDao.getById(id)
                    val config = (profile?.outbound as? tkm.vitamin.vpn.outbound.types.WireGuard)?.exportWireGuardConf()
                    checkNotNull(config)
                    checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(config) }
                }.isSuccess
            }
            snackbar(if (saved) R.string.action_export_msg else R.string.wireguard_export_failed).show()
        }
    }

    fun exportWireGuard(profileId: Long, isAmnezia: Boolean = false) {
        if (wireGuardExportProfile != 0L) return
        wireGuardExportProfile = profileId
        try {
            wireGuardDocument.launch(if (isAmnezia) "amneziawg.conf" else "wireguard.conf")
        } catch (_: ActivityNotFoundException) {
            wireGuardExportProfile = 0L
            snackbar(R.string.wireguard_export_failed).show()
        }
    }

    override fun onPause() {
        modeSwitchForeground = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The very first start belongs to the permissions screen; the key is asked for after it.
        if (Onboarding.shouldRun(this)) {
            startActivity(
                Intent(this, OnboardingPermissionsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            finish()
            return
        }
        // Without a valid key there is nothing to show: the activation screen is the whole app.
        if (!ActivationManager.isActive(this)) {
            openActivation()
            return
        }
        // While the app is on screen the key and the clock are checked at least once a minute, and exactly when the key runs out.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    val status = ActivationManager.status(this@MainActivity)
                    if (!status.isActive) {
                        openActivation()
                        break
                    }
                    TimeGuard.showDialogIfNeeded(this@MainActivity)
                    kotlinx.coroutines.delay(status.time?.millisLeft?.plus(500)?.coerceIn(1_000L, 60_000L) ?: 60_000L)
                }
            }
        }
        LauncherIcon.sync(this)
        runOnDefaultDispatcher { tkm.vitamin.vpn.utils.AppShortcuts.publish(applicationContext) }
        wireGuardExportProfile = savedInstanceState?.getLong("wireGuardExportProfile") ?: 0L
        modeSwitch = MobileModeSwitch(savedInstanceState?.getString("pendingServiceMode"))
        captchaController=MobileCaptchaController(this)
        MessageStore.setCurrentActivity(this)
        val animateInitialControls = savedInstanceState == null

        binding = LayoutMainBinding.inflate(layoutInflater)
        binding.fab.initProgress(binding.fabProgress)
        // White theme: a dark FAB with a light icon (white on white is unreadable)
        if (Theme.isWhiteTheme()) {
            binding.fab.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.color_white_theme_fab)
            )
        }
        if (themeResId !in intArrayOf(
                R.style.Theme_SagerNet_Black,
                // The White theme and its night fallback read ?itemShapeFillColor too, so the selection stays visible
                R.style.Theme_SagerNet_White,
                R.style.Theme_SagerNet_White_Night
            )
        ) {
            navigation = binding.navView
            binding.drawerLayout.removeView(binding.navViewBlack)
        } else {
            navigation = binding.navViewBlack
            binding.drawerLayout.removeView(binding.navView)
        }
        navigation.setNavigationItemSelectedListener(this)
        binding.drawerLayout.closeDrawers()
        // The home screen has its own menus: the side menu stays closed.
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        navigation.visibility = View.GONE
        supportFragmentManager.addOnBackStackChangedListener {
            currentMainFragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        }
        // NavigationView pads its header and menu itself (top/bottom); its side follows side bars and cutouts.
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val bars = insets.bars()
            val rtl = navigation.layoutDirection == View.LAYOUT_DIRECTION_RTL
            navigation.updatePaddingRelative(start = if (rtl) bars.right else bars.left)
            insets
        }
        // The drawer's surface runs under the status bar: the icons follow it while the drawer is mostly open.
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            private var overDrawer = false
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                if ((slideOffset > 0.5f) == overDrawer) return
                overDrawer = !overDrawer
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
                    if (overDrawer) !Theme.usingNightMode() else lightStatusBar
            }
        })

        FirstFrame.animate(supportFragmentManager)
        val restored = supportFragmentManager.findFragmentById(R.id.fragment_holder)
        if (savedInstanceState == null || restored is ConfigurationFragment) {
            displayFragmentWithId(homeId)
        } else {
            currentMainFragment = restored as? ToolbarFragment
        }
        onBackPressedDispatcher.addCallback {
            val settings = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? SettingsFragment
            if (settings != null && settings.childFragmentManager.backStackEntryCount > 0) {
                settings.childFragmentManager.popBackStack()
            } else if(supportFragmentManager.backStackEntryCount>0) {
                supportFragmentManager.popBackStack()
            } else if (binding.drawerLayout.isDrawerOpen(androidx.core.view.GravityCompat.START)) {
                binding.drawerLayout.closeDrawers()
            } else if (isHome(supportFragmentManager.findFragmentById(R.id.fragment_holder))) {
                moveTaskToBack(true)
            } else {
                displayFragmentWithId(homeId)
            }
        }

        binding.fab.setOnClickListener { toggleService() }
        binding.stats.setOnClickListener { if (DataStore.serviceState.connected) binding.stats.testConnection() }
        binding.stats.setOnLongClickListener {
            showStatsMenu()
            true
        }

        setContentView(binding.root)
        currentMainFragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
                ?: currentMainFragment
        if (!animateInitialControls) {
            syncMainControls(showWhenConnected = false, animate = false)
        }
        changeState(
            BaseService.State.Idle,
            animate = false,
            animateControls = animateInitialControls,
        )
        connection.connect(this, this)
        OpenConnectAuthDialog(this).start()
        DataStore.configurationStore.registerChangeListener(this)

        if (savedInstanceState == null) intent?.let(::handleImportIntent)
        SubscriptionReportDialog.observe(this)
        SubscriptionStartup.run(this)
        // Start WARP registration independently from subscription loading: either network request may fail or be slow.
        // The WARP row is created in whichever group is current when registration finishes.
        if (savedInstanceState == null) tkm.vitamin.vpn.ui.warp.WarpProfile.ensure(this, this)
        // A fresh start downloads the built-in subscription.
        if (savedInstanceState == null) lifecycleScope.launch { BuiltInSubscription.start() }

        refreshNavMenu(DataStore.apiDashboardEnabled)

        if (savedInstanceState == null) {
            firstStart.start()
            if (intent?.getBooleanExtra(PlatformNotifications.EXTRA_WIFI_PERMISSION, false) == true) wifiFlow.run()
        }

        if (isPreview && DataStore.previewHintDismissedVersion != BuildConfig.VERSION_NAME) {
            MobileAlertDialogBuilder(this)
                .setTitle(BuildConfig.VERSION_NAME)
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.preview_hint_dont_show_again) { _, _ ->
                    DataStore.previewHintDismissedVersion = BuildConfig.VERSION_NAME
                }
                .show()
        }

        // Once per launch: when the provider's document names a newer build, the prompt, with a way to postpone it.
        UpdatesSheet.offerOnLaunch(this)
    }

    override fun onResume() {
        super.onResume()
        if (!ActivationManager.isActive(this)) {
            openActivation()
            return
        }
        TimeGuard.showDialogIfNeeded(this)
        modeSwitchForeground = true
        finishModeSwitch(DataStore.serviceState)
        MessageStore.setCurrentActivity(this)
        DataStore.serviceError.takeIf { it.isNotEmpty() }?.let(::showServiceError)

        if (DataStore.hideFromRecentApps) {
            applyHideFromRecentApps(DataStore.hideFromRecentApps)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        val restoredFragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (restoredFragment != null && restoredFragment !== currentMainFragment) {
            currentMainFragment = restoredFragment
            syncMainControls(
                fragment = restoredFragment,
                showWhenConnected = DataStore.serviceState == BaseService.State.Connected,
                animate = false,
            )
        }
    }

    fun applyHideFromRecentApps(hide: Boolean) {
        try {
            val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val tasks = activityManager.appTasks
            if (tasks.isNotEmpty()) {
                val task = tasks[0]
                task.setExcludeFromRecents(hide)
            }
        } catch (e: Exception) {
            Logs.w("Failed to set excludeFromRecents: ${e.message}")
        }
    }

    /** The dashboard item follows the sing-box API (core_box_api_port), which serves the dashboard. */
    fun refreshNavMenu(dashboard: Boolean) {
        if (::navigation.isInitialized) {
            navigation.menu.findItem(R.id.nav_traffic)?.isVisible = dashboard
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        if (intent.getBooleanExtra(PlatformNotifications.EXTRA_WIFI_PERMISSION, false)) {
            wifiFlow.run()
            return
        }

        handleImportIntent(intent)
    }

    /** VIEW links and files, SEND streams and texts, and the texts of the QR scanner ([EXTRA_IMPORT_TEXTS]). */
    private fun handleImportIntent(intent: Intent) {
        intent.getStringArrayListExtra(EXTRA_IMPORT_TEXTS)?.let {
            SubscribeFlows.importTexts(this, it)
            return
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> openLink(intent.data ?: return)
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (stream != null) {
                    openFile(stream)
                } else {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.let { SubscribeFlows.importText(this, it) }
                }
            }
        }
    }

    /**
     * Files go to the backup restore or the text import; subscription links show the Groups screen and ask; route and
     * other rawline:// commands follow the desktop's deep links; profile links are confirmed before the import.
     */
    private fun openLink(uri: Uri) {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "content" || scheme == "file") return openFile(uri)
        val link = uri.toString()
        if (SubscribeFlows.subscribeLink(link) != null) displayFragmentWithId(homeId)
        if (InlineSubscriptions.isLink(link) || scheme == "happ" || scheme == "incy" || scheme == "http" || scheme == "https" || scheme == "clash" || (scheme == "rawline" || scheme == "throne") && !uri.host.equals("add", ignoreCase = true)) {
            SubscribeFlows.importText(this, link)
        } else {
            runOnDefaultDispatcher { importProfile(uri) }
        }
    }

    private fun openFile(uri: Uri) {
        // Sniffing the backup magic may read a cloud file over the network.
        runOnDefaultDispatcher {
            if (!BackupEntry.open(this@MainActivity, uri)) SubscribeFlows.importUri(this@MainActivity, uri)
        }
    }

    /** rawline://route and rawline://remoteroute links (deep link, QR code, clipboard); the Routes screen shows the result. */
    fun importRouteLink(text: String) {
        RouteImports.importLink(this, text) { displayFragmentWithId(R.id.nav_route) }
    }

    /** Opens one settings sub-screen, e.g. Settings вЂє Routing, with the settings root below it. */
    fun openSettingsScreen(fragmentClass: String, title: CharSequence) {
        val settings = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? SettingsFragment
        if (settings != null) settings.openScreen(fragmentClass, title)
        else displayFragment(SettingsFragment.forScreen(fragmentClass, title))
        navigation.menu.findItem(R.id.nav_settings).isChecked = true
    }

    fun urlTest(): Int {
        if (!DataStore.serviceState.connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    /** A profile link opened from outside: confirmed, then imported into the current group. */
    suspend fun importProfile(uri: Uri) {
        val link = uri.toString()
        val result = try {
            ProfileImport.parse(link, SettingsMapper.xrayVlessPreference(), SettingsMapper.buildContext(), DataStore.subSplitBalancers)
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }
        for (message in result.messages) Logs.w(message)
        val profile = result.outbounds.firstOrNull()
        if (profile == null) {
            val report = result.report()
            onMainDispatcher {
                if (report.hasProblems()) {
                    SubscriptionReportDialog.show(this@MainActivity, getString(R.string.validation_import_title), report.text())
                } else {
                    alert(getString(R.string.no_proxies_found)).show()
                }
            }
            return
        }

        onMainDispatcher {
            MobileAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(R.string.yes) { _, _ ->
                    displayFragmentWithId(homeId)
                    SubscribeFlows.importText(this@MainActivity, link)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        if (item.isChecked) binding.drawerLayout.closeDrawers() else {
            return displayFragmentWithId(item.itemId)
        }
        return true
    }


    val homeId get() = R.id.nav_mobile_home
    private fun isHome(fragment: Any?) = fragment is MobileHomeFragment

    @SuppressLint("CommitTransaction")
    fun displayFragment(fragment: ToolbarFragment) {
        if (fragment is MobileHomeFragment) {
            supportFragmentManager.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
            val home = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? MobileHomeFragment
            if (home != null && !home.isHidden) {
                // Replacing the same screen animates two copies of the live connection controls at once.
                currentMainFragment = home
                binding.drawerLayout.closeDrawers()
                syncMainControls(home, showWhenConnected = false, animate = false)
                home.refresh()
                return
            }
        }
        currentMainFragment = fragment
        val transaction=supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(R.anim.settings_enter, R.anim.settings_exit, R.anim.settings_pop_enter, R.anim.settings_pop_exit)
        val previous = supportFragmentManager.findFragmentById(R.id.fragment_holder)
        if (previous is MobileHomeFragment && fragment !is MobileHomeFragment) {
            transaction.hide(previous)
                .setMaxLifecycle(previous, androidx.lifecycle.Lifecycle.State.STARTED)
                .add(R.id.fragment_holder, fragment)
        } else {
            transaction.replace(R.id.fragment_holder, fragment)
        }
        if(fragment !is MobileHomeFragment && supportFragmentManager.findFragmentById(R.id.fragment_holder)!=null) transaction.addToBackStack(null)
        transaction.commitAllowingStateLoss()
        binding.drawerLayout.closeDrawers()
        syncMainControls(fragment, showWhenConnected = false, animate = true)
    }

    private fun syncMainControls(
        fragment: Any? = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder),
        showWhenConnected: Boolean,
        animate: Boolean,
    ) {
        val showControls = fragment is ConfigurationFragment
        // Hidden legacy controls must not intercept taps on the dashboard's bottom rows.
        binding.stats.visibility = if (showControls) View.VISIBLE else View.INVISIBLE
        binding.stats.useExternalScrollDriver = fragment is ConfigurationFragment
        binding.stats.syncMainControls(
            showControls,
            DataStore.serviceState,
            showWhenConnected,
            animate,
        )
        binding.fab.animate().cancel()
        if (showControls) {
            binding.fab.show()
            // a start error shown on another screen sits at the bottom, where the FAB now comes back
            errorBar?.takeIf { it.isShown && it.anchorView == null }?.anchorAboveFab()
        } else {
            binding.fab.hideProgress()
            binding.fabProgress.hide()
            binding.fabProgress.visibility = View.INVISIBLE
            if (animate && binding.fab.isLaidOut) {
                binding.fab.hide()
            } else {
                binding.fab.visibility = View.INVISIBLE
            }
        }
    }

    private fun refreshConfigurationProfileState() {
        val fragment = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)
        (fragment as? ConfigurationFragment)?.refreshProfileState()
    }

    fun driveBottomBar(scrollDy: Int) {
        binding.stats.onListScrolled(scrollDy)
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        when (id) {
            R.id.nav_mobile_home, R.id.nav_configuration -> displayFragment(MobileHomeFragment())

            R.id.nav_group -> displayFragment(GroupFragment())
            R.id.nav_route -> displayFragment(RouteFragment())
            R.id.nav_settings -> displayFragment(SettingsFragment())
            R.id.nav_traffic -> displayFragment(DashboardFragment())
            R.id.nav_tools -> displayFragment(ToolsFragment())
            R.id.nav_logcat -> displayFragment(LogcatFragment())
            R.id.nav_live_graphs -> displayFragment(LiveGraphsFragment())
            R.id.nav_about -> displayFragment(AboutFragment())

            else -> return false
        }
        navigation.menu.findItem(id)?.isChecked = true
        return true
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
        animateControls: Boolean = animate,
    ) {
        DataStore.serviceState = state
        refreshConfigurationProfileState()
        when (val fragment = currentMainFragment ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)) {
            is MobileHomeFragment -> fragment.updateState()
            is RouteFragment -> fragment.onServiceStateChanged()
            is DashboardFragment -> fragment.onServiceStateChanged()
            is CurrentConnectionsFragment -> fragment.onServiceStateChanged()
        }

        binding.fab.changeState(state, DataStore.serviceState, animate)
        binding.stats.changeState(state)
        syncMainControls(
            showWhenConnected = state == BaseService.State.Connected,
            animate = animateControls,
        )
        finishModeSwitch(state)
        if (state == BaseService.State.Connecting) errorBar?.dismiss()
        if (msg == null) return
        if (msg == DataStore.serviceError) showServiceError(msg) else snackbar(getString(R.string.vpn_error, msg)).show()
    }

    private var errorBar: Snackbar? = null
    private var errorShown = ""

    /** Show a failed start briefly, with a direct action for known configuration errors. */
    private fun showServiceError(message: String) {
        if (errorBar?.isShownOrQueued == true && errorShown == message) return
        errorShown = message
        val warpTransportError = message.contains(tkm.vitamin.vpn.outbound.config.WarpHop.TCP_ONLY_ERROR)
        val bar = snackbar(if (warpTransportError) getString(R.string.warp_tcp_only_error) else message).setDuration(Snackbar.LENGTH_LONG)
        if (warpTransportError) {
            bar.setAction(R.string.warp_settings) {
                openSettingsScreen(tkm.vitamin.vpn.ui.settings.WarpSettingsFragment::class.java.name, getString(R.string.warp_settings))
            }
        } else if (DataStore.serviceErrorDns) {
            bar.setAction(R.string.settings_dns) {
                openSettingsScreen(DnsSettingsFragment::class.java.name, getString(R.string.settings_dns))
            }
        } else if (DataStore.serviceErrorGeo) {
            bar.setAction(R.string.xray_geo_assets_action) {
                openSettingsScreen(XrayGeoSettingsFragment::class.java.name, getString(R.string.xray_geo_assets))
            }
        } else if (DataStore.serviceErrorRuleSets) {
            bar.setAction(R.string.rule_set_deferred_action) { confirmStartWithoutRuleSets() }
        } else if (DataStore.settingsLogsUnlocked) {
            // The logs are for the owner of the phone until the secret password says otherwise.
            bar.setAction(R.string.menu_log) { displayFragmentWithId(R.id.nav_logcat) }
        }
        errorBar = bar.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                if (event == DISMISS_EVENT_SWIPE || event == DISMISS_EVENT_ACTION || event == DISMISS_EVENT_TIMEOUT) {
                    DataStore.serviceError = ""
                    DataStore.serviceErrorDns = false
                    DataStore.serviceErrorGeo = false
                    DataStore.serviceErrorRuleSets = false
                }
            }
        }).also { it.show() }
    }

    /** The next start, within a few minutes, goes without the rule-sets it could not download (DeferredRuleSets). */
    private fun confirmStartWithoutRuleSets() {
        MobileAlertDialogBuilder(this)
            .setTitle(R.string.rule_set_deferred_title)
            .setMessage(R.string.rule_set_deferred_message)
            .setPositiveButton(R.string.connect) { _, _ ->
                if (DataStore.serviceState.canStop) return@setPositiveButton
                DataStore.startWithoutRuleSets = System.currentTimeMillis()
                startFromUi()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Shows group [id] when the profiles screen is open; otherwise it opens there next, being the current group. */
    fun showGroup(id: Long) {
        (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ConfigurationFragment)?.showGroup(id)
    }

    /** The stats bar's long-press menu: the live graphs, and a speed test of the running connection. */
    private fun showStatsMenu() {
        val popup = PopupMenu(this, binding.stats)
        popup.menuInflater.inflate(R.menu.stats_bar_menu, popup.menu)
        popup.menu.findItem(R.id.action_test_speed_current).isEnabled = DataStore.serviceState.connected
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_live_graphs -> displayFragmentWithId(R.id.nav_live_graphs)
                R.id.action_test_speed_current -> {
                    if (!TestSessionClient.startCurrent(TestSpec.KIND_SPEED)) {
                        snackbar(R.string.profiles_test_busy).show()
                    }
                }
            }
            true
        }
        popup.show()
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            if (binding.fab.visibility == View.VISIBLE) anchorAboveFab()
        }
    }

    // Visibility, not isShown: the saved start error is shown from the first onResume, before the window is attached.
    // The layout listener places the bar once the FAB has been laid out.
    private fun Snackbar.anchorAboveFab() {
        anchorView = binding.fab
        isAnchorViewLayoutListenerEnabled = true
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg, true)
    }

    val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    override fun onServiceConnected(service: ISagerNetService) = changeState(
        try {
            BaseService.State.values()[service.state]
        } catch (_: RemoteException) {
            BaseService.State.Idle
        }
    )

    override fun onServiceDisconnected() = changeState(BaseService.State.Idle)
    override fun onBinderDied() {
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    private val firstStart = FirstStartPrompts(this)
    private val wifiFlow = WifiPermissionFlow(this)

    fun toggleService() {
        if (DataStore.serviceState == BaseService.State.Stopping || modeSwitch.pendingMode != null) return
        if (!canConnect()) return
        if (DataStore.serviceState.canStop) {
            SagerNet.stopService()
            return
        }
        lifecycleScope.launch {
            // The first launch dials while the subscription is still being fetched: there is no server to dial yet,
            // and a failed dial looks like a broken VPN. Say so and leave the list to fill.
            // A group with no profiles at all, and nothing selected from before: there is nothing to dial.
            val servers = if (DataStore.selectedProxy != -1L) -1L
                else withContext(Dispatchers.IO) { serversInCurrentGroup() }
            if (servers == 0L) {
                MobileAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.connect_no_servers_title)
                    .setMessage(R.string.connect_no_servers_sum)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            // A fresh install connects for the first time with the traffic balancer chosen: that start tests every
            // server before it dials and can take half a minute. Say so once, up front, or it reads as a dead VPN.
            if (!DataStore.firstConnectNoticeShown) {
                val scanning = withContext(Dispatchers.IO) { scansBeforeDial() }
                if (scanning) {
                    DataStore.firstConnectNoticeShown = true
                    showTopNotice(R.string.first_connect_title, R.string.first_connect_summary)
                }
            }
            tkm.vitamin.vpn.ui.test.TestSessionClient.stop()
            startFromUi()
        }
    }

    /**
     * A notice that drops in from the top of the screen and leaves on its own, the way a notification does: for
     * something the user should read while the VPN is already doing its work. Never a dialog — nothing here waits on
     * an answer, and a dialog in front of the connect button reads as "the VPN is stuck".
     */
    fun showTopNotice(@StringRes title: Int, @StringRes text: Int, holdMs: Long = 12_000L) {
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        root.findViewWithTag<View>(TAG_TOP_NOTICE)?.let { root.removeView(it) }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        column.addView(TextView(this).apply {
            setText(title)
            setTextColor(MobilePalette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        column.addView(TextView(this).apply {
            setText(text)
            setTextColor(MobilePalette.muted)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(3), 0, 0)
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = TAG_TOP_NOTICE
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(MobilePalette.solid)
            }
            clipToOutline = true
            elevation = dp(16).toFloat()
        }
        // The amber edge is what makes it read as a notice rather than a card that happens to be at the top.
        card.addView(
            View(this).apply { setBackgroundColor(0xFFFFB020.toInt()) },
            LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT),
        )
        card.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP
            marginStart = dp(10)
            marginEnd = dp(10)
            topMargin = dp(8)
        }
        root.addView(card, params)
        ViewCompat.setOnApplyWindowInsetsListener(card) { view, insets ->
            // Under the status bar, whatever its height on this device.
            (view.layoutParams as? FrameLayout.LayoutParams)?.topMargin =
                insets.getInsets(WindowInsetsCompat.Type.systemBars()).top + dp(8)
            view.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(card)

        var gone = false
        fun hide() {
            if (gone) return
            gone = true
            card.animate().translationY(-(card.height + dp(24)).toFloat()).alpha(0f).setDuration(220)
                .withEndAction { (card.parent as? ViewGroup)?.removeView(card) }
                .start()
        }
        card.setOnClickListener { hide() }
        card.translationY = -dp(140).toFloat()
        card.alpha = 0f
        card.animate().translationY(0f).alpha(1f).setDuration(320)
            .setInterpolator(OvershootInterpolator(1.1f)).start()
        card.postDelayed({ hide() }, holdMs)
    }

    /** The profiles of the group on screen; a group with none has nothing to connect to. -1 when it cannot be read. */
    private fun serversInCurrentGroup(): Long = runCatching {
        tkm.vitamin.vpn.database.SagerDatabase.proxyDao.countByGroup(
            tkm.vitamin.vpn.database.GroupRepo.currentId()
        )
    }.getOrDefault(-1L)

    /** Whether the start about to happen scans the whole group first: that is what an auto selector does. */
    private fun scansBeforeDial(): Boolean = runCatching {
        val id = DataStore.selectedProxy.takeIf { it != -1L } ?: DataStore.currentProfile
        // Nothing chosen yet: a fresh group opens on the auto selector the subscription brings, and that is what the
        // first connect runs.
        if (id == -1L) true else ProfileManager.getProfile(id)?.type == "autoselector"
    }.getOrDefault(false)

    /** A start needs a valid key and a clock the app can trust. */
    private fun canConnect(): Boolean {
        if (!ActivationManager.isActive(this)) {
            openActivation()
            return false
        }
        return !TimeGuard.showDialogIfNeeded(this)
    }

    private fun openActivation() {
        startActivity(
            Intent(this, ActivationActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    /** Wi-Fi rules of the routing profile the selected profile starts with ask for location access once before a start from here. */
    private fun startFromUi() {
        if (DataStore.wifiPermissionAsked || WifiStateAccess.status(this) == WifiStateAccess.Status.OK) {
            return launchConnect()
        }
        lifecycleScope.launch {
            val usesWifi = withContext(Dispatchers.IO) {
                runCatching {
                    val groupId = ProfileManager.getProfile(DataStore.selectedProxy)?.groupId ?: -1L
                    RouteManager.routeFor(groupId).rules.any { rule ->
                        !rule.disabled && (rule.wifi_ssid.any { it.isNotBlank() } || rule.wifi_bssid.any { it.isNotBlank() })
                    }
                }.getOrDefault(false)
            }
            if (usesWifi) {
                DataStore.wifiPermissionAsked = true
                wifiFlow.run { launchConnect() }
            } else {
                launchConnect()
            }
        }
    }

    private fun launchConnect() {
        try {
            connect.launch(null)
        } catch (_: ActivityNotFoundException) {
            VpnRequestActivity.showConsentUnavailable(this)
        } catch (_: SecurityException) {
            VpnRequestActivity.showConsentUnavailable(this)
        }
    }

    // may NOT called when app is in background
    // ONLY do UI update here, write DB in bg process
    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        (currentMainFragment as? MobileHomeFragment)?.updateSpeed(stats.rxRateProxy+stats.rxRateDirect,stats.txRateProxy+stats.txRateDirect)
        binding.stats.updateSpeed(stats.txRateProxy, stats.rxRateProxy)
    }

    override suspend fun cbTrafficUpdate(data: TrafficDataBatch) {
        ProfileManager.postUpdate(data.items)
    }

    override fun cbSelectorUpdate(id: Long) {
        val old = DataStore.selectedProxy
        DataStore.selectedProxy = id
        DataStore.currentProfile = id
        refreshConfigurationProfileState()
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(old, true)
            ProfileManager.postUpdate(id, true)
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        when (key) {
            Key.SERVICE_MODE -> onBinderDied()
            // The JSON editors of custom_inbound and dns_object write here from their own activity.
            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL,
            SettingsRegistry.CUSTOM_INBOUND.key, SettingsRegistry.DNS_OBJECT.key, SettingsRegistry.DNS_RULES.key -> {
                if (DataStore.serviceState.canStop) {
                    snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                        SagerNet.reloadService()
                    }.show()
                }
            }
        }
    }

    override fun onStart() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
    }

    override fun onStop() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    private var captchaController: MobileCaptchaController?=null

    override fun onDestroy() {
        // Back, or the task closed: this launch is over, and the next one asks about updates again. Going to the
        // background is not an end — coming back raises no prompt, exactly as «Пропустить» promised.
        if (isFinishing) UpdatesSheet.endLaunch()
        captchaController?.close();captchaController=null
        super.onDestroy()
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> if (!binding.drawerLayout.isOpen && focusMainControls()) return true

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (SagerNet.isTv) {
                toggleService()
                return true
            }
        }

        if (super.onKeyDown(keyCode, event)) return true
        if (binding.drawerLayout.isOpen) return false

        val fragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

    /** Where focus would move inside the current screen, when that view is on screen (other tabs' pages are not). */
    private fun screenFocusTarget(direction: Int): View? {
        val focused = currentFocus ?: return null
        val root = supportFragmentManager.findFragmentById(R.id.fragment_holder)?.view as? ViewGroup ?: return null
        if (!focused.isInside(root)) return null
        return FocusFinder.getInstance().findNextFocus(root, focused, direction)
            ?.takeIf { it.getGlobalVisibleRect(Rect()) }
    }

    /** D-pad down past the end of the screen's content reaches the FAB, then the stats bar (they float over it). */
    private fun focusMainControls(): Boolean {
        val focused = currentFocus ?: return false
        val root = supportFragmentManager.findFragmentById(R.id.fragment_holder)?.view ?: return false
        if (!focused.isInside(root)) return false
        var parent = focused.parent
        while (parent is View && parent !== root) {
            if (parent.canScrollVertically(1)) return false
            parent = parent.parent
        }
        // Other tabs' pages beside the pager are focusable too: go to what is visible below, if anything.
        screenFocusTarget(View.FOCUS_DOWN)?.let { return it.requestFocus() }
        return when {
            binding.fab.isShown && binding.fab.isFocusable -> binding.fab.requestFocus()
            binding.stats.isShown && binding.stats.isFocusable -> binding.stats.requestFocus()
            else -> false
        }
    }

    private fun View.isInside(root: View): Boolean {
        var view: View? = this
        while (view != null) {
            if (view === root) return true
            view = view.parent as? View
        }
        return false
    }

}
