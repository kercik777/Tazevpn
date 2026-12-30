package tkm.vitamin.keygen

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewParent
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.roundToInt

/**
 * A column of cards that can be rearranged with a long press: the held card changes places with the ones the finger
 * passes, and the order it ends up in is handed back as soon as the finger lifts.
 *
 * The column sits inside a screen that scrolls, so while a card is held the screen stays put and the list scrolls on
 * its own once the finger comes close to the top or the bottom edge.
 */
class ReorderColumn(context: Context) : LinearLayout(context) {

    /** Told the tags of the cards, in the order they sit after the finger let go. */
    var onReordered: ((List<Any>) -> Unit)? = null

    private var dragged: View? = null
    private var scroller: ScrollView? = null
    private var touchY = 0f

    init {
        orientation = VERTICAL
    }

    /** Starts moving [child]; meant for its long click. */
    fun beginDrag(child: View) {
        if (dragged != null) return
        dragged = child
        scroller = scrollHost()
        child.alpha = 0.9f
        child.elevation = dp(10).toFloat()
        // The finger holds the card, so the screen behind it must not scroll away.
        lockScrolling(true)
    }

    /** The card is held, so everything from here on belongs to the drag rather than to the cards under it. */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        dragged != null && event.actionMasked != MotionEvent.ACTION_DOWN

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val moving = dragged ?: return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                touchY = event.y
                scrollNearEdges()
                tradePlaces(moving)
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drop(moving, keep = event.actionMasked == MotionEvent.ACTION_UP)
                true
            }
            else -> super.onTouchEvent(event)
        }
    }

    /** Hands the held card the place of the card under the finger. */
    private fun tradePlaces(moving: View) {
        for (index in 0 until childCount) {
            val other = getChildAt(index)
            if (other === moving) continue
            if (touchY < other.top || touchY > other.bottom) continue
            val from = indexOfChild(moving)
            if (from < 0) return
            removeView(moving)
            val place = indexOfChild(other)
            addView(moving, if (from < index) place + 1 else place)
            return
        }
    }

    /** Scrolls the screen when the finger is held near its top or bottom, so a long list can still be crossed. */
    private fun scrollNearEdges() {
        val host = scroller ?: return
        val columnAt = IntArray(2).also { getLocationInWindow(it) }[1]
        val hostAt = IntArray(2).also { host.getLocationInWindow(it) }[1]
        val edge = dp(64).toFloat()
        val top = (hostAt - columnAt).toFloat()
        val bottom = top + host.height
        when {
            touchY < top + edge -> host.scrollBy(0, -dp(10))
            touchY > bottom - edge -> host.scrollBy(0, dp(10))
        }
    }

    private fun drop(moving: View, keep: Boolean) {
        moving.alpha = 1f
        moving.elevation = 0f
        dragged = null
        lockScrolling(false)
        if (!keep) return
        val tags = (0 until childCount).mapNotNull { getChildAt(it).tag }
        if (tags.isNotEmpty()) onReordered?.invoke(tags)
    }

    /** The scrolling view the column lives in, if there is one. */
    private fun scrollHost(): ScrollView? {
        var view = parent
        while (view is View) {
            if (view is ScrollView) return view
            view = view.parent
        }
        return null
    }

    private fun lockScrolling(locked: Boolean) {
        var parent: ViewParent? = this.parent
        while (parent != null) {
            parent.requestDisallowInterceptTouchEvent(locked)
            parent = parent.parent
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
