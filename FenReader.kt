// FenReader.kt
package com.matcha.chessoverlay

object FenReader {

    /** Why the FEN could not be produced, so the caller can show something useful. */
    enum class FenError { NO_ACCESSIBILITY_SERVICE, NO_BOARD_FOUND, INVALID_POSITION }

    sealed class FenResult {
        data class Success(val fen: String, val turnWasGuessed: Boolean) : FenResult()
        data class Failure(val error: FenError) : FenResult()
    }

    private val PIECE_CHARS = mapOf(
        "pawn" to 'p', "knight" to 'n', "bishop" to 'b',
        "rook" to 'r', "queen" to 'q', "king" to 'k'
    )

    /**
     * Strategy:
     *  - Chess.com-style boards expose one accessibility label per occupied
     *    square, e.g. "a8 white queen".
     *  - ChessAccessibilityService walks the active window's node tree and
     *    collects every label matching that pattern, plus a best-effort
     *    "white/black to move" hint if the page exposes one.
     *  - We turn that into placement + a best-effort side-to-move, and a
     *    conservative castling-rights guess from piece placement alone.
     *
     * Important limitation: a single screen snapshot cannot tell us en passant
     * rights or whether a king/rook that is currently "home" had already moved
     * and come back. We default en passant to none and derive castling rights
     * only from where kings/rooks currently sit, which is the best a snapshot
     * can honestly support. If the side to move can't be determined from the
     * screen, turnOverride lets the caller supply it (e.g. from a UI toggle)
     * instead of silently guessing.
     */
    fun readFenFromAccessibility(turnOverride: Char? = null): FenResult {
        val service = ChessAccessibilityService.instance
            ?: return FenResult.Failure(FenError.NO_ACCESSIBILITY_SERVICE)

        val snapshot = service.captureBoard()
        if (snapshot.squareLabels.isEmpty()) {
            return FenResult.Failure(FenError.NO_BOARD_FOUND)
        }

        val placement = buildPlacement(snapshot.squareLabels)
            ?: return FenResult.Failure(FenError.INVALID_POSITION)

        var turnGuessed = false
        val turn: Char = turnOverride ?: run {
            val hint = snapshot.turnHint?.lowercase()
            when {
                hint != null && hint.contains("white") -> 'w'
                hint != null && hint.contains("black") -> 'b'
                else -> {
                    turnGuessed = true
                    'w' // conservative fallback; caller should surface turnWasGuessed
                }
            }
        }

        val castling = deriveCastlingRights(snapshot.squareLabels)
        val fen = "$placement $turn $castling - 0 1"
        return FenResult.Success(fen, turnGuessed)
    }

    private fun buildPlacement(labels: Map<String, String>): String? {
        val sb = StringBuilder()
        var piecesSeen = 0
        for (rank in 8 downTo 1) {
            var empty = 0
            for (file in 'a'..'h') {
                val sq = "$file$rank"
                val lbl = labels[sq]
                if (lbl == null) {
                    empty++
                    continue
                }
                val parts = lbl.split(" ")
                val color = parts.getOrNull(1)
                val type = parts.getOrNull(2)
                val ch = type?.let { PIECE_CHARS[it] }
                if (color == null || ch == null) {
                    empty++
                    continue
                }
                if (empty > 0) {
                    sb.append(empty)
                    empty = 0
                }
                sb.append(if (color == "white") ch.uppercaseChar() else ch)
                piecesSeen++
            }
            if (empty > 0) sb.append(empty)
            if (rank > 1) sb.append('/')
        }
        // A legal chess position always has exactly one white king and one
        // black king; if we can't see both, the screen scrape is incomplete
        // (e.g. the board hadn't fully rendered yet) and we shouldn't hand a
        // bogus FEN to the engine.
        val whiteKings = labels.values.count { it.endsWith("white king") }
        val blackKings = labels.values.count { it.endsWith("black king") }
        if (whiteKings != 1 || blackKings != 1 || piecesSeen < 2) return null
        return sb.toString()
    }

    /** Conservative castling-rights guess: only true if king/rook are still on their home square. */
    private fun deriveCastlingRights(labels: Map<String, String>): String {
        fun occupiedBy(square: String, color: String, piece: String): Boolean =
            labels[square] == "$square $color $piece"

        val rights = StringBuilder()
        if (occupiedBy("e1", "white", "king") && occupiedBy("h1", "white", "rook")) rights.append('K')
        if (occupiedBy("e1", "white", "king") && occupiedBy("a1", "white", "rook")) rights.append('Q')
        if (occupiedBy("e8", "black", "king") && occupiedBy("h8", "black", "rook")) rights.append('k')
        if (occupiedBy("e8", "black", "king") && occupiedBy("a8", "black", "rook")) rights.append('q')
        return if (rights.isEmpty()) "-" else rights.toString()
    }
}
