package com.onestopmedia.osm.designsystem

import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.network.OsmImageCacheKey
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Dedicated Coil 3 image pipeline:
 * - Animated WebP & GIF support via `AnimatedImageDecoder` (API 28+) / `GifDecoder` (API 26-27)
 * - Dedicated disk cache (`osm_image_cache`)
 * - Strict token-free & host-independent cache keys partitioned by `(server, user)` via `OsmImageCacheKey`
 */
object OsmImageLoaderFactory {
    private const val CACHE_DIR_NAME = "osm_image_cache"
    private const val MAX_DISK_CACHE_BYTES = 256L * 1024L * 1024L // 256 MiB

    @Volatile
    private var singleton: ImageLoader? = null

    fun get(context: Context, userAgent: String = "OSM-Android/0.1.0 (Android)"): ImageLoader {
        return singleton ?: synchronized(this) {
            singleton ?: build(context.applicationContext, userAgent).also { singleton = it }
        }
    }

    private fun build(context: Context, userAgent: String): ImageLoader {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                    .build()
                chain.proceed(req)
            }
            .build()

        val cacheDir = File(context.cacheDir, CACHE_DIR_NAME)
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttp }))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.22)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.toOkioPath())
                    .maxSizeBytes(MAX_DISK_CACHE_BYTES)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    fun diskCacheSizeBytes(context: Context): Long {
        val dir = File(context.cacheDir, CACHE_DIR_NAME)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearAllCaches(context: Context) {
        singleton?.memoryCache?.clear()
        singleton?.diskCache?.clear()
        val dir = File(context.cacheDir, CACHE_DIR_NAME)
        if (dir.exists()) {
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }
}

@Composable
fun OsmRemoteImage(
    url: String?,
    scope: OsmPreferenceScope,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderIcon: ImageVector = Icons.Rounded.Movie,
    maxSizePx: Int? = 720,
    fallback: (@Composable BoxScope.() -> Unit)? = null,
) {
    val context = LocalContext.current
    val imageLoader = remember(context) { OsmImageLoaderFactory.get(context) }

    if (url.isNullOrBlank()) {
        Box(
            modifier = modifier.background(OsmTokens.Surface),
            contentAlignment = Alignment.Center,
        ) {
            if (fallback != null) {
                fallback()
            } else {
                Icon(
                    imageVector = placeholderIcon,
                    contentDescription = contentDescription,
                    tint = OsmTokens.TextSecondary.copy(alpha = 0.45f),
                )
            }
        }
        return
    }

    val cacheKey = remember(url, scope) { OsmImageCacheKey.make(url, scope) }
    val request = remember(url, cacheKey, maxSizePx) {
        ImageRequest.Builder(context)
            .data(url)
            .apply {
                if (cacheKey != null) {
                    memoryCacheKey(cacheKey)
                    diskCacheKey(cacheKey)
                } else {
                    memoryCachePolicy(CachePolicy.DISABLED)
                    diskCachePolicy(CachePolicy.DISABLED)
                }
                if (maxSizePx != null && maxSizePx > 0) {
                    size(maxSizePx, maxSizePx)
                }
                precision(Precision.INEXACT)
            }
            .crossfade(160)
            .build()
    }

    var failed by remember(url) { mutableStateOf(false) }

    Box(
        modifier = modifier.background(OsmTokens.Surface),
        contentAlignment = Alignment.Center,
    ) {
        if (failed) {
            if (fallback != null) {
                fallback()
            } else {
                Icon(
                    imageVector = Icons.Rounded.BrokenImage,
                    contentDescription = contentDescription,
                    tint = OsmTokens.TextSecondary.copy(alpha = 0.35f),
                )
            }
        } else {
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                onError = { failed = true },
            )
        }
    }
}
