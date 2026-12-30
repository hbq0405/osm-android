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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MediaRating
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.RatingSource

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
    Column(
        modifier = modifier
            .width(width)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(RoundedCornerShape(14.dp))
                .border(0.8.dp, OsmTokens.Hairline, RoundedCornerShape(14.dp)),
        ) {
            OsmRemoteImage(
                url = imageUrl,
                scope = scope,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                maxSizePx = 420,
            )
            val topRating = item.ratings.firstOrNull()
            if (topRating != null) {
                Surface(
                    color = Color.Black.copy(alpha = 0.68f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                ) {
                    Text(
                        text = topRating.text,
                        color = OsmTokens.Amber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            val unplayed = item.userData?.unplayedItemCount
            val label = badgeText ?: when {
                item.userData?.played == true -> "已看"
                unplayed != null && unplayed > 0 -> "$unplayed"
                else -> null
            }
            if (label != null) {
                Surface(
                    color = accent.copy(alpha = 0.90f),
                    shape = RoundedCornerShape(8.dp),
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
            if (item.playbackProgressFraction > 0.01f && item.userData?.played != true) {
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
        val sub = buildList {
            item.productionYear?.let { add(it.toString()) }
            item.episodeCodeLabel?.let { add(it) }
            if (item.type.equals("Series", ignoreCase = true) && (item.childCount ?: 0) > 0) {
                add("${item.childCount} 季")
            }
        }.joinToString(" · ")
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
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .border(0.8.dp, OsmTokens.Hairline, RoundedCornerShape(16.dp)),
        ) {
            OsmRemoteImage(
                url = imageUrl,
                scope = scope,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                maxSizePx = 640,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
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
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            when (rating.source) {
                RatingSource.Tmdb -> Image(
                    painter = painterResource(R.drawable.ic_rating_tmdb),
                    contentDescription = rating.source.label,
                    modifier = Modifier.size(14.dp),
                )
                RatingSource.FreshTomato -> Image(
                    painter = painterResource(R.drawable.ic_rating_fresh_tomato),
                    contentDescription = rating.source.label,
                    modifier = Modifier.size(14.dp),
                )
                RatingSource.RottenTomato -> Image(
                    painter = painterResource(R.drawable.ic_rating_rotten_tomato),
                    contentDescription = rating.source.label,
                    modifier = Modifier.size(14.dp),
                )
                RatingSource.Douban -> Text(
                    text = "豆",
                    color = Color(0xFF42BD56),
                    fontWeight = FontWeight.Black,
                    fontSize = 11.sp,
                )
                RatingSource.Imdb -> Text(
                    text = "IMDb",
                    color = Color(0xFFF5C518),
                    fontWeight = FontWeight.Black,
                    fontSize = 10.sp,
                )
            }
            Text(
                text = rating.text,
                color = OsmTokens.TextPrimary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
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
