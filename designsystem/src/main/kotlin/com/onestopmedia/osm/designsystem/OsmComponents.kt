package com.onestopmedia.osm.designsystem

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MediaRating
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.RatingSource
import com.onestopmedia.osm.core.network.OsmImageCacheKey

@Composable
fun OsmShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shift by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerOffset",
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        OsmTokens.Surface,
                        OsmTokens.SurfaceRaised,
                        OsmTokens.Surface,
                    ),
                    start = Offset(shift, 0f),
                    end = Offset(shift + 300f, 300f),
                ),
            ),
    )
}

@Composable
fun OsmBrandReelIcon(
    size: Dp = 44.dp,
    tint: Color = LocalOsmTheme.current.accent,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(
                Brush.linearGradient(
                    colors = listOf(tint.copy(alpha = 0.28f), OsmTokens.EmeraldDeep.copy(alpha = 0.45f)),
                ),
            )
            .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(size * 0.28f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayCircleFilled,
            contentDescription = "OSM",
            tint = tint,
            modifier = Modifier.size(size * 0.62f),
        )
    }
}

@Composable
fun OsmSectionHeader(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val accent = LocalOsmTheme.current.accent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = OsmTokens.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = OsmTokens.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (actionLabel != null && onActionClick != null) {
            TextButton(onClick = onActionClick) {
                Text(actionLabel, color = accent, style = MaterialTheme.typography.labelLarge)
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private val CardShape14 = RoundedCornerShape(14.dp)
private val CardShape16 = RoundedCornerShape(16.dp)
private val BadgeShape8 = RoundedCornerShape(8.dp)
private val PosterRatingsScrim = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to Color.Transparent,
        0.35f to Color.Black.copy(alpha = 0.56f),
        1.0f to Color.Black.copy(alpha = 0.88f),
    ),
)
private val ResumeBottomScrim = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
)
private val LibraryBottomScrim = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to Color.Transparent,
        0.45f to Color.Black.copy(alpha = 0.14f),
        1.0f to Color.Black.copy(alpha = 0.78f),
    ),
)
private val LibraryFallbackBrush = Brush.linearGradient(
    colors = listOf(OsmTokens.SurfaceRaised, OsmTokens.Surface),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OsmPosterCard(
    item: MediaItem,
    imageUrl: String?,
    scope: OsmPreferenceScope,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 122.dp,
    aspectRatio: Float = 2f / 3f,
    badgeText: String? = null,
) {
    val accent = LocalOsmTheme.current.accent
    val ratings = remember(
        item.doubanRating,
        item.imdbRating,
        item.tmdbRating,
        item.communityRating,
        item.criticRating,
    ) { item.ratings }
    val showProgress = item.playbackProgressFraction > 0.01f && item.userData?.played != true

    Column(
        modifier = modifier
            .width(width)
            .clip(CardShape14)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(CardShape14)
                .border(0.8.dp, OsmTokens.Hairline, CardShape14),
        ) {
            OsmRemoteImage(
                url = imageUrl,
                scope = scope,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                maxSizePx = 360,
            )
            val unplayed = item.userData?.unplayedItemCount
            val label = badgeText ?: when {
                item.userData?.played == true -> "已看"
                unplayed != null && unplayed > 0 -> "$unplayed"
                else -> null
            }
            if (label != null) {
                Surface(
                    color = accent.copy(alpha = 0.90f),
                    shape = BadgeShape8,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                ) {
                    Text(
                        text = label,
                        color = Color(0xFF061B17),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (ratings.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(PosterRatingsScrim)
                        .padding(
                            start = 6.dp,
                            end = 6.dp,
                            top = 12.dp,
                            bottom = if (showProgress) 7.dp else 5.dp,
                        ),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ratings.forEach { rating ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                            ) {
                                OsmRatingBadgeIcon(source = rating.source, iconHeight = 10.dp)
                                Text(
                                    text = rating.text,
                                    color = Color.White,
                                    fontSize = 9.5.sp,
                                    lineHeight = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
            if (showProgress) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(item.playbackProgressFraction)
                            .background(accent),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = OsmTokens.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = remember(item.productionYear, item.episodeCodeLabel, item.type, item.childCount) {
            buildList {
                item.productionYear?.let { add(it.toString()) }
                item.episodeCodeLabel?.let { add(it) }
                if (item.type.equals("Series", ignoreCase = true) && (item.childCount ?: 0) > 0) {
                    add("${item.childCount} 季")
                }
            }.joinToString(" · ")
        }
        if (sub.isNotBlank()) {
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = OsmTokens.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun OsmResumeCard(
    item: MediaItem,
    imageUrl: String?,
    scope: OsmPreferenceScope,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 232.dp,
) {
    val accent = LocalOsmTheme.current.accent
    Column(
        modifier = modifier
            .width(width)
            .clip(CardShape16)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(CardShape16)
                .border(0.8.dp, OsmTokens.Hairline, CardShape16),
        ) {
            OsmRemoteImage(
                url = imageUrl,
                scope = scope,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                maxSizePx = 480,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ResumeBottomScrim),
            )
            Surface(
                color = accent.copy(alpha = 0.9f),
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续播放",
                        tint = Color(0xFF041914),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp),
            ) {
                val title = item.seriesName?.takeIf { it.isNotBlank() } ?: item.name
                val subtitle = listOfNotNull(item.episodeCodeLabel, if (item.seriesName != null) item.name else null)
                    .joinToString(" · ")
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = OsmTokens.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .background(Color.White.copy(alpha = 0.18f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(item.playbackProgressFraction.coerceAtLeast(0.03f))
                        .background(accent),
                )
            }
        }
    }
}

/**
 * 16:9 Media Library banner cover card (aligned with `osm-ios`'s `OSMLibraryCard`).
 * Loads the server `Primary` cover image via `OsmRemoteImage`, overlays a soft bottom gradient
 * scrim with library name & item count, and gracefully falls back to a gradient + icon card
 * when cover artwork is absent or fails to load.
 */
@Composable
fun OsmLibraryCard(
    library: MediaItem,
    imageUrl: String?,
    scope: OsmPreferenceScope,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    showItemCountBadge: Boolean = true,
    countOverride: Int? = null,
    maxSizePx: Int = 640,
) {
    val accent = LocalOsmTheme.current.accent
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val ct = library.collectionType?.lowercase().orEmpty()
    val icon = when {
        library.isLibraryGroup -> Icons.Rounded.CollectionsBookmark
        ct == "movies" -> Icons.Rounded.Movie
        ct == "tvshows" -> Icons.Rounded.Tv
        ct == "music" -> Icons.Rounded.LibraryMusic
        ct == "photos" -> Icons.Rounded.PhotoLibrary
        ct == "homevideos" -> Icons.Rounded.VideoLibrary
        ct == "boxsets" -> Icons.Rounded.FolderCopy
        else -> Icons.Rounded.VideoLibrary
    }
    val itemCount = (countOverride ?: library.childCount ?: library.recursiveItemCount)?.takeIf { it > 0 }
    val countLabel = if (showItemCountBadge && itemCount != null) {
        if (ct == "photos") "$itemCount 张照片" else "$itemCount 项"
    } else {
        null
    }

    Box(
        modifier = modifier
            .aspectRatio(16f / 9f)
            .clip(shape)
            .border(0.8.dp, OsmTokens.Hairline, shape)
            .clickable(onClick = onClick),
    ) {
        OsmRemoteImage(
            url = imageUrl,
            scope = scope,
            contentDescription = library.name,
            modifier = Modifier.fillMaxSize(),
            maxSizePx = maxSizePx,
            fallback = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(LibraryFallbackBrush),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent.copy(alpha = 0.82f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(28.dp),
                    )
                }
            },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LibraryBottomScrim),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = library.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (countLabel != null) {
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Renders all 4 rating source icons (Douban, IMDb, TMDb, Fresh/Rotten Tomato) at a strictly
 * identical height (`iconHeight`), matching Web `MediaRatings.vue` / `MediaExternalLinks.vue`.
 */
@Composable
fun OsmRatingBadgeIcon(
    source: RatingSource,
    iconHeight: Dp = 16.dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val corner = remember(iconHeight) { RoundedCornerShape((iconHeight * 0.22f).coerceAtLeast(2.dp)) }
    when (source) {
        RatingSource.Douban -> {
            val fontSizeSp = with(density) { (iconHeight * 0.66f).toSp() }
            Box(
                modifier = modifier
                    .size(iconHeight)
                    .clip(corner)
                    .background(Color(0xFF00A86B)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "豆",
                    color = Color.White,
                    fontWeight = FontWeight.Black,
                    fontSize = fontSizeSp,
                    lineHeight = fontSizeSp,
                    style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        RatingSource.Imdb -> {
            val fontSizeSp = with(density) { (iconHeight * 0.56f).toSp() }
            Box(
                modifier = modifier
                    .height(iconHeight)
                    .width(iconHeight * 1.65f)
                    .clip(corner)
                    .background(Color(0xFFF5C518)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "IMDb",
                    color = Color(0xFF171717),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = fontSizeSp,
                    lineHeight = fontSizeSp,
                    letterSpacing = (-0.3).sp,
                    style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        RatingSource.Tmdb -> Image(
            painter = painterResource(R.drawable.ic_rating_tmdb),
            contentDescription = source.label,
            contentScale = ContentScale.Fit,
            modifier = modifier.height(iconHeight),
        )
        RatingSource.FreshTomato -> Image(
            painter = painterResource(R.drawable.ic_rating_fresh_tomato),
            contentDescription = source.label,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(iconHeight),
        )
        RatingSource.RottenTomato -> Image(
            painter = painterResource(R.drawable.ic_rating_rotten_tomato),
            contentDescription = source.label,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(iconHeight),
        )
    }
}

@Composable
fun OsmRatingChip(rating: MediaRating, modifier: Modifier = Modifier) {
    Surface(
        color = OsmTokens.SurfaceRaised.copy(alpha = 0.85f),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(0.8.dp, OsmTokens.Hairline),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            OsmRatingBadgeIcon(source = rating.source, iconHeight = 16.dp)
            Text(
                text = rating.text,
                color = OsmTokens.TextPrimary,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Web-aligned title Logo renderer (`DetailTitle.vue` / `HomeHero.vue` / `Player.vue`).
 * Keeps fallback text visible while the logo image is decoding to prevent layout flicker,
 * then smoothly swaps to the logo (or displays logo + `inlineText` when `keepText == true`).
 */
@Composable
fun OsmTitleLogo(
    logoUrl: String?,
    title: String,
    scope: OsmPreferenceScope,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    textColor: Color = Color.White,
    maxLogoHeight: Dp = 52.dp,
    maxLogoWidth: Dp = 240.dp,
    keepText: Boolean = false,
    inlineText: String? = null,
    maxLines: Int = 2,
) {
    val context = LocalContext.current
    val imageLoader = remember(context) { OsmImageLoaderFactory.get(context) }

    if (logoUrl.isNullOrBlank()) {
        Text(
            text = title,
            style = textStyle,
            color = textColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    var logoLoaded by remember(logoUrl) { mutableStateOf(false) }
    var logoFailed by remember(logoUrl) { mutableStateOf(false) }

    val cacheKey = remember(logoUrl, scope) { OsmImageCacheKey.make(logoUrl, scope) }
    val request = remember(logoUrl, cacheKey) {
        ImageRequest.Builder(context)
            .data(logoUrl)
            .apply {
                if (cacheKey != null) {
                    memoryCacheKey(cacheKey)
                    diskCacheKey(cacheKey)
                } else {
                    memoryCachePolicy(CachePolicy.DISABLED)
                    diskCachePolicy(CachePolicy.DISABLED)
                }
                size(720, 360)
                precision(Precision.INEXACT)
            }
            .crossfade(140)
            .build()
    }

    if (logoFailed) {
        Text(
            text = title,
            style = textStyle,
            color = textColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    if (keepText) {
        Box(modifier = modifier, contentAlignment = Alignment.CenterStart) {
            if (!logoLoaded) {
                Text(
                    text = title,
                    style = textStyle,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.alpha(if (logoLoaded) 1f else 0f),
            ) {
                AsyncImage(
                    model = request,
                    imageLoader = imageLoader,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    onSuccess = { logoLoaded = true },
                    onError = { logoFailed = true },
                    modifier = Modifier
                        .heightIn(max = maxLogoHeight)
                        .widthIn(max = maxLogoWidth),
                )
                val trailing = inlineText?.takeIf { it.isNotBlank() } ?: title
                Text(
                    text = trailing,
                    style = textStyle,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.CenterStart) {
            if (!logoLoaded) {
                Text(
                    text = title,
                    style = textStyle,
                    color = textColor,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onSuccess = { logoLoaded = true },
                onError = { logoFailed = true },
                modifier = Modifier
                    .heightIn(max = maxLogoHeight)
                    .widthIn(max = maxLogoWidth)
                    .alpha(if (logoLoaded) 1f else 0f),
            )
        }
    }
}

@Composable
fun OsmBentoMetricCard(
    title: String,
    value: String,
    subtitle: String? = null,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalOsmTheme.current.accent,
) {
    OsmGlassSurface(
        modifier = modifier,
        cornerRadius = 18.dp,
        tint = accentColor,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, color = OsmTokens.TextSecondary)
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
            }
        }
    }
}

data class OsmNavDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

/**
 * Phone 4+1 Floating Emerald Glass Capsule Bottom Dock + Standalone Circular Search Button
 * (1:1 visual counterpart of `osm-ios` iPhone shell).
 */
@Composable
fun OsmFloatingGlassBottomDock(
    destinations: List<OsmNavDestination>,
    currentRoute: String,
    onSelect: (OsmNavDestination) -> Unit,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalOsmTheme.current.accent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsmGlassSurface(
            modifier = Modifier.weight(1f),
            cornerRadius = 30.dp,
            strongBorder = true,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                destinations.forEach { dest ->
                    val selected = dest.route == currentRoute
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (selected) accent.copy(alpha = 0.20f) else Color.Transparent)
                            .clickable { onSelect(dest) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = dest.icon,
                                contentDescription = dest.label,
                                tint = if (selected) accent else OsmTokens.TextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = dest.label,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) accent else OsmTokens.TextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Standalone circular global search button (+1)
        OsmGlassSurface(
            modifier = Modifier
                .size(56.dp)
                .clickable(onClick = onSearchClick),
            cornerRadius = 28.dp,
            tint = accent,
            strongBorder = true,
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "全局搜索",
                    tint = accent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/**
 * Tablet / landscape foldable adaptive NavigationRail counterpart of `osm-ios` iPad NavigationSplitView.
 */
@Composable
fun OsmAdaptiveNavigationRail(
    destinations: List<OsmNavDestination>,
    currentRoute: String,
    onSelect: (OsmNavDestination) -> Unit,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalOsmTheme.current.accent
    NavigationRail(
        modifier = modifier,
        containerColor = if (LocalOsmTheme.current.pureBlack) OsmTokens.CanvasPureBlack else OsmTokens.Surface.copy(alpha = 0.92f),
        header = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                OsmBrandReelIcon(size = 40.dp, tint = accent)
                FloatingActionButton(
                    onClick = onSearchClick,
                    containerColor = accent.copy(alpha = 0.22f),
                    contentColor = accent,
                    shape = CircleShape,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = "全局搜索")
                }
            }
        },
    ) {
        Spacer(Modifier.height(12.dp))
        destinations.forEach { dest ->
            val selected = dest.route == currentRoute
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(dest) },
                icon = { Icon(dest.icon, contentDescription = dest.label) },
                label = { Text(dest.label, maxLines = 1) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = accent,
                    selectedTextColor = accent,
                    indicatorColor = accent.copy(alpha = 0.20f),
                    unselectedIconColor = OsmTokens.TextSecondary,
                    unselectedTextColor = OsmTokens.TextSecondary,
                ),
            )
        }
    }
}
