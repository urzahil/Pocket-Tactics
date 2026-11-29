package rocks.urzahil.pockettactics.ui.theme

import androidx.compose.ui.graphics.Color

// Light Chess Salon Palette (Warm Parchment + Deep Forest Emerald + Burnished Brass)
val ForestPrimaryLight = Color(0xFF1B412C)
val OnForestPrimaryLight = Color(0xFFFFFFFF)
val ForestContainerLight = Color(0xFFD4ECDC)
val OnForestContainerLight = Color(0xFF0A2416)

val BrassSecondaryLight = Color(0xFF9A6D1F)
val OnBrassSecondaryLight = Color(0xFFFFFFFF)
val BrassContainerLight = Color(0xFFFBE6C2)
val OnBrassContainerLight = Color(0xFF332100)

val TerracottaTertiaryLight = Color(0xFFB34730)
val OnTerracottaTertiaryLight = Color(0xFFFFFFFF)
val TerracottaContainerLight = Color(0xFFFFDAD2)
val OnTerracottaTertiaryContainerLight = Color(0xFF3E0B02)

val AlabasterBackgroundLight = Color(0xFFF7F3EB)
val InkOnBackgroundLight = Color(0xFF1A1C19)
val AlabasterSurfaceLight = Color(0xFFF7F3EB)
val SurfaceContainerLowestLight = Color(0xFFFFFFFF)
val SurfaceContainerLowLight = Color(0xFFF1ECE2)
val SurfaceContainerLight = Color(0xFFEBE4D7)
val SurfaceContainerHighLight = Color(0xFFE2DACB)
val OnSurfaceVariantLight = Color(0xFF4A5048)
val OutlineLight = Color(0xFF7B8177)
val OutlineVariantLight = Color(0xFFCFC8B8)

// Dark Chess Salon Palette (Deep Charcoal Slate + Sage Emerald + Warm Gold)
val ForestPrimaryDark = Color(0xFF7BD29A)
val OnForestPrimaryDark = Color(0xFF052E18)
val ForestContainerDark = Color(0xFF184A2E)
val OnForestContainerDark = Color(0xFFC5F2D5)

val BrassSecondaryDark = Color(0xFFE8BE6A)
val OnBrassSecondaryDark = Color(0xFF3E2900)
val BrassContainerDark = Color(0xFF5A3E05)
val OnBrassContainerDark = Color(0xFFFFE4B5)

val TerracottaTertiaryDark = Color(0xFFFFB4A3)
val OnTerracottaTertiaryDark = Color(0xFF601406)
val TerracottaContainerDark = Color(0xFF832714)
val OnTerracottaTertiaryContainerDark = Color(0xFFFFDAD2)

val CharcoalBackgroundDark = Color(0xFF121513)
val IvoryOnBackgroundDark = Color(0xFFECEAE3)
val CharcoalSurfaceDark = Color(0xFF121513)
val SurfaceContainerLowestDark = Color(0xFF0C0E0D)
val SurfaceContainerLowDark = Color(0xFF1A1E1C)
val SurfaceContainerDark = Color(0xFF212623)
val SurfaceContainerHighDark = Color(0xFF2A302C)
val OnSurfaceVariantDark = Color(0xFFB4BCB5)
val OutlineDark = Color(0xFF7F8880)
val OutlineVariantDark = Color(0xFF3A423C)

// Board Palettes (authentic tournament square colors)
data class ChessBoardPalette(
    val lightSquare: Color,
    val darkSquare: Color,
    val lastMoveLight: Color,
    val lastMoveDark: Color,
    val selectedSquare: Color,
    val hintHighlight: Color,
    val wrongMoveFlash: Color,
    val checkGlow: Color,
    val legalDot: Color,
    val borderColor: Color
)

val WalnutBoardPalette = ChessBoardPalette(
    lightSquare = Color(0xFFF0D9B5),
    darkSquare = Color(0xFFB58863),
    lastMoveLight = Color(0xFFE6CE6C),
    lastMoveDark = Color(0xFFC9A648),
    selectedSquare = Color(0xFF648F58),
    hintHighlight = Color(0xFF3C9D70),
    wrongMoveFlash = Color(0xFFD6453A),
    checkGlow = Color(0xFFD92B2B),
    legalDot = Color(0x55182B1E),
    borderColor = Color(0xFF5C3E26)
)

val TournamentBoardPalette = ChessBoardPalette(
    lightSquare = Color(0xFFEEEED2),
    darkSquare = Color(0xFF769656),
    lastMoveLight = Color(0xFFF6F669),
    lastMoveDark = Color(0xFFBACA2B),
    selectedSquare = Color(0xFFE3A83B),
    hintHighlight = Color(0xFF2B82C9),
    wrongMoveFlash = Color(0xFFD6453A),
    checkGlow = Color(0xFFE02B2B),
    legalDot = Color(0x50182414),
    borderColor = Color(0xFF2E4725)
)

val SlateBoardPalette = ChessBoardPalette(
    lightSquare = Color(0xFFDDE3EA),
    darkSquare = Color(0xFF6E8299),
    lastMoveLight = Color(0xFFE5D27B),
    lastMoveDark = Color(0xFFAEA152),
    selectedSquare = Color(0xFF3E9C74),
    hintHighlight = Color(0xFF3E9C74),
    wrongMoveFlash = Color(0xFFD6453A),
    checkGlow = Color(0xFFE03333),
    legalDot = Color(0x5515202B),
    borderColor = Color(0xFF354252)
)

// Semantic status tones
val SuccessGreen = Color(0xFF2B8A56)
val ErrorCrimson = Color(0xFFC83E32)
val WarningAmber = Color(0xFFC7841E)
