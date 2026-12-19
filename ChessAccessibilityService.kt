// ChessAccessibilityService.kt
package com.matcha.chessoverlay

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Reads the chess board shown on screen (e.g. chess.com's post-game analysis
 * board) through the Accessibility tree, so FenReader can turn it into a FEN
 * string for engine analysis. This service does not act on its own: it only
 * exposes a snapshot of what's currently drawn when asked.
 */
class ChessAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: ChessAccessibilityService? = null
    }

    /**
     * Matches per-square accessibility labels such as:
     *   "a8 white queen", "a8, White Queen", "a8:  black Knight"
     * i.e. tolerant of commas, extra whitespace, and letter case.
     */
    private val squareRegex = Regex(
        "^([a-h][1-8])[,:]?\\s+(white|black)\\s+(pawn|knight|bishop|rook|queen|king)$",
        RegexOption.IGNORE_CASE
    )

    /** Loose heuristic for a "whose turn" indicator some boards expose as a label. */
    private val turnRegex = Regex("(white|black)\\s+to\\s+move", RegexOption.IGNORE_CASE)

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No realtime action is taken here by design: this service only reads
        // the board when BoardSnapshot.capture() is called (e.g. when the user
        // asks OverlayService to analyze the current/reviewed position).
    }

    /** A single read of the board: square labels plus a best-effort turn hint. */
    data class BoardSnapshot(val squareLabels: Map<String, String>, val turnHint: String?)

    fun captureBoard(): BoardSnapshot {
        val squares = HashMap<String, String>()
        var turnHint: String? = null
        val root = rootInActiveWindow ?: return BoardSnapshot(squares, null)
        try {
            turnHint = traverse(root, squares)
        } finally {
            recycleIfNeeded(root)
        }
        return BoardSnapshot(squares, turnHint)
    }

    /** Kept for backwards compatibility with earlier callers; prefer captureBoard(). */
    fun dumpSquareLabels(): Map<String, String> = captureBoard().squareLabels

    /** Returns a turn hint found anywhere in the tree, if any. */
    private fun traverse(node: AccessibilityNodeInfo?, out: MutableMap<String, String>): String? {
        if (node == null) return null
        var foundTurnHint: String? = null
        val txt = node.text?.toString()?.trim()
        val cd = node.contentDescription?.toString()?.trim()
        for (t in listOfNotNull(txt, cd)) {
            if (t.isEmpty()) continue
            val m = squareRegex.matchEntire(t)
            if (m != null) {
                val square = m.groupValues[1].lowercase()
                val color = m.groupValues[2].lowercase()
                val piece = m.groupValues[3].lowercase()
                out[square] = "$square $color $piece"
                continue
            }
            if (foundTurnHint == null && turnRegex.containsMatchIn(t)) {
                foundTurnHint = t
            }
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val childHint = traverse(child, out)
                if (foundTurnHint == null) foundTurnHint = childHint
            } finally {
                recycleIfNeeded(child)
            }
        }
        return foundTurnHint
    }

    /**
     * AccessibilityNodeInfo.recycle() is a no-op (and deprecated) from API 33+,
     * where node objects are reference counted automatically. On the minSdk 24
     * devices this app still targets, recycling promptly keeps the node pool
     * from being exhausted during a deep traversal.
     */
    @Suppress("DEPRECATION")
    private fun recycleIfNeeded(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) {
            runCatching { node.recycle() }
        }
    }
}
