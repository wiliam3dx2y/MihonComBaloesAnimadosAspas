package eu.kanade.presentation.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleEditTool
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleUiState
import kotlinx.coroutines.delay
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Crop
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.FormatListNumbered
import mihon.icons.materialsymbols.rounded.KeyboardArrowLeft
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Remove
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

private val BarBackground = Color(0x7A000000)
private val BarBorder = Color(0x33FFFFFF)
private val IconTint = Color(0xEBFFFFFF)
private val DisabledIconTint = Color(0x59FFFFFF)
private val ActiveGreen = Color(0xB316A34A)
private val ActiveBlue = Color(0xCC2563EB)
private val ActiveCyan = Color(0xCC0EA5E9)
private val ActiveAmber = Color(0xCCF59E0B)
private val ActiveRed = Color(0xCCDC2626)

@Composable
fun BubbleNavigationOverlay(
    uiState: BubbleUiState,
    showMenu: Boolean,
    bubbleZoomPercent: Int,
    abovePageIndicator: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onZoomDecrease: () -> Unit,
    onZoomIncrease: () -> Unit,
    onToggleMagnifier: () -> Unit,
    onStartEdit: () -> Unit,
    onSelectEditTool: (BubbleEditTool) -> Unit,
    onUndoEdit: () -> Unit,
    onResetAuto: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit,
) {
    val bottomExtraPadding = if (abovePageIndicator) 30.dp else 10.dp

    Box(modifier = Modifier.fillMaxSize()) {
        // Animated "Loading..." badge when a page is being analyzed for the first time
        AnimatedVisibility(
            visible = uiState.isDetecting && !uiState.isEditing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            BubbleLoadingOverlay(
                bottomPadding = if (showMenu) bottomExtraPadding + 78.dp else bottomExtraPadding + 16.dp,
            )
        }

        // Hint pill at the top while editing bubbles
        AnimatedVisibility(
            visible = uiState.isEditing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp),
        ) {
            val hint = when (uiState.editTool) {
                BubbleEditTool.REORDER -> stringResource(
                    MR.strings.bubble_edit_hint_reorder,
                    uiState.editReorderCount,
                    uiState.totalCount,
                )
                BubbleEditTool.ADD -> stringResource(MR.strings.bubble_edit_hint_add)
                BubbleEditTool.ADJUST -> stringResource(MR.strings.bubble_edit_hint_adjust)
                BubbleEditTool.DELETE -> stringResource(MR.strings.bubble_edit_hint_delete)
            }
            Surface(
                color = BarBackground,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, BarBorder),
            ) {
                Text(
                    text = hint,
                    color = IconTint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        // Bottom controls: edit toolbar when editing, otherwise semi-transparent navigation menu
        if (uiState.isEditing) {
            BubbleEditToolbar(
                uiState = uiState,
                onSelectTool = onSelectEditTool,
                onUndo = onUndoEdit,
                onResetAuto = onResetAuto,
                onCancel = onCancelEdit,
                onSave = onSaveEdit,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = bottomExtraPadding, start = 12.dp, end = 12.dp),
            )
        } else if (showMenu) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = bottomExtraPadding, start = 12.dp, end = 12.dp),
            ) {
                // Main semi-transparent navigation bar: large arrows on left/right, zoom + bubble toggle + edit in center
                Surface(
                    color = BarBackground,
                    shape = RoundedCornerShape(32.dp),
                    border = BorderStroke(1.dp, BarBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        NavArrowButton(
                            icon = MaterialSymbols.Rounded.KeyboardArrowLeft,
                            contentDescription = stringResource(MR.strings.bubble_nav_prev),
                            onClick = onPrevious,
                            onLongClick = onPreviousPage,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InlineZoomControl(
                                zoomPercent = bubbleZoomPercent,
                                onDecrease = onZoomDecrease,
                                onIncrease = onZoomIncrease,
                            )

                            NavIconButton(
                                icon = if (uiState.magnifierVisible) {
                                    SpeechBubbleFilledIcon
                                } else {
                                    SpeechBubbleOutlineIcon
                                },
                                contentDescription = stringResource(MR.strings.bubble_nav_toggle_magnifier),
                                enabled = uiState.totalCount > 0,
                                highlightColor = if (uiState.magnifierVisible) ActiveBlue else null,
                                onClick = onToggleMagnifier,
                            )

                            NavIconButton(
                                icon = MaterialSymbols.Rounded.Edit,
                                contentDescription = stringResource(MR.strings.bubble_nav_edit),
                                enabled = !uiState.isDetecting,
                                highlightColor = if (uiState.hasCustomEdits) ActiveAmber else null,
                                onClick = onStartEdit,
                            )
                        }

                        NavArrowButton(
                            icon = MaterialSymbols.Rounded.KeyboardArrowRight,
                            contentDescription = stringResource(MR.strings.bubble_nav_next),
                            onClick = onNext,
                            onLongClick = onNextPage,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineZoomControl(
    zoomPercent: Int,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    val canDecrease = zoomPercent > 150
    val canIncrease = zoomPercent < 400
    val label = if (zoomPercent % 100 == 0) {
        "${zoomPercent / 100}x"
    } else {
        "%.1fx".format(zoomPercent / 100f)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0x26FFFFFF))
            .padding(horizontal = 3.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = canDecrease, onClick = onDecrease),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Remove,
                contentDescription = stringResource(MR.strings.bubble_zoom_decrease),
                tint = if (canDecrease) IconTint else DisabledIconTint,
                modifier = Modifier.size(20.dp),
            )
        }

        Text(
            text = label,
            color = IconTint,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = canIncrease, onClick = onIncrease),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Add,
                contentDescription = stringResource(MR.strings.bubble_zoom_increase),
                tint = if (canIncrease) IconTint else DisabledIconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun BubbleLoadingOverlay(bottomPadding: Dp) {
    var dotCount by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(320L)
            dotCount = (dotCount % 3) + 1
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "bubbleLoading")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "loadingPulse",
    )

    val baseWord = stringResource(MR.strings.bubble_loading_page)
    val dots = ".".repeat(dotCount)

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = BarBackground,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, BarBorder),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = bottomPadding)
                .alpha(pulseAlpha),
        ) {
            Text(
                text = "$baseWord$dots",
                color = IconTint,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .widthIn(min = 96.dp)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun BubbleEditToolbar(
    uiState: BubbleUiState,
    onSelectTool: (BubbleEditTool) -> Unit,
    onUndo: () -> Unit,
    onResetAuto: () -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = BarBackground,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, BarBorder),
        modifier = modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = {},
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            // Row 1: edit tools
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                ToolChip(
                    icon = MaterialSymbols.Rounded.FormatListNumbered,
                    label = stringResource(MR.strings.bubble_edit_tool_order),
                    selected = uiState.editTool == BubbleEditTool.REORDER,
                    selectedColor = ActiveBlue,
                    onClick = { onSelectTool(BubbleEditTool.REORDER) },
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Add,
                    label = stringResource(MR.strings.bubble_edit_tool_add),
                    selected = uiState.editTool == BubbleEditTool.ADD,
                    selectedColor = ActiveAmber,
                    onClick = { onSelectTool(BubbleEditTool.ADD) },
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Crop,
                    label = stringResource(MR.strings.bubble_edit_tool_adjust),
                    selected = uiState.editTool == BubbleEditTool.ADJUST,
                    selectedColor = ActiveCyan,
                    onClick = { onSelectTool(BubbleEditTool.ADJUST) },
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Delete,
                    label = stringResource(MR.strings.bubble_edit_tool_delete),
                    selected = uiState.editTool == BubbleEditTool.DELETE,
                    selectedColor = ActiveRed,
                    onClick = { onSelectTool(BubbleEditTool.DELETE) },
                )
            }

            // Row 2: actions
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                ToolChip(
                    icon = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                    label = stringResource(MR.strings.bubble_edit_undo),
                    selected = false,
                    enabled = uiState.editCanUndo,
                    selectedColor = Color.Transparent,
                    onClick = onUndo,
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Refresh,
                    label = stringResource(MR.strings.bubble_edit_reset),
                    selected = false,
                    enabled = !uiState.isDetecting,
                    selectedColor = Color.Transparent,
                    onClick = onResetAuto,
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Close,
                    label = stringResource(MR.strings.action_cancel),
                    selected = false,
                    selectedColor = Color.Transparent,
                    onClick = onCancel,
                )
                ToolChip(
                    icon = MaterialSymbols.Rounded.Check,
                    label = stringResource(MR.strings.action_save),
                    selected = true,
                    selectedColor = ActiveGreen,
                    onClick = onSave,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NavArrowButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(Color(0x26FFFFFF))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = IconTint,
            modifier = Modifier.size(32.dp),
        )
    }
}

@Composable
private fun NavIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    highlightColor: Color? = null,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(highlightColor ?: Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) IconTint else DisabledIconTint,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun ToolChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    selectedColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) selectedColor else Color(0x26FFFFFF))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) IconTint else DisabledIconTint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = if (enabled) IconTint else DisabledIconTint,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** Filled speech bubble vector icon used when bubble zoom is active. */
private val SpeechBubbleFilledIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "SpeechBubbleFilled",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(20f, 3f)
            horizontalLineTo(4f)
            curveTo(2.9f, 3f, 2f, 3.9f, 2f, 5f)
            verticalLineTo(21f)
            lineTo(6f, 17f)
            horizontalLineTo(20f)
            curveTo(21.1f, 17f, 22f, 16.1f, 22f, 15f)
            verticalLineTo(5f)
            curveTo(22f, 3.9f, 21.1f, 3f, 20f, 3f)
            close()
        }
    }.build()
}

/** Outlined speech bubble vector icon used when bubble zoom is hidden/paused. */
private val SpeechBubbleOutlineIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "SpeechBubbleOutline",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(20f, 4f)
            horizontalLineTo(4f)
            curveTo(3.45f, 4f, 3f, 4.45f, 3f, 5f)
            verticalLineTo(19.5f)
            lineTo(6.5f, 16.5f)
            horizontalLineTo(20f)
            curveTo(20.55f, 16.5f, 21f, 16.05f, 21f, 15.5f)
            verticalLineTo(5f)
            curveTo(21f, 4.45f, 20.55f, 4f, 20f, 4f)
            close()
        }
    }.build()
}
