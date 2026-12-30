package tkm.vitamin.license

/** How much of a key's time is left. */
data class LicenseTime(
    /** True for an hour key, which stops working at a moment; false for a key that works through the whole expiry day. */
    val exact: Boolean,
    /** Milliseconds until the key stops working. */
    val millisLeft: Long,
    /** Whole days left; 0 on the last day of a key that works through a date. */
    val days: Int,
    /** "31 день", "2 ч 15 мин", "45 мин", "меньше минуты". */
    val text: String,
)
