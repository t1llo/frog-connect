package xyz.beffa.frog.companion.keyboard

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup

/**
 * Lets the key view paint row 1's anti-aliased top over the strip's last pixel row (C130 r21). Floating
 * and one-handed, Gboard paints the faces at fractional edges, and row 1's top lies up to a pixel above
 * the key view ([KeyGrid.paintTop]: floating 1586.35 on the r20c captures, one-handed 1750.82, where the
 * view starts at 1587 and 1751).
 *
 * [column] (strip over body) and [body] stop clipping their children to their own boxes, so that row
 * reaches the screen; [keys] clips itself to its box plus that row ([KeyboardView] sets its clipBounds
 * and paints its background over its own box only). Every other child of [body] is clipped to its own
 * box here, as the parent did before, so a panel's background never floods the strip. The strip box
 * keeps clipping its own children, and [body] is drawn after it, so the keys' row lands on top.
 */
fun allowKeysToPaintAbove(column: ViewGroup, body: ViewGroup, keys: View) {
    column.clipChildren = false
    body.clipChildren = false
    for (i in 0 until body.childCount) {
        val child = body.getChildAt(i)
        if (child !== keys) clipToOwnBox(child)
    }
}

/** Clips [view]'s drawing to its own box whatever its parent does, kept up to date as it is laid out. */
private fun clipToOwnBox(view: View) {
    view.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        val w = right - left
        val h = bottom - top
        if (v.clipBounds == null || w != oldRight - oldLeft || h != oldBottom - oldTop) v.clipBounds = Rect(0, 0, w, h)
    }
}
