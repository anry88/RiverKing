package com.riverking.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.Font
import com.riverking.mobile.R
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
// Keep Wada #291 accents on both sets of surfaces.
val RiverInk = Color(0xFF103535)
private fun tone(light: Long, dark: Long) = Color(if (RiverSettings.dark) dark else light)
val RiverSky get() = tone(0xFF78CDD0, 0xFF17474D)
val RiverSea = Color(0xFF00B49B)
val RiverLime = Color(0xFFC7D14F)
val RiverSage = Color(0xFF96D1AA)
// Match the quest control. Only overlays on the fishing scene need translucency.
val RiverCanvas get() = tone(0xFFE2F9EC, 0xFF173A3E)
val RiverPanel get() = RiverCanvas
val RiverPanelRaised get() = RiverPanel
val RiverEvent get() = tone(0xFFE1EFAB, 0xFF394B29)
val RiverEpic get() = tone(0xFF7835A7, 0xFFD7A5FF)
val RiverPanelMuted get() = tone(0xFFD3F2E5, 0xFF20454A)
val RiverPanelSoft get() = RiverPanel
val RiverMist get() = tone(0xFF103535, 0xFFE9FBF5)
val RiverFog get() = tone(0xFF356760, 0xFFA5C9C4)
val RiverFoam get() = tone(0xFF006957, 0xFF68DFCA)
val RiverTide get() = tone(0xFF126176, 0xFF86D7EA)
val RiverMoss get() = tone(0xFF236640, 0xFF96D1AA)
val RiverAmber get() = tone(0xFF805409, 0xFFF4CE78)
val RiverCoral get() = tone(0xFF9E4527, 0xFFFFAA8C)
val RiverSlate get() = tone(0xFF526F72, 0xFF97BDBD)
val RiverDanger get() = tone(0xFFAD3037, 0xFFFF9295)
val RiverOutline get() = tone(0xFFB0D8CB, 0xFF355D60)

val RiverSheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
val RiverDialogShape = RoundedCornerShape(30.dp)

private fun riverScheme(dark: Boolean) = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = RiverFoam,
    onPrimary = if (dark) RiverInk else Color.White,
    secondary = RiverAmber,
    onSecondary = if (dark) RiverInk else Color.White,
    tertiary = RiverMoss,
    onTertiary = if (dark) RiverInk else Color.White,
    background = RiverCanvas,
    onBackground = RiverMist,
    surface = RiverPanel,
    onSurface = RiverMist,
    surfaceTint = RiverPanel,
    surfaceDim = RiverPanel,
    surfaceBright = RiverPanel,
    surfaceContainerLowest = RiverPanel,
    surfaceContainerLow = RiverPanel,
    surfaceContainer = RiverPanel,
    surfaceContainerHigh = RiverPanel,
    surfaceContainerHighest = RiverPanelMuted,
    primaryContainer = RiverPanelMuted,
    onPrimaryContainer = RiverMist,
    secondaryContainer = RiverLime,
    onSecondaryContainer = RiverInk,
    tertiaryContainer = RiverSage,
    onTertiaryContainer = RiverInk,
    outlineVariant = RiverOutline,
    surfaceVariant = RiverPanelMuted,
    onSurfaceVariant = RiverFog,
    outline = RiverOutline,
    error = RiverDanger,
    onError = if (dark) RiverInk else Color.White,
)

// The variable file defaults to ExtraLight (200) when a device ignores the weight axis.
// Bundle fixed instances from the same Nunito source as the Mini App.
private val Nunito = FontFamily(
    Font(R.font.nunito_500, FontWeight.Normal),
    Font(R.font.nunito_500, FontWeight.Medium),
    Font(R.font.nunito_650, FontWeight.SemiBold),
    Font(R.font.nunito_750, FontWeight.Bold),
    Font(R.font.nunito_850, FontWeight.ExtraBold),
    Font(R.font.nunito_900, FontWeight.Black),
)

private val RiverTypography = Typography(
    displayLarge = Typography().displayLarge.copy(fontFamily = Nunito),
    displayMedium = Typography().displayMedium.copy(fontFamily = Nunito),
    titleSmall = Typography().titleSmall.copy(fontFamily = Nunito),
    displaySmall = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Nunito,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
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
        colorScheme = remember(RiverSettings.dark) { riverScheme(RiverSettings.dark) },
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
    contentColor = RiverInk,
    disabledContainerColor = RiverSlate.copy(alpha = 0.42f),
    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun riverSecondaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = RiverLime,
    contentColor = RiverInk,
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
