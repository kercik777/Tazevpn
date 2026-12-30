package tkm.vitamin.vpn.ui

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ui.settings.SettingsScreenFragment
import tkm.vitamin.vpn.utils.Theme
import tkm.vitamin.vpn.widget.applyListInsets
import kotlin.math.roundToInt

/** Hosts the settings root and its sub-screens; back and the toolbar arrow return to the previous screen. */
class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = back()
    }

    /** A sub-screen opened straight from a home tile goes back to the home screen, not to the settings root. */
    private fun back() {
        if (arguments?.getString(ARG_SCREEN) != null && childFragmentManager.backStackEntryCount == 1) {
            val main = activity as? MainActivity ?: return
            // The home screen is still alive under this one: popping reveals it without building a new one (no flash).
            if (parentFragmentManager.backStackEntryCount > 0) {
                parentFragmentManager.popBackStack()
                main.navigation.menu.findItem(main.homeId)?.isChecked = true
            } else main.displayFragmentWithId(main.homeId)
        } else childFragmentManager.popBackStack()
    }

    private val backStackListener = FragmentManager.OnBackStackChangedListener { syncToolbar() }

    /** Every settings screen's list scrolls under the navigation bar and clears side bars. */
    private val listInsets = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
            val dialog=(f as? androidx.fragment.app.DialogFragment)?.dialog as? androidx.appcompat.app.AlertDialog ?: return
            for(id in listOf(-1,-2,-3)) dialog.getButton(id)?.setTextColor(MobilePalette.accent(requireContext()))
        }
        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
            (f as? PreferenceFragmentCompat)?.listView?.applyListInsets()
        }
    }

    // The hidden way to the Logs entry: five seconds on the title of this screen, off every control there is.
    private val secretHandler = Handler(Looper.getMainLooper())
    private var secretRunnable: Runnable? = null
    private var secretTitle: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.registerFragmentLifecycleCallbacks(listInsets, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.appbar)?.setBackgroundColor(MobilePalette.toolbar)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        childFragmentManager.addOnBackStackChangedListener(backStackListener)

        // A recreated activity (theme switch) restores the open sub-screen and its back stack.
        if (childFragmentManager.findFragmentById(R.id.settings) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings, SettingsPreferenceFragment())
                .commitNowAllowingStateLoss()
            arguments?.getString(ARG_SCREEN)?.let { name ->
                openScreen(name, arguments?.getCharSequence(ARG_SCREEN_TITLE), Bundle())
            }
        }
        // The screens these settings open come in together with them, as one.
        FirstFrame.animate(childFragmentManager)
        syncToolbar()
    }

    override fun onDestroyView() {
        childFragmentManager.removeOnBackStackChangedListener(backStackListener)
        cancelSecret()
        super.onDestroyView()
    }

    override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
        val name = pref.fragment ?: return false
        openScreen(name, pref.title, pref.extras)
        return true
    }

    internal fun openScreen(name: String, title: CharSequence?, extras: Bundle = Bundle()) {
        if (childFragmentManager.isStateSaved) return
        val fragment = childFragmentManager.fragmentFactory.instantiate(requireContext().classLoader, name)
        fragment.arguments = Bundle(extras).apply {
            putCharSequence(SettingsScreenFragment.ARG_TITLE, title)
        }
        childFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                R.anim.settings_enter,
                R.anim.settings_exit,
                R.anim.settings_pop_enter,
                R.anim.settings_pop_exit)
            .replace(R.id.settings, fragment)
            .addToBackStack(null)
            .commit()
    }

    companion object {
        /** How long the title has to be held: long enough that no one opens the dialog by accident. */
        private const val SECRET_HOLD_MS = 5_000L
        private const val ARG_SCREEN = "screen"
        private const val ARG_SCREEN_TITLE = "screenTitle"

        /** The settings with the sub-screen [fragmentClass] open on top of the root. */
        fun forScreen(fragmentClass: String, title: CharSequence) = SettingsFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_SCREEN, fragmentClass)
                putCharSequence(ARG_SCREEN_TITLE, title)
            }
        }
    }

    private fun syncToolbar() {
        val toolbar = toolbar ?: return
        toolbar.setBackgroundColor(MobilePalette.toolbar)
        toolbar.setTitleTextColor(MobilePalette.text)
        toolbar.navigationIcon?.setTint(MobilePalette.text)
        val nested = childFragmentManager.backStackEntryCount > 0
        backCallback.isEnabled = nested
        val current = childFragmentManager.findFragmentById(R.id.settings)
        val screenTitle = current?.arguments?.getCharSequence(SettingsScreenFragment.ARG_TITLE)
        toolbar.title = when {
            !nested -> getString(R.string.settings)
            !screenTitle.isNullOrBlank() -> screenTitle
            else -> (current as? PreferenceFragmentCompat)?.preferenceScreen?.title ?: getString(R.string.settings)
        }
        if (nested) {
            toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationContentDescription(R.string.navigation_back)
            toolbar.setNavigationOnClickListener { back() }
        } else {
            toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationContentDescription(R.string.navigation_back)
            toolbar.setNavigationOnClickListener {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            }
        }
        toolbar.navigationIcon?.setTint(MobilePalette.text)
        // White theme: the toolbar is white, so the navigation icon turns dark
        if (MobilePalette.light) {
            toolbar.navigationIcon?.setTint(ContextCompat.getColor(requireContext(), R.color.black))
        }
        toolbar.post {
            for (i in 0 until toolbar.childCount) {
                val tv = toolbar.getChildAt(i) as? android.widget.TextView ?: continue
                tv.maxLines = 1
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    tv, 13, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
                )
            }
        }
        // Only the root screen's own title carries the hidden gesture.
        if (!nested) installSecretGesture(toolbar) else cancelSecret()
    }

    /**
     * Five seconds on the title of the settings root. Nothing on the screen says so, and the dialog it opens asks for
     * the phone's charge in percent - a number no one thinks of as a password.
     */
    private fun installSecretGesture(toolbar: Toolbar) {
        // The title itself, or the bar when the layout has not drawn the title's own view yet: the same screen either
        // way, and neither has an action of its own to lose.
        val title = titleView(toolbar) ?: toolbar
        if (secretTitle === title) return
        cancelSecret()
        secretTitle = title
        title.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                // Only the timer goes: the title keeps the listener, so the next press works as well as this one.
                MotionEvent.ACTION_DOWN -> {
                    cancelSecretTimer()
                    val runnable = Runnable {
                        secretRunnable = null
                        openSecretDialog()
                    }
                    secretRunnable = runnable
                    secretHandler.postDelayed(runnable, SECRET_HOLD_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelSecretTimer()
            }
            // The title has no action of its own, and the release only comes back to the view that took the press.
            true
        }
    }

    private fun cancelSecret() {
        cancelSecretTimer()
        secretTitle?.setOnTouchListener(null)
        secretTitle = null
    }

    private fun cancelSecretTimer() {
        secretRunnable?.let(secretHandler::removeCallbacks)
        secretRunnable = null
    }

    /** The text view the toolbar draws its title with, or null while the title is not on screen yet. */
    private fun titleView(toolbar: Toolbar): View? {
        val wanted = toolbar.title?.toString().orEmpty()
        if (wanted.isEmpty()) return null
        for (index in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(index) as? TextView ?: continue
            if (child.text?.toString() == wanted) return child
        }
        return null
    }

    private fun openSecretDialog(wrong: Boolean = false) {
        val activity = activity ?: return
        // Once shown, the entry stays: there is nothing to ask a password for.
        if (DataStore.settingsLogsUnlocked) return
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            hint = getString(R.string.settings_secret_hint)
        }
        val dialog = MobileAlertDialogBuilder(activity)
            .setTitle(R.string.settings_secret_title)
            .setMessage(if (wrong) R.string.settings_secret_wrong else R.string.settings_secret_message)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().filter { it.isDigit() }.toIntOrNull()
                // The charge is read here and nowhere else: nothing is checked while the dialog opens, only when its
                // button is pressed.
                val charge = batteryPercent()
                // The number has to be the charge itself: one point off is a wrong password.
                if (value == null || charge < 0 || value != charge) {
                    dialog.dismiss()
                    openSecretDialog(wrong = true)
                } else {
                    dialog.dismiss()
                    DataStore.settingsLogsUnlocked = true
                    (childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment)
                        ?.showLogsEntry()
                }
            }
            input.requestFocus()
            // The keyboard comes up with the field: the dialog is one number wide.
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    /** The phone's charge in percent right now, -1 when the system does not say. */
    private fun batteryPercent(): Int {
        val context = context ?: return -1
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return -1
        return (level * 100.0 / scale).roundToInt()
    }

}
