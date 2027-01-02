package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon

/**
 * Shared M3 Expressive Settings primitives for the app suite (Samay, Tring, Tring++).
 *
 * Defaults to `surfaceContainer` because Tring++ Settings renders as a full-screen page
 * (matching `DESIGN.md`: `surfaceContainerHigh` inside a sheet, `surfaceContainer` on a full page).
 */
internal enum class CardPosition { SINGLE, TOP, MIDDLE, BOTTOM }

internal fun cardShape(position: CardPosition): Shape = when (position) {
    CardPosition.SINGLE -> RoundedCornerShape(OUTER_CORNER)
    CardPosition.TOP -> RoundedCornerShape(
        topStart = OUTER_CORNER,
        topEnd = OUTER_CORNER,
        bottomStart = INNER_CORNER,
        bottomEnd = INNER_CORNER,
    )
    CardPosition.MIDDLE -> RoundedCornerShape(INNER_CORNER)
    CardPosition.BOTTOM -> RoundedCornerShape(
        topStart = INNER_CORNER,
        topEnd = INNER_CORNER,
        bottomStart = OUTER_CORNER,
        bottomEnd = OUTER_CORNER,
    )
}

internal fun cardPosition(index: Int, count: Int): CardPosition = when {
    count <= 1 -> CardPosition.SINGLE
    index == 0 -> CardPosition.TOP
    index >= count - 1 -> CardPosition.BOTTOM
    else -> CardPosition.MIDDLE
}

@Composable
internal fun SettingsSectionLabel(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp),
    )
}

@Composable
internal fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CARD_GAP),
        content = content,
    )
}

@Composable
internal fun amoledCardBorder(): BorderStroke? =
    if (LocalAmoled.current) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)) else null

@Composable
internal fun SettingsCard(
    position: CardPosition,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = containerColor,
        shape = cardShape(position),
        border = amoledCardBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    position: CardPosition,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    val haptics = rememberSettingsHaptics()
    val press = remember { MutableInteractionSource() }
    val flip: (Boolean) -> Unit = { on ->
        haptics.play(if (on) SettingsHaptic.ToggleOn else SettingsHaptic.ToggleOff)
        onChange(on)
    }
    Surface(
        color = containerColor,
        shape = cardShape(position),
        border = amoledCardBorder(),
        modifier = modifier.fillMaxWidth().rowPressScale(press),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = press,
                    indication = LocalIndication.current,
                    role = Role.Switch,
                    onClick = { flip(!checked) },
                )
                .padding(horizontal = ROW_PAD_H, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(icon = icon, active = checked)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = flip)
        }
    }
}

/**
 * Single-choice setting that stays collapsed into a crisp tinted value pill at rest and expands
 * its connected [ChoiceGroup] inline inside the same card when tapped.
 */
@Composable
internal fun <T> SettingsChoiceRow(
    icon: ImageVector,
    title: String,
    selected: T,
    options: List<T>,
    valueLabel: (T) -> String,
    optionLabel: (T) -> String = valueLabel,
    expanded: Boolean,
    position: CardPosition,
    onToggleExpand: () -> Unit,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    subtitle: String? = null,
    proportionalWeights: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    badgeActive: Boolean = expanded,
) {
    val haptics = rememberSettingsHaptics()
    val press = remember { MutableInteractionSource() }
    val showExpanded = enabled && expanded
    val pillFill by animateColorAsState(
        if (showExpanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "choicePillFill",
    )
    val pillInk by animateColorAsState(
        if (showExpanded) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "choicePillInk",
    )
    val chevronRot by animateFloatAsState(
        if (showExpanded) 180f else 0f,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "choiceChevron",
    )

    Surface(
        color = containerColor,
        shape = cardShape(position),
        border = amoledCardBorder(),
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.rowPressScale(press) else Modifier),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        enabled = enabled,
                        interactionSource = press,
                        indication = LocalIndication.current,
                        onClick = {
                            haptics.play(SettingsHaptic.Tap)
                            onToggleExpand()
                        },
                    )
                    .padding(horizontal = ROW_PAD_H, vertical = 12.dp)
                    .alpha(if (enabled) 1f else 0.55f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(icon = icon, active = enabled && (showExpanded || badgeActive))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(pillFill)
                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = valueLabel(selected),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = pillInk,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = pillInk,
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = chevronRot },
                    )
                }
            }

            AnimatedVisibility(
                visible = showExpanded,
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
            ) {
                ChoiceGroup(
                    options = options,
                    selected = selected,
                    label = optionLabel,
                    onSelect = onSelect,
                    proportionalWeights = proportionalWeights,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

/** Connected M3 Expressive toggle strip used inside expanded [SettingsChoiceRow] cards and cleanup dialogs. */
@Composable
internal fun <T> ChoiceGroup(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    proportionalWeights: Boolean = false,
) {
    val haptics = rememberSettingsHaptics()
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, option ->
            val text = label(option)
            val weight = if (proportionalWeights) (text.length + 3).toFloat() else 1f
            ToggleButton(
                checked = option == selected,
                onCheckedChange = {
                    if (option != selected) {
                        haptics.play(SettingsHaptic.Segment)
                        onSelect(option)
                    }
                },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(weight),
            ) {
                Text(
                    text,
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                )
            }
        }
    }
}

@Composable
internal fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    position: CardPosition,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    badgeColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    badgeIconColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val haptics = rememberSettingsHaptics()
    val press = remember { MutableInteractionSource() }
    Surface(
        color = containerColor,
        shape = cardShape(position),
        border = amoledCardBorder(),
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.rowPressScale(press) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (enabled) {
                        Modifier.clickable(
                            interactionSource = press,
                            indication = LocalIndication.current,
                            onClick = {
                                haptics.play(SettingsHaptic.Tap)
                                onClick()
                            },
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = ROW_PAD_H, vertical = 12.dp)
                .alpha(if (enabled) 1f else 0.72f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(ICON_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = badgeIconColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingText != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showChevron) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun SettingsInfoRow(
    icon: ImageVector,
    title: String,
    trailingText: String,
    position: CardPosition,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    badgeColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    badgeIconColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        color = containerColor,
        shape = cardShape(position),
        border = amoledCardBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ROW_PAD_H, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(ICON_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = badgeIconColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ThemeModeStrip(
    selected: DarkMode,
    onSelect: (DarkMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberSettingsHaptics()
    val entries = listOf(
        Triple(DarkMode.SYSTEM, "Auto", Icons.Rounded.BrightnessAuto),
        Triple(DarkMode.LIGHT, "Light", Icons.Rounded.LightMode),
        Triple(DarkMode.DARK, "Dark", Icons.Rounded.DarkMode),
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        entries.forEachIndexed { i, (mode, label, icon) ->
            ToggleButton(
                checked = selected == mode,
                onCheckedChange = {
                    if (selected != mode) {
                        haptics.play(SettingsHaptic.Segment)
                        onSelect(mode)
                    }
                },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
    }
}

internal data class PaletteOption<T>(
    val id: T,
    val name: String,
    val scheme: ColorScheme,
)

@Composable
internal fun <T> PaletteSwatchStrip(
    options: List<PaletteOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(options, key = { it.name }) { option ->
            PaletteSwatch(
                name = option.name,
                scheme = option.scheme,
                selected = option.id == selected,
                onClick = { onSelect(option.id) },
            )
        }
    }
}

@Composable
private fun PaletteSwatch(
    name: String,
    scheme: ColorScheme,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val haptics = rememberSettingsHaptics()
    val shape = swatchStateMorph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided, selected)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(50.dp)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        0f to scheme.primary,
                        0.5f to scheme.tertiary,
                        1f to scheme.secondary,
                    )
                )
                .clickable(role = Role.RadioButton) {
                    if (!selected) haptics.play(SettingsHaptic.Segment)
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.animation.AnimatedVisibility(selected, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SuiteFooter(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun IconBadge(icon: ImageVector, active: Boolean) {
    val bg by animateColorAsState(
        if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "badgeBg",
    )
    val tint by animateColorAsState(
        if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "badgeTint",
    )
    Box(
        modifier = Modifier
            .size(ICON_BADGE_SIZE)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Modifier.rowPressScale(interaction: InteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "rowPress",
    )
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

private class SwatchMorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress.coerceIn(0f, 1f), Path())
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

@Composable
private fun swatchStateMorph(off: RoundedPolygon, on: RoundedPolygon, isOn: Boolean): Shape {
    val morph = remember(off, on) { Morph(off, on) }
    val progress by animateFloatAsState(
        if (isOn) 1f else 0f,
        MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "swatchMorph",
    )
    return remember(morph, progress) { SwatchMorphShape(morph, progress) }
}

internal enum class SettingsHaptic { Tap, ToggleOn, ToggleOff, Segment }

internal class SettingsHaptics(private val view: View) {
    private val vibrator: Vibrator? = view.context.settingsVibrator()
    private var lastTickElapsedMs: Long = 0L

    fun play(haptic: SettingsHaptic) {
        val now = SystemClock.elapsedRealtime()
        val minGap = when (haptic) {
            SettingsHaptic.Segment -> 28L
            SettingsHaptic.Tap -> 18L
            else -> 0L
        }
        if (minGap > 0L && now - lastTickElapsedMs < minGap) return
        lastTickElapsedMs = now

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && playComposition(haptic)) return
        view.performHapticFeedback(fallbackConstant(haptic))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun playComposition(haptic: SettingsHaptic): Boolean {
        val vibrator = vibrator ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !touchFeedbackEnabled()) return true
        val (primitive, scale) = when (haptic) {
            SettingsHaptic.Segment -> Composition.PRIMITIVE_TICK to 0.22f
            SettingsHaptic.Tap -> Composition.PRIMITIVE_TICK to 0.40f
            SettingsHaptic.ToggleOn -> Composition.PRIMITIVE_CLICK to 0.56f
            SettingsHaptic.ToggleOff -> Composition.PRIMITIVE_TICK to 0.30f
        }
        if (!vibrator.areAllPrimitivesSupported(primitive)) return false
        val effect = VibrationEffect.startComposition().addPrimitive(primitive, scale).compose()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect)
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun touchFeedbackEnabled(): Boolean =
        @Suppress("DEPRECATION")
        Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    private fun fallbackConstant(haptic: SettingsHaptic): Int = when (haptic) {
        SettingsHaptic.Tap -> HapticFeedbackConstants.CLOCK_TICK
        SettingsHaptic.ToggleOn -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_ON
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
        SettingsHaptic.ToggleOff -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        SettingsHaptic.Segment -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
    }
}

private fun Context.settingsVibrator(): Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }?.takeIf { it.hasVibrator() }

@Composable
internal fun rememberSettingsHaptics(): SettingsHaptics {
    val view = LocalView.current
    return remember(view) { SettingsHaptics(view) }
}

private val OUTER_CORNER = 24.dp
private val INNER_CORNER = 4.dp
private val CARD_GAP = 2.dp
private val ROW_PAD_H = 14.dp
private val ICON_BADGE_SIZE = 36.dp
