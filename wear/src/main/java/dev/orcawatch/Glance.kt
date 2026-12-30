package dev.orcawatch

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import java.util.Date
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Corner
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ModifiersBuilders.Semantics
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.TypeBuilders.StringProp
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray

/** What waits on the person, as last read, for places that show it without connecting. */
data class Glance(
    val count: Int,
    val first: List<String>,
    val working: Int = 0,
    val updatedAt: Long = 0L,
) {
    fun save(context: Context) {
        val safeCount = count.coerceAtLeast(0)
        val safeWorking = working.coerceAtLeast(0)
        val prev = read(context)
        val sameContent = prev != null && prev.count == safeCount && prev.first == first && prev.working == safeWorking
        val prevUpdatedAt = prev?.updatedAt ?: 0L
        val effectiveUpdatedAt = resolveGlanceUpdatedAt(prevUpdatedAt, updatedAt, sameContent)
        if (sameContent && (effectiveUpdatedAt == 0L || (effectiveUpdatedAt >= prevUpdatedAt && effectiveUpdatedAt - prevUpdatedAt < QUIET_REFRESH_MS))) return
        prefs(context).edit()
            .putInt(COUNT, safeCount)
            .putInt(WORKING, safeWorking)
            .putLong(UPDATED_AT, effectiveUpdatedAt)
            .putString(FIRST, JSONArray(first).toString())
            .apply()
        if (shouldRequestTileUpdate(sameContent, first.isEmpty(), prevUpdatedAt, effectiveUpdatedAt)) {
            TileService.getUpdater(context).requestUpdate(AsksTile::class.java)
        }
        if (!sameContent) ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, AsksCount::class.java)).requestUpdateAll()
    }

    companion object {
        private const val COUNT = "count"
        private const val WORKING = "working"
        private const val FIRST = "first"
        private const val UPDATED_AT = "updatedAt"
        internal const val QUIET_REFRESH_MS = 10 * 60_000L

        private fun prefs(context: Context) = context.getSharedPreferences("glance", Context.MODE_PRIVATE)

        internal fun parseLines(raw: String?): List<String> = runCatching {
            val list = JSONArray(raw ?: "[]")
            (0 until list.length()).mapNotNull { i ->
                if (list.isNull(i)) null else list.optString(i).takeIf(String::isNotBlank)
            }
        }.getOrDefault(emptyList())

        /** Null until the bots have been read once. */
        fun read(context: Context): Glance? {
            val saved = prefs(context)
            if (!saved.contains(COUNT)) return null
            val count = (runCatching { saved.getInt(COUNT, 0) }.getOrNull() ?: return null).coerceAtLeast(0)
            val working = (runCatching { saved.getInt(WORKING, 0) }.getOrNull() ?: 0).coerceAtLeast(0)
            val updatedAt = runCatching { saved.getLong(UPDATED_AT, 0L) }.getOrNull() ?: 0L
            val first = parseLines(runCatching { saved.getString(FIRST, "[]") }.getOrNull())
            return Glance(
                count = count,
                first = first,
                working = working,
                updatedAt = updatedAt,
            )
        }

        fun clear(context: Context) {
            prefs(context).edit().clear().apply()
            TileService.getUpdater(context).requestUpdate(AsksTile::class.java)
            ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, AsksCount::class.java)).requestUpdateAll()
        }
    }
}

internal const val GLANCE_STALE_MS = 30 * 60_000L

internal fun shouldRequestTileUpdate(
    sameContent: Boolean,
    firstEmpty: Boolean,
    prevUpdatedAt: Long,
    effectiveUpdatedAt: Long,
    quietRefreshMs: Long = Glance.QUIET_REFRESH_MS,
): Boolean =
    !sameContent ||
        firstEmpty ||
        (effectiveUpdatedAt > 0L && (prevUpdatedAt <= 0L || effectiveUpdatedAt - prevUpdatedAt >= quietRefreshMs))

internal fun resolveGlanceUpdatedAt(prevUpdatedAt: Long, nextUpdatedAt: Long, sameContent: Boolean): Long = when {
    prevUpdatedAt > 0L && nextUpdatedAt in 1L until prevUpdatedAt -> prevUpdatedAt
    !sameContent && nextUpdatedAt == 0L && prevUpdatedAt > 0L -> prevUpdatedAt
    else -> nextUpdatedAt
}

internal fun formatGlanceAge(updatedAt: Long, nowMs: Long): String? {
    if (updatedAt <= 0L || nowMs < updatedAt) return null
    val ageMs = nowMs - updatedAt
    if (ageMs < GLANCE_STALE_MS) return null
    val mins = ageMs / 60_000L
    if (mins < 60L) return "${mins}m ago"
    val hours = mins / 60L
    if (hours < 24L) return "${hours}h ago"
    val days = hours / 24L
    return "${days}d ago"
}

internal fun formatGlanceStatusNote(
    hasLines: Boolean,
    updatedAt: Long,
    nowMs: Long,
    formatTime: (Long) -> String,
): String? {
    if (updatedAt <= 0L) return null
    if (nowMs < updatedAt) return if (hasLines) null else "Updated recently"
    val age = formatGlanceAge(updatedAt, nowMs)
    return when {
        hasLines && age != null -> "Updated $age"
        !hasLines && age != null -> "Checked $age"
        !hasLines -> "Checked ${formatTime(updatedAt)}"
        else -> null
    }
}

/** How many things wait, on the watch face. */
class AsksCount : ComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        data(type, Glance(3, listOf("Pick a release day"), working = 1))

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) =
        listener.onComplicationData(data(request.complicationType, Glance.read(this)))

    private fun data(type: ComplicationType, glance: Glance?): ComplicationData? {
        val icon = MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_small)).build()
        val tap = Alerts.opening(this, CODE, null)
        return when (type) {
            ComplicationType.SHORT_TEXT -> {
                val count = glance?.count
                val saysText = when {
                    glance == null -> "Open Orca Watch"
                    glance.count == 0 && glance.working > 0 -> "${glance.working} working in Orca"
                    else -> "${glance.count} waiting in Orca"
                }
                val says = PlainComplicationText.Builder(saysText).build()
                val title = when {
                    glance == null -> "Orca"
                    glance.count == 0 && glance.working > 0 -> "${glance.working} busy"
                    else -> "Orca"
                }
                ShortTextComplicationData.Builder(PlainComplicationText.Builder(count?.toString() ?: "–").build(), says)
                    .setTitle(PlainComplicationText.Builder(title).build())
                    .setMonochromaticImage(icon)
                    .setTapAction(tap)
                    .build()
            }
            ComplicationType.LONG_TEXT -> {
                val headline = when {
                    glance == null -> "Open Orca Watch"
                    glance.count > 0 -> "${glance.count} for you"
                    glance.working > 0 -> "${glance.working} working"
                    else -> "Nothing waits"
                }
                val detail = glance?.first?.firstOrNull()
                val says = PlainComplicationText.Builder(listOfNotNull(headline, detail).joinToString(": ")).build()
                LongTextComplicationData.Builder(PlainComplicationText.Builder(headline).build(), says)
                    .apply { if (detail != null) setTitle(PlainComplicationText.Builder(detail).build()) }
                    .setMonochromaticImage(icon)
                    .setTapAction(tap)
                    .build()
            }
            else -> null
        }
    }

    private companion object {
        const val CODE = 7
    }
}

/** A swipe from the watch face: what waits, and a button to talk. */
class AsksTile : TileService() {
    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<Tile> = ready(
        Tile.Builder()
            .setResourcesVersion(VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_MS)
            .setTileTimeline(Timeline.fromLayoutElement(layout(request.scope, Glance.read(this))))
            .build(),
    )

    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> = ready(
        ResourceBuilders.Resources.Builder().setVersion(VERSION).addIdToImageMapping(CRITTER, image(R.drawable.critter)).build(),
    )

    private fun image(id: Int): ResourceBuilders.ImageResource = ResourceBuilders.ImageResource.Builder()
        .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(id).build()).build()

    private fun <T> ready(value: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(value) }

    private fun layout(scope: ProtoLayoutScope, glance: Glance?): LayoutElement {
        val (title, titleColor) = when {
            glance == null -> "Open to connect" to WHITE
            glance.count > 0 -> "${glance.count} for you" to AMBER
            glance.working > 0 -> "${glance.working} working" to BLUE
            else -> "Nothing waits" to WHITE
        }
        val column = Column.Builder().setWidth(expand())
            .addContent(Image.Builder(scope).setImageResource(image(R.drawable.critter), CRITTER).setWidth(dp(36f)).setHeight(dp(36f)).build())
            .addContent(text(title, 16f, titleColor, 1, bold = true))
        val lines = glance?.first?.take(2).orEmpty()
        val statusNote = formatGlanceStatusNote(
            hasLines = lines.isNotEmpty(),
            updatedAt = glance?.updatedAt ?: 0L,
            nowMs = System.currentTimeMillis(),
            formatTime = { DateFormat.getTimeFormat(this).format(Date(it)) },
        )
        if (lines.isNotEmpty()) {
            lines.forEach {
                column.addContent(Spacer.Builder().setHeight(dp(2f)).build()).addContent(text(it, 12f, SOFT, 1))
            }
            if (statusNote != null) {
                column.addContent(Spacer.Builder().setHeight(dp(2f)).build()).addContent(text(statusNote, 11f, MUTED, 1))
            }
        } else if (statusNote != null) {
            column.addContent(Spacer.Builder().setHeight(dp(2f)).build()).addContent(text(statusNote, 11f, MUTED, 1))
        }
        val buttons = Row.Builder()
            .addContent(pill("talk", "Talk", "Talk to a bot", BLUE, DARK, MainActivity.TALK))
            .addContent(Spacer.Builder().setWidth(dp(4f)).build())
            .addContent(pill("agents", "Agents", "Open coding agents", CARD, WHITE, MainActivity.CODERS))
            .build()
        column.addContent(Spacer.Builder().setHeight(dp(6f)).build()).addContent(buttons)
        val tileDescription = (listOf(title) + lines + listOfNotNull(statusNote) + listOf("Open Orca Watch"))
            .joinToString(". ")
        val pad = Padding.Builder().setStart(dp(22f)).setEnd(dp(22f)).build()
        return Box.Builder().setWidth(expand()).setHeight(expand())
            .setModifiers(
                Modifiers.Builder().setPadding(pad).setClickable(open("open", null))
                    .setSemantics(
                        Semantics.Builder()
                            .setContentDescription(StringProp.Builder(tileDescription).build())
                            .build(),
                    ).build(),
            )
            .addContent(column.build()).build()
    }

    private fun pill(id: String, label: String, description: String, fill: Int, ink: Int, extra: String): LayoutElement =
        Box.Builder().setHeight(dp(48f)).setWidth(dp(74f))
            .setModifiers(
                Modifiers.Builder()
                    .setPadding(Padding.Builder().setStart(dp(4f)).setEnd(dp(4f)).build())
                    .setClickable(open(id, extra))
                    .setBackground(Background.Builder().setColor(argb(fill)).setCorner(Corner.Builder().setRadius(dp(24f)).build()).build())
                    .setSemantics(
                        Semantics.Builder()
                            .setRole(ModifiersBuilders.SEMANTICS_ROLE_BUTTON)
                            .setContentDescription(StringProp.Builder(description).build())
                            .build(),
                    ).build(),
            )
            .addContent(text(label, 13f, ink, 1, bold = true)).build()

    private fun text(words: String, size: Float, color: Int, lines: Int, bold: Boolean = false): Text {
        val font = FontStyle.Builder().setSize(sp(size)).setColor(argb(color))
        if (bold) font.setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
        return Text.Builder().setText(words).setMaxLines(lines).setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE).setFontStyle(font.build()).build()
    }

    private fun open(id: String, extra: String?): Clickable {
        val activity = ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(MainActivity::class.java.name)
        if (extra != null) activity.addKeyToExtraMapping(extra, ActionBuilders.booleanExtra(true))
        return Clickable.Builder().setId(id).setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build()).build()
    }

    internal companion object {
        const val FRESHNESS_MS = 15 * 60_000L
        private const val VERSION = "1"
        private const val CRITTER = "critter"
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SOFT = 0xFFD6D9E4.toInt()
        private const val MUTED = 0xFF9EA4B8.toInt()
        private const val DARK = 0xFF0E0F16.toInt()
        private const val CARD = 0xFF202129.toInt()
        private const val BLUE = 0xFF5BB8F5.toInt()
        private const val AMBER = 0xFFF5B759.toInt()
    }
}
