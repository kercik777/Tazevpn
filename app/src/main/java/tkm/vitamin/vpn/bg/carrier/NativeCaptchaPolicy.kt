package tkm.vitamin.vpn.bg.carrier

internal object NativeCaptchaPolicy {
    const val AUTOMATIC_TIMEOUT_MS = 10_000L
    /** A Yandex check has no client-side deadline in the original OpenFlux apps; five minutes are plenty. */
    const val VISIBLE_TIMEOUT_MS = 300_000L
    fun automaticTimeout(client: String) = AUTOMATIC_TIMEOUT_MS
    fun visibleTimeout(client: String) = VISIBLE_TIMEOUT_MS
    fun dismissal(automatic:Boolean):String = if(automatic) "error:timeout" else "error:cancelled"
    fun automatic(line:String):Boolean {
        val fields=line.split('|',limit=4)
        return fields.size==4 && fields[0]=="CAPTCHA_SOLVE" && fields[1]=="auto"
    }
    fun permitted(allowUi:Boolean,cancelled:Boolean,automatic:Boolean):Boolean =
        !cancelled && (allowUi || automatic)
}
