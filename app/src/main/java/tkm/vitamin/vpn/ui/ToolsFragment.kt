package tkm.vitamin.vpn.ui

import android.os.Bundle
import android.view.View
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.backup.BackupEntry

class ToolsFragment : ToolbarFragment(R.layout.layout_tools) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.setBackgroundColor(MobilePalette.screen)
        toolbar?.apply {
            setTitle(R.string.settings_backup)
            setBackgroundColor(MobilePalette.toolbar)
            setTitleTextColor(MobilePalette.text)
            navigationIcon?.setTint(MobilePalette.text)
        }

        // A recreated screen keeps its Backup page; a backup opened from outside (BackupEntry) opens its restore dialog.
        if (childFragmentManager.findFragmentById(R.id.tools_content) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.tools_content, BackupFragment.newInstance(BackupEntry.takePending()))
                .commitAllowingStateLoss()
        }
    }

}
