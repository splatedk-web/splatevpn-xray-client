package com.danieldk.splatevpn.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import com.danieldk.splatevpn.data.UpdateDownloadState
import com.danieldk.splatevpn.data.UpdateInfo
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.MarkdownContent
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.components.tactileClickable
import com.danieldk.splatevpn.data.UpdateApkIssue
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors

@Composable
fun UpdateDialog(
    viewModel: MainViewModel,
    updateInfo: UpdateInfo,
    onDismiss: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val downloadState by viewModel.updateDownloadState.collectAsState()
    var isChangelogExpanded by remember { mutableStateOf(false) }
    val language by viewModel.appLanguage.collectAsState()
    val targetLanguage = com.danieldk.splatevpn.ui.theme.appLocale(language, java.util.Locale.getDefault()).language
    val resources = com.danieldk.splatevpn.ui.theme.LocalAppResources.current
    var translatedNotes by remember(updateInfo.changelog, targetLanguage) { mutableStateOf<String?>(null) }
    var translating by remember(updateInfo.changelog, targetLanguage) { mutableStateOf(false) }
    var translationFailed by remember(updateInfo.changelog, targetLanguage) { mutableStateOf(false) }
    var showOriginal by remember(updateInfo.changelog, targetLanguage) { mutableStateOf(false) }
    LaunchedEffect(updateInfo.changelog, targetLanguage) {
        if (targetLanguage != "ru" && updateInfo.changelog.any { it in 'А'..'я' || it == 'ё' || it == 'Ё' }) {
            translating = true
            try {
                translatedNotes = viewModel.translateReleaseNotes(updateInfo.changelog, targetLanguage)
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                translationFailed = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                translationFailed = true
            } finally {
                translating = false
            }
        }
    }

    val animationsEnabled = com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings.current.animationsEnabled

    Dialog(
        onDismissRequest = {
            if (downloadState !is UpdateDownloadState.Downloading) {
                viewModel.cancelUpdateDownload()
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnClickOutside = downloadState !is UpdateDownloadState.Downloading,
            dismissOnBackPress = downloadState !is UpdateDownloadState.Downloading,
            usePlatformDefaultWidth = false
        )
    ) {
        com.danieldk.splatevpn.ui.components.rememberAndApplyPopupWindowBlur(blurBehind = true, backgroundBlur = false)
        CompositionLocalProvider(
            LocalContentColor provides colors.textPrimary
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background.copy(alpha = 0.70f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = downloadState !is UpdateDownloadState.Downloading,
                        onClick = {
                            viewModel.cancelUpdateDownload()
                            onDismiss()
                        }
                    )
                    .systemBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { /* Intercept clicks inside update dialog content */ }
                    )
                    .liquidGlass(
                        cornerRadius = 24,
                        specularSheen = true,
                        borderAlpha = 0.85f
                    )
                    .padding(22.dp)
            ) {
                Column {
                    // — Header —
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(colors.accentCyan.copy(alpha = 0.15f))
                                .border(1.dp, colors.accentCyan.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            val spinState = if (animationsEnabled && downloadState is UpdateDownloadState.Downloading) {
                                val infiniteTransition = rememberInfiniteTransition(label = "icon_spin")
                                infiniteTransition.animateFloat(
                                    initialValue = 0f,
                                    targetValue = 360f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(2000, easing = LinearEasing),
                                        repeatMode = RepeatMode.Restart
                                    ),
                                    label = "spin"
                                )
                            } else {
                                rememberUpdatedState(0f)
                            }
                            Icon(
                                imageVector = Icons.Default.SystemUpdate,
                                contentDescription = null,
                                tint = colors.accentCyan,
                                modifier = Modifier
                                    .size(24.dp)
                                    .graphicsLayer {
                                        if (downloadState is UpdateDownloadState.Downloading) {
                                            rotationZ = spinState.value
                                        }
                                    }
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.updateAvailableTitle,
                                color = colors.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.accentCyan.copy(alpha = 0.15f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "v${updateInfo.version}",
                                        color = colors.accentCyan,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.accentEmerald.copy(alpha = 0.15f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Release",
                                        color = colors.accentEmerald,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                        // Close button only when not downloading
                        if (downloadState !is UpdateDownloadState.Downloading) {
                            IconButton(
                                onClick = {
                                    viewModel.cancelUpdateDownload()
                                    onDismiss()
                                },
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceElevated)
                                    .tactileClickable(targetScale = 0.90f) {
                                        viewModel.cancelUpdateDownload()
                                        onDismiss()
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = strings.close,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // — Rich Markdown Changelog Section with Scroll Guidance —
                    if (updateInfo.changelog.isNotBlank()) {
                        if (translating || translationFailed) {
                            Text(resources.getString(if (translating) com.danieldk.splatevpn.R.string.release_translating
                                else com.danieldk.splatevpn.R.string.release_translation_failed),
                                style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                        if (translatedNotes != null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(resources.getString(com.danieldk.splatevpn.R.string.release_machine_translation),
                                    style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                TextButton(onClick = { showOriginal = !showOriginal }) {
                                    Text(resources.getString(if (showOriginal) com.danieldk.splatevpn.R.string.release_translated
                                        else com.danieldk.splatevpn.R.string.release_original))
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Article,
                                    contentDescription = null,
                                    tint = colors.accentCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = strings.updateChangelog.uppercase(),
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 0.8.sp
                                )
                            }

                            // Expand / Collapse Notes toggle
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceElevated)
                                    .clickable { isChangelogExpanded = !isChangelogExpanded }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (isChangelogExpanded) strings.updateCollapseNotes else strings.updateExpandNotes,
                                    color = colors.accentCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Icon(
                                    imageVector = if (isChangelogExpanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                                    contentDescription = null,
                                    tint = colors.accentCyan,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }

                        val changelogScrollState = rememberScrollState()
                        val changelogMaxHeight by animateDpAsState(
                            targetValue = if (isChangelogExpanded) 340.dp else 190.dp,
                            animationSpec = tween(280, easing = FastOutSlowInEasing),
                            label = "changelog_max_height"
                        )
                        val coroutineScope = rememberCoroutineScope()
                        val density = LocalDensity.current

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = changelogMaxHeight)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (colors.isDark) colors.surface.copy(alpha = 0.75f)
                                    else colors.surfaceElevated.copy(alpha = 0.95f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = colors.glassBorderLight.copy(alpha = 0.35f),
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .padding(12.dp)
                        ) {
                            // Scrollable rendered Markdown
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(changelogScrollState)
                                    .padding(end = 8.dp)
                            ) {
                                MarkdownContent(markdown = if (showOriginal) updateInfo.changelog else translatedNotes ?: updateInfo.changelog)
                            }

                            // Dynamic Visible Scrollbar Track with accurate full-range travel
                            val canScroll = changelogScrollState.maxValue > 0
                            if (canScroll) {
                                val scrollFraction = (changelogScrollState.value.toFloat() / changelogScrollState.maxValue.toFloat()).coerceIn(0f, 1f)
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .fillMaxHeight()
                                        .width(3.5.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(colors.glassBorderLight.copy(alpha = 0.18f))
                                ) {
                                    val trackHeight = maxHeight
                                    val minThumb = 24.dp.coerceAtMost(trackHeight)
                                    val thumbHeight = (trackHeight * 0.30f).coerceIn(minThumb, trackHeight)
                                    val maxTravel = (trackHeight - thumbHeight).coerceAtLeast(0.dp)
                                    val thumbOffset = maxTravel * scrollFraction

                                    Box(
                                        modifier = Modifier
                                            .offset(y = thumbOffset)
                                            .height(thumbHeight)
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(
                                                        colors.accentCyan.copy(alpha = 0.95f),
                                                        colors.accentCyan.copy(alpha = 0.70f)
                                                    )
                                                )
                                            )
                                    )
                                }
                            }

                            // Interactive Bouncing Scroll Hint (Disappears when scrolled down, click to scroll)
                            val showScrollHint = canScroll && changelogScrollState.value < 20
                            val hintAlpha by animateFloatAsState(
                                targetValue = if (showScrollHint) 1f else 0f,
                                animationSpec = tween(250),
                                label = "hint_alpha"
                            )
                            if (hintAlpha > 0.01f) {
                                val bounceYState = if (animationsEnabled) {
                                    val hintPulse = rememberInfiniteTransition(label = "hint_pulse")
                                    hintPulse.animateFloat(
                                        initialValue = 0f,
                                        targetValue = 4f,
                                        animationSpec = infiniteRepeatable(
                                            animation = tween(700, easing = FastOutSlowInEasing),
                                            repeatMode = RepeatMode.Reverse
                                        ),
                                        label = "bounce"
                                    )
                                } else {
                                    rememberUpdatedState(0f)
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 2.dp)
                                        .graphicsLayer { translationY = bounceYState.value.dp.toPx() }
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    colors.backgroundDeep.copy(alpha = 0.95f),
                                                    colors.surfaceElevated.copy(alpha = 0.95f)
                                                )
                                            )
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = colors.accentCyan.copy(alpha = 0.45f * hintAlpha),
                                            shape = RoundedCornerShape(20.dp)
                                        )
                                        .clickable {
                                            coroutineScope.launch {
                                                changelogScrollState.animateScrollTo(
                                                    (changelogScrollState.value + 280).coerceAtMost(changelogScrollState.maxValue)
                                                )
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = strings.updateScrollHint,
                                            color = colors.accentCyan.copy(alpha = hintAlpha),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    // — Progress / status area —
                    AnimatedContent(
                        targetState = downloadState,
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
                        contentKey = { state ->
                            when (state) {
                                is UpdateDownloadState.Idle -> 0
                                is UpdateDownloadState.Downloading -> 1
                                is UpdateDownloadState.Completed -> 2
                                is UpdateDownloadState.Error -> 3
                            }
                        },
                        label = "download_state"
                    ) { state ->
                        when (state) {
                            is UpdateDownloadState.Idle -> {
                                // Nothing to show in idle
                            }
                            is UpdateDownloadState.Downloading -> {
                                val currentDownloading = (downloadState as? UpdateDownloadState.Downloading) ?: state
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = strings.updateDownloading,
                                            color = colors.accentCyan,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        if (currentDownloading.progress >= 0f) {
                                            Text(
                                                text = "${(currentDownloading.progress * 100).toInt()}%  " +
                                                        formatBytes(currentDownloading.downloadedBytes) +
                                                        if (currentDownloading.totalBytes > 0) " / ${formatBytes(currentDownloading.totalBytes)}" else "",
                                                color = colors.textSecondary,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                    val progressAnim by animateFloatAsState(
                                        targetValue = if (currentDownloading.progress >= 0f) currentDownloading.progress else 0f,
                                        animationSpec = tween(180, easing = LinearEasing),
                                        label = "progress_anim"
                                    )
                                    if (currentDownloading.progress >= 0f) {
                                        LinearProgressIndicator(
                                            progress = { progressAnim },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(2.5.dp)),
                                            color = colors.accentCyan,
                                            trackColor = colors.accentCyan.copy(alpha = 0.2f),
                                            strokeCap = StrokeCap.Round
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(2.5.dp)),
                                            color = colors.accentCyan,
                                            trackColor = colors.accentCyan.copy(alpha = 0.2f),
                                            strokeCap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                            is UpdateDownloadState.Completed -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.accentEmerald.copy(alpha = 0.1f))
                                        .border(1.dp, colors.accentEmerald.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                                        .padding(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = colors.accentEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = strings.updateDownloaded,
                                        color = colors.accentEmerald,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            is UpdateDownloadState.Error -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.accentCrimson.copy(alpha = 0.1f))
                                        .border(1.dp, colors.accentCrimson.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                                        .padding(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = colors.accentCrimson,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = state.updateMessage(strings),
                                        color = colors.accentCrimson,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    if (downloadState is UpdateDownloadState.Error) {
                        TextButton(onClick = { viewModel.openUpdateRelease(updateInfo) }, modifier = Modifier.fillMaxWidth()) {
                            Text(strings.localized("Открыть релиз на GitHub", "Open release on GitHub"))
                        }
                    }

                    // — Action buttons —
                    when (downloadState) {
                        is UpdateDownloadState.Idle, is UpdateDownloadState.Error -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Later button
                                OutlinedButton(
                                    onClick = onDismiss,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = colors.textSecondary
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp, colors.borderSubtle
                                    )
                                ) {
                                    Text(
                                        text = strings.cancel,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                // Download & Install button
                                Button(
                                    onClick = { viewModel.startUpdateDownload() },
                                    modifier = Modifier.weight(2f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accentCyan,
                                        contentColor = LocalAppThemeColors.current.onAccent
                                    )
                                ) {
                                    Icon(
                                        imageVector = if (downloadState is UpdateDownloadState.Error)
                                            Icons.Default.Refresh else Icons.Default.Download,
                                        contentDescription = null,
                                        tint = LocalAppThemeColors.current.onAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (downloadState is UpdateDownloadState.Error)
                                            strings.updateRetry else strings.updateDownloadAndInstall,
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = LocalAppThemeColors.current.onAccent
                                    )
                                }
                            }
                        }
                        is UpdateDownloadState.Downloading -> {
                            // Cancel download
                            OutlinedButton(
                                onClick = { viewModel.cancelUpdateDownload() },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = colors.accentCrimson
                                ),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp, colors.accentCrimson.copy(alpha = 0.4f)
                                )
                            ) {
                                Text(
                                    text = strings.cancel,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        is UpdateDownloadState.Completed -> {
                            Button(
                                onClick = {
                                    viewModel.installDownloadedUpdate()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accentEmerald,
                                    contentColor = LocalAppThemeColors.current.onAccent
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.InstallMobile,
                                    contentDescription = null,
                                    tint = LocalAppThemeColors.current.onAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = strings.updateInstall,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = LocalAppThemeColors.current.onAccent
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    val updateContext = androidx.compose.ui.platform.LocalContext.current
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .tactileClickable(targetScale = 0.97f) {
                                runCatching {
                                    updateContext.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(com.danieldk.splatevpn.SplateConstants.TELEGRAM_CHANNEL_URL)
                                        )
                                    )
                                }
                            }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            tint = colors.accentCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = strings.localized("Новости релизов в Telegram @splatevpn", "Release news on Telegram @splatevpn"),
                            color = colors.accentCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    }
}


internal fun UpdateDownloadState.Error.updateMessage(strings: AppStrings): String = when (apkIssue) {
    UpdateApkIssue.INCOMPLETE -> strings.localized("Файл обновления загрузился не полностью.", "The update download is incomplete.")
    UpdateApkIssue.INTEGRITY -> strings.localized("Загруженный файл отличается от файла релиза.", "The downloaded file does not match the release.")
    UpdateApkIssue.UNREADABLE -> strings.localized("Android не смог прочитать APK обновления.", "Android could not read the update APK.")
    UpdateApkIssue.PACKAGE_OR_VERSION -> strings.localized("APK относится к другому приложению или версии.", "The APK is for a different app or version.")
    UpdateApkIssue.SIGNATURE -> strings.localized("Подпись APK не совпадает с установленной версией.", "The APK signature does not match the installed app.")
    null -> message.ifBlank { strings.updateFailed }
}
