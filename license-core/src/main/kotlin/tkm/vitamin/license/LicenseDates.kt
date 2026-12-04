package tkm.vitamin.license

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/**
 * Calendar days of a key, `yyyy-MM-dd`, and the moments of an hour key. A date is the last day it names:
 * a key with `exp = 2027-03-01` works through the whole 1 March 2027. Comparisons use the device's local date.
 */
object LicenseDates {

    private val PATTERN = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")

    private const val DAY_MS = 86_400_000L
    private const val HOUR_MS = 3_600_000L
    private const val MINUTE_MS = 60_000L

    fun today(): String = format(Calendar.getInstance())

    fun format(calendar: Calendar): String = String.format(
        Locale.US, "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH),
    )

    fun isValid(date: String): Boolean = parse(date) != null

    private fun parse(date: String): IntArray? {
        val match = PATTERN.matchEntire(date.trim()) ?: return null
        val year = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val day = match.groupValues[3].toInt()
        if (month !in 1..12 || day !in 1..31) return null
        val calendar = GregorianCalendar(year, month - 1, day)
        if (calendar.get(Calendar.MONTH) != month - 1 || calendar.get(Calendar.DAY_OF_MONTH) != day) return null
        return intArrayOf(year, month, day)
    }

    private fun calendarOf(date: String): Calendar {
        val parts = parse(date) ?: throw IllegalArgumentException("bad date: $date")
        return GregorianCalendar(parts[0], parts[1] - 1, parts[2])
    }

    fun plusDays(date: String, days: Int): String = calendarOf(date).apply { add(Calendar.DAY_OF_MONTH, days) }.let(::format)

    fun plusMonths(date: String, months: Int): String = calendarOf(date).apply { add(Calendar.MONTH, months) }.let(::format)

    /** `to` minus `from`, in whole days. */
    fun daysBetween(from: String, to: String): Int {
        fun utc(date: String): Long {
            val parts = parse(date) ?: throw IllegalArgumentException("bad date: $date")
            return GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(parts[0], parts[1] - 1, parts[2])
            }.timeInMillis
        }
        return ((utc(to) - utc(from)) / DAY_MS).toInt()
    }

    /** The local date of a moment. */
    fun dateOf(millis: Long): String = format(Calendar.getInstance().apply { timeInMillis = millis })

    /** The moment [hours] from [nowMillis], rounded down to the minute: 10:27 + 1 hour = 11:27. */
    fun hoursFromNow(hours: Int, nowMillis: Long = System.currentTimeMillis()): Long =
        (nowMillis / MINUTE_MS + hours * 60L) * MINUTE_MS

    /** The local midnight that starts the day [date]. */
    fun startOfDay(date: String): Long = calendarOf(date).apply { atMidnight() }.timeInMillis

    /** The local midnight that ends the day [date]. */
    fun endOfDay(date: String): Long = calendarOf(date).apply {
        add(Calendar.DAY_OF_MONTH, 1)
        atMidnight()
    }.timeInMillis

    private fun Calendar.atMidnight() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    /** `dd.MM.yyyy`, or the input when it is not a date. */
    fun display(date: String): String {
        val parts = parse(date) ?: return date
        return String.format(Locale.US, "%02d.%02d.%04d", parts[2], parts[1], parts[0])
    }

    /** `dd.MM.yyyy HH:mm` in the device's local time. */
    fun displayDateTime(millis: Long): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        return String.format(
            Locale.US, "%02d.%02d.%04d %02d:%02d",
            calendar.get(Calendar.DAY_OF_MONTH), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.YEAR),
            calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE),
        )
    }

    /** "день", "дня", "дней". */
    fun daysWord(count: Int): String {
        val n = kotlin.math.abs(count) % 100
        val n1 = n % 10
        return when {
            n in 11..19 -> "дней"
            n1 == 1 -> "день"
            n1 in 2..4 -> "дня"
            else -> "дней"
        }
    }

    /** How much time is left, in words: "31 день", "2 ч 15 мин", "45 мин", "меньше минуты". */
    fun durationText(millis: Long): String {
        val left = millis.coerceAtLeast(0L)
        val days = (left / DAY_MS).toInt()
        val hours = ((left % DAY_MS) / HOUR_MS).toInt()
        val minutes = ((left % HOUR_MS) / MINUTE_MS).toInt()
        return when {
            days > 0 -> "$days ${daysWord(days)}" + if (hours > 0) " $hours ч" else ""
            hours > 0 -> "$hours ч $minutes мин"
            minutes > 0 -> "$minutes мин"
            else -> "меньше минуты"
        }
    }
}
