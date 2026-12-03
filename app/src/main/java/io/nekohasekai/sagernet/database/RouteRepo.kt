package tkm.vitamin.vpn.database

import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.route.RouteShare
import java.io.IOException
import java.util.TreeSet

/**
 * The vendored snapshot of the route profiles and of the rule-set list (`srslist.h`): the files under
 * `assets/routeprofiles/`, staged by scripts/stage_assets.py from vendor/routeprofiles. Nothing is downloaded:
 * the app never contacts the origin of the snapshot.
 */
object RouteRepo {
    const val SRS_LIST = "srslist.h"
    private const val DIR = "routeprofiles"
    private const val PROFILE_DIR = "profile"
    private const val BUNDLE_PREFIX = "Profile_"

    /** A `Profile_<Country>` file: the profiles "Download profiles" adds for that country. */
    class Bundle(val country: String, val entries: List<RouteShare.RemoteEntry>)

    /** A bundled snapshot file (`assets/routeprofiles/<path>`), null when the build has none. */
    internal fun readAsset(path: String): String? = try {
        app.assets.open("$DIR/$path").bufferedReader().use { it.readText() }
    } catch (e: IOException) {
        null
    }

    fun bundles(): List<Bundle> = profileFileNames().filter { it.startsWith(BUNDLE_PREFIX) }.mapNotNull { file ->
        val text = profileFile(file) ?: return@mapNotNull null
        val entries = try {
            RouteShare.fromRemoteRoutesLink(text)
        } catch (e: IllegalArgumentException) {
            Logs.w("route bundle $file: ${e.message}")
            null
        } ?: return@mapNotNull null
        Bundle(file.removePrefix(BUNDLE_PREFIX).replace('_', ' '), entries)
    }

    /**
     * The snapshot's content for a profile link of the snapshot's origin
     * (`https://raw.githubusercontent.com/throneproj/routeprofiles/profile/<file>`), null for any other URL.
     */
    fun snapshot(url: String): String? {
        val file = SNAPSHOT_URL.matchEntire(url.trim())?.groupValues?.get(1) ?: return null
        return profileFile(file)
    }

    private val SNAPSHOT_URL = Regex("^(?i:https?://raw\\.githubusercontent\\.com/throneproj/routeprofiles)/profile/([^/?#]+)$")

    private fun profileFile(name: String): String? {
        if (!isPlainFileName(name)) return null
        return readAsset("$PROFILE_DIR/$name")
    }

    private fun profileFileNames(): Set<String> {
        val names = TreeSet<String>()
        try {
            app.assets.list("$DIR/$PROFILE_DIR")?.let { names.addAll(it) }
        } catch (e: IOException) {
            Logs.w(e)
        }
        return names.filterTo(TreeSet()) { isPlainFileName(it) && !it.endsWith(".tmp") }
    }

    private fun isPlainFileName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' }
}
