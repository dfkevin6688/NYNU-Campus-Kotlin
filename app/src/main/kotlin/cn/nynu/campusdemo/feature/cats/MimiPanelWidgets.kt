package cn.nynu.campusdemo.feature.cats

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

@Composable
internal fun PanelEmpty(icon: String, label: String, detail: String) {
    MimiCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PanelIconTile(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PanelHeading(label)
                PanelHint(detail)
            }
        }
    }
}

@Composable
internal fun PanelIconTile(icon: String) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(colors.primaryContainer),
        contentAlignment = Alignment.Center) { Mark(icon, 20.dp, colors.primary) }
}

@Composable
internal fun PanelReviewCategory(label: String, icon: String, count: String?, enabled: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val amountWidth = (58f * LocalDensity.current.fontScale.coerceIn(1f, 1.35f)).dp
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = choose)
        .heightIn(min = 65.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        PanelIconTile(icon)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        val countLabel = when (count) { null -> "—"; "0" -> "暂无"; else -> "$count 条" }
        Text(countLabel, Modifier.width(amountWidth).semantics {
            if (count == null) contentDescription = "数量未取得"
        }, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (count != null && count != "0") colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (count != null && count != "0") FontWeight.SemiBold else FontWeight.Medium)
        Mark(panelChevron, 15.dp, colors.onSurfaceVariant)
    }
}

@Composable
internal fun PanelReviewFeedback(message: String, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(13.dp),
        color = if (error) colors.errorContainer else colors.surfaceContainerHigh,
        contentColor = if (error) colors.onErrorContainer else colors.onSurface) {
        Text(message, Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun PanelReviewDecisions(yesLabel: String, noLabel: String, enabled: Boolean,
                                 vote: (String) -> Unit) {
    val scale = LocalDensity.current.fontScale
    val choice: @Composable (String, String, Modifier) -> Unit = { label, value, modifier ->
        FilledTonalButton(onClick = { vote(value) }, modifier = modifier.heightIn(min = 48.dp),
            enabled = enabled) { Text(label, textAlign = TextAlign.Center) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 304.dp || scale >= 1.2f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                choice(yesLabel, "yes", Modifier.fillMaxWidth())
                choice(noLabel, "no", Modifier.fillMaxWidth())
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choice(yesLabel, "yes", Modifier.weight(1f))
            choice(noLabel, "no", Modifier.weight(1f))
        }
    }
}

@Composable internal fun PanelHint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
@Composable internal fun PanelHeading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.SemiBold)

@Composable
internal fun PanelButton(label: String, click: () -> Unit, enabled: Boolean = true, secondary: Boolean = false) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (secondary) OutlinedButton(onClick = click, enabled = enabled, modifier = modifier) { Text(label) }
    else Button(onClick = click, enabled = enabled, modifier = modifier) { Text(label) }
}

@Composable
internal fun PanelForm(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun PanelField(value: String, label: String, limit: Int, enabled: Boolean,
    multiline: Boolean = false, setValue: (String) -> Unit) = OutlinedTextField(
    value, { setValue(it.take(limit)) }, label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
    enabled = enabled, singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 7 else 1,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PanelSelect(label: String, selected: String, labels: Map<String, String>, enabled: Boolean, set: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded && enabled, { expanded = enabled && it }, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(labels[selected] ?: "请选择", {}, readOnly = true, enabled = enabled,
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled))
        ExposedDropdownMenu(expanded && enabled, { expanded = false }) {
            labels.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { set(id); expanded = false }) }
        }
    }
}

@Composable
internal fun PanelToggle(label: String, checked: Boolean, enabled: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = set),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label)
    }
}

@Composable
internal fun PanelPhoto(item: PanelDisplayImage, modifier: Modifier, loadPublicPhoto: suspend (String) -> ImageBitmap?, fit: Boolean = false) {
    val load by rememberUpdatedState(loadPublicPhoto)
    val bitmap by produceState<ImageBitmap?>(null, item.data) {
        value = null
        if (mimiPanelIsImageData(item.data)) value = withContext(Dispatchers.Default) {
            decodePanelBitmap(item.data, 1080)?.asImageBitmap()
        }
        else if (item.data.length in 1..1024 && !item.data.startsWith("data:")) {
            value = try { load(item.data) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
        val picture = bitmap
        if (picture == null) Mark(Glyph.cats, 24.dp)
        else {
            Image(picture, item.label, Modifier.fillMaxSize(),
                contentScale = if (fit || item.mark != null) ContentScale.Fit else ContentScale.Crop)
            item.mark?.let { (x, y) ->
                Canvas(Modifier.fillMaxSize()) {
                    val scale = minOf(size.width / picture.width, size.height / picture.height)
                    val w = picture.width * scale
                    val h = picture.height * scale
                    val point = Offset((size.width - w) / 2f + w * x, (size.height - h) / 2f + h * y)
                    drawCircle(colors.onPrimary, 11.dp.toPx(), point, style = Stroke(5.dp.toPx()))
                    drawCircle(colors.primary, 11.dp.toPx(), point, style = Stroke(3.dp.toPx()))
                }
            }
        }
    }
}

internal fun decodePanelBitmap(data: String, maxSide: Int): Bitmap? = runCatching {
    if (!mimiPanelIsImageData(data)) return null
    val bytes = Base64.decode(data.substringAfter(','), Base64.NO_WRAP)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth !in 1..30_000 || options.outHeight !in 1..30_000 ||
        options.outWidth.toLong() * options.outHeight > 120_000_000L) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxSide) options.inSampleSize *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}.getOrNull()

internal suspend fun panelCoverImage(data: String, x: Float, y: Float, zoom: Float): String? =
    withContext(Dispatchers.Default) {
        val input = decodePanelBitmap(data, 2048) ?: return@withContext null
        var crop: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val side = (minOf(input.width, input.height) / zoom.coerceIn(1f, 3f)).roundToInt().coerceAtLeast(1)
            val left = ((input.width - side) * x.coerceIn(0f, 1f)).roundToInt()
            val top = ((input.height - side) * y.coerceIn(0f, 1f)).roundToInt()
            val cropped = Bitmap.createBitmap(input, left, top, side, side).also { crop = it }
            val result = Bitmap.createScaledBitmap(cropped, 600, 600, true).also { scaled = it }
            val bytes = ByteArrayOutputStream()
            if (!result.compress(Bitmap.CompressFormat.JPEG, 88, bytes)) null
            else "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (scaled !== crop && scaled !== input) scaled?.recycle()
            if (crop !== input) crop?.recycle()
            input.recycle()
        }
    }

@Composable
internal fun rememberPanelPicker(state: PanelWork, pickPhoto: ((String?) -> Unit) -> Unit, onPick: (String) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val latestPick by rememberUpdatedState(onPick)
    return {
        if (!state.busy) pickPhoto { data ->
            scope.launch {
                if (data != null) {
                    if (mimiPanelIsImageData(data)) latestPick(data) else state.warn("照片无法读取或体积过大，请重新选择。")
                }
            }
        }
    }
}
