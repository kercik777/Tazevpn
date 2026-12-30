package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.route.UrlText

/** A profile-set deep link can be stored locally as an updateable (but never auto-updated) subscription. */
object InlineSubscriptions {
    fun isLink(text: String): Boolean {
        val link = text.trim()
        return link.isNotEmpty() && link.none(Char::isWhitespace) && UrlText.isAddLink(link)
    }
}
