package com.riverking.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val RiverDeepNight = Color(0xFF071319)
val RiverAbyss = Color(0xFF0B1D24)
// Sanzo Wada #291 and the light surfaces derived from it.
val RiverSky = Color(0xFF78CDD0)
val RiverSea = Color(0xFF00B49B)
val RiverLime = Color(0xFFC7D14F)
val RiverSage = Color(0xFF96D1AA)
val RiverCanvas = Color(0xFFE8F9F3)
val RiverPanel = Color(0xFFF6FFFB)
val RiverPanelRaised = RiverPanel
val RiverPanelMuted = Color(0xFFD3F2E5)
val RiverPanelSoft = Color(0xFFE2F9EC)
val RiverMist = Color(0xFF103535)
val RiverFog = Color(0xFF356760)
val RiverFoam = Color(0xFF006957)
val RiverTide = Color(0xFF126176)
val RiverMoss = Color(0xFF236640)
val RiverAmber = Color(0xFF805409)
val RiverCoral = Color(0xFF9E4527)
val RiverSlate = Color(0xFF526F72)
val RiverDanger = Color(0xFFAD3037)
val RiverOutline = Color(0xFFB0D8CB)

val RiverSheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
val RiverDialogShape = RoundedCornerShape(30.dp)

private val RiverLightScheme = lightColorScheme(
    primary = RiverFoam,
    onPrimary = Color.White,
    secondary = RiverAmber,
    onSecondary = Color.White,
    tertiary = RiverMoss,
    onTertiary = Color.White,
    background = RiverCanvas,
    onBackground = RiverMist,
    surface = RiverPanel,
    onSurface = RiverMist,
    surfaceTint = RiverPanel,
    surfaceContainer = RiverPanel,
    surfaceContainerHigh = RiverPanel,
    surfaceContainerHighest = RiverPanelMuted,
    primaryContainer = RiverPanelMuted,
    onPrimaryContainer = RiverMist,
    secondaryContainer = RiverLime,
    onSecondaryContainer = RiverMist,
    tertiaryContainer = RiverSage,
    onTertiaryContainer = RiverMist,
    outlineVariant = RiverOutline,
    surfaceVariant = RiverPanelMuted,
    onSurfaceVariant = RiverFog,
    outline = RiverOutline,
    error = RiverDanger,
    onError = Color.White,
)

private val RiverTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

private val RiverShapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(18.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(30.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

fun Modifier.riverBackdrop(): Modifier = background(RiverCanvas)

@Composable
fun RiverTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RiverLightScheme,
        typography = RiverTypography,
        shapes = RiverShapes,
        content = content,
    )
}

@Composable
fun riverTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    disabledTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    focusedContainerColor = RiverPanelSoft.copy(alpha = 0.70f),
    unfocusedContainerColor = RiverPanelSoft.copy(alpha = 0.46f),
    disabledContainerColor = RiverPanelSoft.copy(alpha = 0.26f),
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = RiverOutline.copy(alpha = 0.75f),
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    cursorColor = MaterialTheme.colorScheme.primary,
)

@Composable
fun riverPrimaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = RiverSea,
    contentColor = RiverMist,
    disabledContainerColor = RiverSlate.copy(alpha = 0.42f),
    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun riverSecondaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = RiverLime,
    contentColor = RiverMist,
    disabledContainerColor = RiverSlate.copy(alpha = 0.42f),
    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun riverOutlinedButtonColors() = ButtonDefaults.outlinedButtonColors(
    containerColor = RiverPanelSoft.copy(alpha = 0.78f),
    contentColor = MaterialTheme.colorScheme.onSurface,
    disabledContainerColor = RiverPanelSoft.copy(alpha = 0.32f),
    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

fun riverOutlineBorder() = BorderStroke(1.dp, RiverOutline.copy(alpha = 0.82f))
