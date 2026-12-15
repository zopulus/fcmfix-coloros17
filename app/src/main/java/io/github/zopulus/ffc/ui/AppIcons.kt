package io.github.zopulus.ffc.ui

import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import io.github.zopulus.ffc.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A package update replaces the InstalledApp object and invalidates its icon. */
internal object AppIcons {
    private data class Key(val app: InstalledApp, val size: Int)
    private val cache = LruCache<Key, ImageBitmap>(32)
    private val loader = Dispatchers.IO.limitedParallelism(2)

    fun clear() = cache.evictAll()

    @Composable
    fun bitmap(app: InstalledApp, size: Int = with(LocalDensity.current) {
        46.dp.roundToPx().coerceIn(96, 192)
    }): ImageBitmap? {
        val pm = LocalContext.current.applicationContext.packageManager
        val key = remember(app, size) { Key(app, size) }
        var image by remember(key) { mutableStateOf(cache.get(key)) }
        if (image == null) {
            LaunchedEffect(key) {
                image = withContext(loader) {
                    synchronized(app) {
                        cache.get(key) ?: load(pm, key)?.also { cache.put(key, it) }
                    }
                }
            }
        }
        return image
    }

    @Suppress("DEPRECATION")
    private fun load(pm: PackageManager, key: Key): ImageBitmap? = try {
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        val drawable = pm.getApplicationInfo(key.app.packageName, flags).loadIcon(pm)
        val size = key.size
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        if (drawable is AdaptiveIconDrawable) {
            val inset = (size + 2) / 4
            fun drawLayer(layer: android.graphics.drawable.Drawable?) {
                layer?.setBounds(-inset, -inset, size + inset, size + inset)
                layer?.draw(canvas)
            }
            drawLayer(drawable.background)
            drawLayer(drawable.foreground)
        } else {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        canvas.setBitmap(null)
        bitmap.prepareToDraw()
        bitmap.asImageBitmap()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

@Composable
internal fun InstalledAppIcon(app: InstalledApp, size: Dp, shape: Shape) {
    val bitmap = AppIcons.bitmap(app)
    if (bitmap == null) Spacer(Modifier.size(size))
    else Image(bitmap, contentDescription = null, modifier = Modifier.size(size).clip(shape))
}