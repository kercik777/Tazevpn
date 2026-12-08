package tkm.vitamin.vpn.config

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import tkm.vitamin.vpn.R

/**
 * The developer's contacts, in the one place they are written: the activation screen shows them before a key is
 * entered, and "Связаться с разработчиком" (About, and the group menu on the home screen) shows the same tiles at any
 * time after it. An empty value hides its tile, so the app builds fine with none of them set.
 *
 * Change a line, rebuild, and every screen follows: no other file names these links. docs/CONTACTS.md is the same
 * explanation for whoever edits them next.
 */
object DeveloperContacts {

    /** A link as the app opens it: `https://t.me/...`, `https://wa.me/<number with country code, digits only>`. */
    const val TELEGRAM_URL = "https://t.me/tm404tm"

    /** The messenger's own invite link (`https://s.imoim.net/...`), not a phone number. */
    const val IMO_URL = "https://s.imoim.net/js7vLQ"

    /** `https://wa.me/` and the number in full international form, without `+`, spaces or dashes. */
    const val WHATSAPP_URL = "https://wa.me/79614235453"

    /** A bare address: the app opens it with `mailto:`. */
    const val EMAIL = "vitaminvpn999@gmail.com"

    /**
     * One way to reach the developer. [coloredIcon] marks a brand glyph drawn in its own colors instead of a white
     * silhouette on [color], which is what the tile usually paints behind it.
     */
    class Entry(
        @JvmField val nameRes: Int,
        @JvmField val link: String,
        @JvmField val iconRes: Int,
        @JvmField val color: Int,
        @JvmField val coloredIcon: Boolean = false,
    )

    /** The tiles in the order they are shown; an entry with a blank link is dropped. */
    fun entries(): List<Entry> = listOf(
        Entry(R.string.activation_telegram, TELEGRAM_URL, R.drawable.ic_activation_telegram, 0xFF2AABEE.toInt()),
        Entry(R.string.activation_imo, IMO_URL, R.drawable.ic_activation_imo, 0xFF2F6FD0.toInt()),
        Entry(R.string.activation_whatsapp, WHATSAPP_URL, R.drawable.ic_activation_whatsapp, 0xFF25D366.toInt()),
        Entry(R.string.activation_email, EMAIL, R.drawable.ic_activation_email, 0xFFEA4335.toInt()),
    ).filter { it.link.isNotBlank() }

    /** Opens what the tile names; false when the device has no app for it. */
    fun open(context: Context, entry: Entry): Boolean {
        val link = entry.link.trim()
        val uri = if (link.contains('@') && !link.contains("://")) Uri.parse("mailto:$link") else Uri.parse(link)
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
