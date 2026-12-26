package sk.simondev.tabula.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.SubjectSymbol
import sk.simondev.tabula.design.drawable
import sk.simondev.tabula.design.subjectFallbackLabel
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.logic.theme.DesignTokens
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.design.R as DesignR

// Pictures for widgets and notifications, which cannot run our Compose drawings.

/** `SubjectBadge` as a picture of [size] dp. */
internal fun subjectBadge(context: Context, subject: SubjectSummary, size: Float): Bitmap {
    val px = size * context.resources.displayMetrics.density
    val bitmap = createBitmap(px.toInt(), px.toInt())
    val canvas = Canvas(bitmap)
    val style = LessonTileStyle.of(subject.color)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val radius = px * .3f
    canvas.drawRoundRect(0f, 0f, px, px, radius, radius, paint.apply { color = style.background.argb })
    if (style.needsOutline(false) || style.needsOutline(true)) {
        val width = context.resources.displayMetrics.density
        paint.style = Paint.Style.STROKE; paint.strokeWidth = width; paint.color = 0x4D8E8E93
        canvas.drawRoundRect(width / 2, width / 2, px - width / 2, px - width / 2, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }
    val symbol = subject.symbol
    val drawable = (symbol as? SubjectSymbol.SystemImage)?.let { AppSymbol.drawable(it.value) }?.let(context::getDrawable)
    if (drawable != null) {
        val inset = (px * .2f).toInt()
        drawable.mutate().setTint(style.foreground.argb)
        drawable.setBounds(inset, inset, bitmap.width - inset, bitmap.height - inset)
        drawable.draw(canvas)
        return bitmap
    }
    val emoji = (symbol as? SubjectSymbol.Emoji)?.value
    val label = emoji ?: subjectFallbackLabel(subject.name, subject.shortName)
    paint.color = style.foreground.argb
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = px * if (emoji != null) .55f else .4f
    if (emoji == null) paint.typeface = Typeface.DEFAULT_BOLD
    val room = px * .86f
    paint.measureText(label).let { if (it > room) paint.textSize *= room / it }
    canvas.drawText(label, px / 2, px / 2 - (paint.ascent() + paint.descent()) / 2, paint)
    return bitmap
}

/** The highlighter "NOW" marker as a picture, scaled with the text size. */
internal fun nowMarker(context: Context, label: String): Bitmap {
    val metrics = context.resources.displayMetrics
    val unit = metrics.density * context.resources.configuration.fontScale
    val text = label.uppercase(context.resources.configuration.locales[0])
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = context.resources.getFont(DesignR.font.inter)
        fontVariationSettings = "'wght' 800"
        textSize = 12 * unit
        letterSpacing = .035f
    }
    val w = paint.measureText(text) + 12 * unit
    val h = 16 * unit
    val margin = unit   // the stroke waves a little beyond its box
    val bitmap = createBitmap((w + 2 * margin).toInt(), (h + 2 * margin).toInt())
    Canvas(bitmap).withTranslation(margin, margin) {
        paint.color = DesignTokens.highlighter.light.argb
        drawPath(highlighterStroke(w, h), paint)
        paint.color = DesignTokens.onHighlighter.light.argb
        drawText(text, 6 * unit, h / 2 - (paint.ascent() + paint.descent()) / 2, paint)
    }
    return bitmap
}

/** The outline of `HighlighterStroke`. */
private fun highlighterStroke(w: Float, h: Float) = Path().apply {
    val slant = minOf(h * .25f, w * .08f); val wave = h * .06f; val cap = minOf(h * .45f, w * .2f)
    moveTo(slant + cap * .3f, wave)
    cubicTo(w * .35f, -wave, w * .65f, wave * 2, w - cap * .3f, 0f)
    cubicTo(w + cap * .2f, h * .2f, w - slant + cap * .2f, h - h * .15f, w - slant, h - wave)
    cubicTo(w * .65f, h + wave, w * .35f, h - wave * 2, cap * .3f, h)
    cubicTo(-cap * .2f, h - h * .2f, slant - cap * .2f, h * .15f, slant + cap * .3f, wave)
    close()
}

/** The ring of the small round size: what is [left] (0…1) of the lesson, open at the bottom. White, to be tinted. */
internal fun gaugeRing(context: Context, left: Float, size: Float): Bitmap {
    val px = size * context.resources.displayMetrics.density
    val bitmap = createBitmap(px.toInt(), px.toInt())
    val stroke = px * .09f
    val box = RectF(stroke, stroke, px - stroke, px - stroke)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; color = 0x40FFFFFF }
    val canvas = Canvas(bitmap)
    canvas.drawArc(box, 135f, 270f, false, paint)
    paint.color = android.graphics.Color.WHITE
    canvas.drawArc(box, 135f, 270f * left.coerceIn(.001f, 1f), false, paint)
    return bitmap
}
