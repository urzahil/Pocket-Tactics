package rocks.urzahil.pockettactics.data

object ThemeFormatter {

    private val displayMap = mapOf(
        "advancedPawn" to "Advanced Pawn",
        "advantage" to "Advantage",
        "anastasiaMate" to "Anastasia's Mate",
        "arabianMate" to "Arabian Mate",
        "attackingF2F7" to "Attacking f2/f7",
        "attraction" to "Attraction",
        "backRankMate" to "Back-Rank Mate",
        "bishopEndgame" to "Bishop Endgame",
        "bodenMate" to "Boden's Mate",
        "capturingDefender" to "Remove Defender",
        "castling" to "Castling",
        "clearance" to "Clearance",
        "crushing" to "Crushing",
        "defensiveMove" to "Defensive Move",
        "deflection" to "Deflection",
        "discoveredAttack" to "Discovered Attack",
        "doubleBishopMate" to "Double Bishop Mate",
        "doubleCheck" to "Double Check",
        "dovetailMate" to "Dovetail Mate",
        "enPassant" to "En Passant",
        "endgame" to "Endgame",
        "equality" to "Equality",
        "exposedKing" to "Exposed King",
        "fork" to "Fork",
        "hangingPiece" to "Hanging Piece",
        "hookMate" to "Hook Mate",
        "interference" to "Interference",
        "intermezzo" to "Intermezzo",
        "killBoxMate" to "Kill Box Mate",
        "kingsideAttack" to "Kingside Attack",
        "knightEndgame" to "Knight Endgame",
        "long" to "Long Puzzle",
        "master" to "Master Game",
        "masterVsMaster" to "Master vs Master",
        "mate" to "Checkmate",
        "mateIn1" to "Mate in 1",
        "mateIn2" to "Mate in 2",
        "mateIn3" to "Mate in 3",
        "mateIn4" to "Mate in 4",
        "mateIn5" to "Mate in 5+",
        "middlegame" to "Middlegame",
        "oneMove" to "One-Move",
        "opening" to "Opening",
        "pawnEndgame" to "Pawn Endgame",
        "pin" to "Pin",
        "promotion" to "Promotion",
        "queenEndgame" to "Queen Endgame",
        "queenRookEndgame" to "Queen & Rook",
        "queensideAttack" to "Queenside Attack",
        "quietMove" to "Quiet Move",
        "rookEndgame" to "Rook Endgame",
        "sacrifice" to "Sacrifice",
        "short" to "Short Puzzle",
        "skewer" to "Skewer",
        "smotheredMate" to "Smothered Mate",
        "superGM" to "Super GM",
        "trappedPiece" to "Trapped Piece",
        "underPromotion" to "Underpromotion",
        "veryLong" to "Very Long",
        "vukovicMate" to "Vukovic Mate",
        "xRayAttack" to "X-Ray Attack",
        "zugzwang" to "Zugzwang"
    )

    /** Canonical Lichess theme keys in deterministic order. */
    val knownThemes: List<String> = displayMap.keys.sorted()

    // Prioritize concrete tactical motifs first when displaying puzzle theme chips
    private val motifPriority = setOf(
        "mateIn1", "mateIn2", "mateIn3", "mateIn4", "mateIn5", "mate",
        "backRankMate", "smotheredMate", "arabianMate", "anastasiaMate", "bodenMate",
        "fork", "pin", "skewer", "discoveredAttack", "doubleCheck", "xRayAttack",
        "deflection", "attraction", "clearance", "interference", "intermezzo",
        "sacrifice", "hangingPiece", "trappedPiece", "capturingDefender",
        "promotion", "underPromotion", "enPassant", "zugzwang", "quietMove",
        "exposedKing", "kingsideAttack", "queensideAttack", "defensiveMove"
    )

    fun format(rawTheme: String): String {
        displayMap[rawTheme]?.let { return it }
        if (rawTheme.isBlank()) return ""
        return buildString {
            rawTheme.forEachIndexed { idx, ch ->
                if (idx == 0) {
                    append(ch.uppercaseChar())
                } else if (ch.isUpperCase() || (ch.isDigit() && !rawTheme[idx - 1].isDigit())) {
                    append(' ')
                    append(ch)
                } else {
                    append(ch)
                }
            }
        }
    }

    /**
     * Sorts puzzle themes so primary tactical motifs appear before generic phase/length tags.
     */
    fun sortThemesForDisplay(themes: List<String>): List<String> {
        return themes.sortedBy { theme ->
            when {
                theme in motifPriority -> 0
                theme in setOf("opening", "middlegame", "endgame") -> 1
                else -> 2
            }
        }
    }
}
