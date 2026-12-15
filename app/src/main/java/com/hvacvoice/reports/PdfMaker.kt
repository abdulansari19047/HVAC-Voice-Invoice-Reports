package com.hvacvoice.reports

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates Estimate, Invoice and Service Report PDFs on the phone with
 * android.graphics.pdf.PdfDocument. US Letter size, navy/sky design that
 * matches the approved sample. No backend, works offline.
 */
object PdfMaker {

    private const val PAGE_W = 612
    private const val PAGE_H = 792
    private const val MARGIN = 48f

    private val NAVY = Color.rgb(11, 42, 68)
    private val SKY = Color.rgb(2, 132, 199)
    private val INK = Color.rgb(18, 35, 52)
    private val MUTED = Color.rgb(82, 107, 125)
    private val LINE = Color.rgb(219, 229, 238)
    private val GREEN_BG = Color.rgb(242, 248, 244)

    fun money(value: Double): String = String.format(Locale.US, "$%,.2f", value)

    fun dateText(millis: Long): String =
        SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(millis))

    /** Creates all three PDFs for a job. Returns estimate, invoice, report. */
    fun createAll(context: Context, job: Job, settings: BusinessSettings): Triple<File, File, File> {
        val dir = File(context.filesDir, "pdfs")
        if (!dir.exists()) dir.mkdirs()
        val base = "job-${job.id}"
        val estimate = File(dir, "$base-estimate.pdf")
        val invoice = File(dir, "$base-invoice.pdf")
        val report = File(dir, "$base-service-report.pdf")
        val logo = loadLogo(context, settings)
        writePdf(estimate) { canvas -> drawBill(canvas, job, settings, "Estimate", logo) }
        writePdf(invoice) { canvas -> drawBill(canvas, job, settings, "Invoice", logo) }
        writePdf(report) { canvas -> drawReport(canvas, job, settings, logo) }
        return Triple(estimate, invoice, report)
    }

    /** Business logo from Settings, scaled small. Null when none/unreadable. */
    private fun loadLogo(context: Context, settings: BusinessSettings): Bitmap? {
        if (settings.logoUri.isBlank()) return null
        return try {
            val stream = context.contentResolver.openInputStream(Uri.parse(settings.logoUri))
            val bitmap = stream?.use { BitmapFactory.decodeStream(it) } ?: return null
            val maxSide = 220
            val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height))
            if (scale >= 1f) bitmap
            else Bitmap.createScaledBitmap(
                bitmap,
                maxOf(1, (bitmap.width * scale).toInt()),
                maxOf(1, (bitmap.height * scale).toInt()),
                true
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun docNumber(title: String, job: Job): String {
        val prefix = when (title) {
            "Estimate" -> "EST"
            "Invoice" -> "INV"
            else -> "SR"
        }
        return "$prefix-${1000 + (job.id % 9000)}"
    }

    private fun writePdf(file: File, draw: (Canvas) -> Unit) {
        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create()
            val page = document.startPage(pageInfo)
            draw(page.canvas)
            document.finishPage(page)
            FileOutputStream(file).use { out -> document.writeTo(out) }
        } finally {
            document.close()
        }
    }

    private fun paint(size: Float, color: Int, bold: Boolean = false): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            if (bold) typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD
            )
        }

    /** Draws wrapped text, returns the y after the last line. */
    private fun wrapped(
        canvas: Canvas, text: String, x: Float, y: Float,
        maxWidth: Float, paint: Paint, lineHeight: Float
    ): Float {
        var cursorY = y
        for (paragraph in text.split("\n")) {
            var rest = paragraph.trim()
            if (rest.isEmpty()) {
                cursorY += lineHeight
                continue
            }
            while (rest.isNotEmpty()) {
                val count = paint.breakText(rest, true, maxWidth, null)
                if (count <= 0) break
                var end = count
                if (count < rest.length) {
                    val lastSpace = rest.lastIndexOf(' ', count)
                    if (lastSpace > count / 2) end = lastSpace
                }
                canvas.drawText(rest.substring(0, end).trim(), x, cursorY, paint)
                cursorY += lineHeight
                rest = rest.substring(end).trim()
            }
        }
        return cursorY
    }

    private fun header(
        canvas: Canvas, settings: BusinessSettings, title: String, job: Job, logo: Bitmap?
    ): Float {
        val band = Paint().apply { color = NAVY }
        canvas.drawRect(0f, 0f, PAGE_W.toFloat(), 104f, band)
        val accent = Paint().apply { color = SKY }
        canvas.drawRect(0f, 104f, PAGE_W.toFloat(), 110f, accent)

        var textX = MARGIN
        if (logo != null) {
            val box = 64f
            val ratio = minOf(box / logo.width, box / logo.height)
            val w = logo.width * ratio
            val h = logo.height * ratio
            val white = Paint().apply { color = Color.WHITE }
            canvas.drawRoundRect(MARGIN, 20f, MARGIN + box, 20f + box, 10f, 10f, white)
            canvas.drawBitmap(
                logo, null,
                RectF(MARGIN + (box - w) / 2, 20f + (box - h) / 2,
                    MARGIN + (box + w) / 2, 20f + (box + h) / 2),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            textX = MARGIN + box + 16f
        }
        canvas.drawText(settings.businessName.ifBlank { "Your HVAC Company" },
            textX, 48f, paint(21f, Color.WHITE, bold = true))
        val contact = listOf(settings.phone, settings.email, settings.address)
            .filter { it.isNotBlank() }.joinToString("  •  ")
        if (contact.isNotEmpty()) {
            canvas.drawText(contact, textX, 72f, paint(11f, Color.rgb(205, 239, 253)))
        }
        val titlePaint = paint(26f, Color.WHITE, bold = true)
        val titleWidth = titlePaint.measureText(title)
        canvas.drawText(title, PAGE_W - MARGIN - titleWidth, 52f, titlePaint)
        val meta = "${dateText(job.createdAt)}  •  ${docNumber(title, job)}"
        val metaPaint = paint(11f, Color.rgb(205, 239, 253))
        canvas.drawText(meta, PAGE_W - MARGIN - metaPaint.measureText(meta), 76f, metaPaint)
        return 146f
    }

    private fun footer(canvas: Canvas, text: String) {
        val linePaint = Paint().apply { color = LINE; strokeWidth = 1f }
        canvas.drawLine(MARGIN, PAGE_H - 56f, PAGE_W - MARGIN, PAGE_H - 56f, linePaint)
        canvas.drawText(text, MARGIN, PAGE_H - 36f, paint(10.5f, MUTED))
    }

    private fun drawBill(
        canvas: Canvas, job: Job, settings: BusinessSettings, title: String, logo: Bitmap?
    ) {
        val isEstimate = title == "Estimate"
        var y = header(canvas, settings, title, job, logo)
        val contentWidth = PAGE_W - MARGIN * 2

        canvas.drawText(if (isEstimate) "ESTIMATE FOR" else "BILLED TO",
            MARGIN, y, paint(10f, MUTED, bold = true))
        canvas.drawText(if (isEstimate) "VALID UNTIL" else "PAYMENT",
            PAGE_W - MARGIN - 190f, y, paint(10f, MUTED, bold = true))
        y += 24f
        canvas.drawText(job.customer.ifBlank { "Customer" }, MARGIN, y, paint(17f, INK, bold = true))
        val rightText = if (isEstimate) {
            dateText(job.createdAt + 30L * 24 * 60 * 60 * 1000)
        } else {
            job.paymentTerms.ifBlank { settings.paymentTerms }
        }
        canvas.drawText(rightText, PAGE_W - MARGIN - 190f, y, paint(13.5f, INK, bold = true))
        y += 22f
        if (job.problem.isNotBlank()) {
            y = wrapped(canvas, job.problem, MARGIN, y, contentWidth, paint(12.5f, MUTED), 17f)
        }
        y += 14f

        // Item table with quantity column
        y += 10f
        val headPaint = paint(10.5f, MUTED, bold = true)
        val qtyX = PAGE_W - MARGIN - 150f
        canvas.drawText("DESCRIPTION", MARGIN, y, headPaint)
        canvas.drawText("QTY", qtyX, y, headPaint)
        val amountLabel = "AMOUNT"
        canvas.drawText(amountLabel, PAGE_W - MARGIN - headPaint.measureText(amountLabel), y, headPaint)
        y += 12f
        val linePaint = Paint().apply { color = LINE; strokeWidth = 1.4f }
        canvas.drawLine(MARGIN, y, PAGE_W - MARGIN, y, linePaint)
        y += 30f
        for (item in job.items) {
            val namePaint = paint(14f, INK)
            val priceText = money(item.price)
            val pricePaint = paint(14f, INK)
            val nameWidth = qtyX - MARGIN - 20f
            val afterName = wrapped(canvas, item.name, MARGIN, y, nameWidth, namePaint, 19f)
            canvas.drawText("1", qtyX + 6f, y, paint(14f, MUTED))
            canvas.drawText(priceText, PAGE_W - MARGIN - pricePaint.measureText(priceText), y, pricePaint)
            y = maxOf(afterName, y + 19f) + 12f
            val thin = Paint().apply { color = Color.rgb(237, 242, 246); strokeWidth = 1f }
            canvas.drawLine(MARGIN, y - 8f, PAGE_W - MARGIN, y - 8f, thin)
            y += 12f
            if (y > PAGE_H - 300f) break // single page; confirm screen keeps items short
        }

        // Totals
        y += 8f
        val boxX = PAGE_W - MARGIN - 240f
        fun totalRow(label: String, value: String, bold: Boolean, size: Float) {
            canvas.drawText(label, boxX, y, paint(size, if (bold) INK else MUTED, bold))
            val valuePaint = paint(size, INK, bold)
            canvas.drawText(value, PAGE_W - MARGIN - valuePaint.measureText(value), y, valuePaint)
            y += size + 10f
        }
        totalRow("Subtotal", money(job.subtotal()), false, 13f)
        if (job.taxRatePercent > 0) {
            totalRow("Tax (${trimPercent(job.taxRatePercent)}%)", money(job.taxAmount()), false, 13f)
        }
        val totalLine = Paint().apply { color = INK; strokeWidth = 1.8f }
        canvas.drawLine(boxX, y - 16f, PAGE_W - MARGIN, y - 16f, totalLine)
        totalRow(if (job.taxRatePercent > 0) "Total" else "Total before tax",
            money(job.total()), true, 18f)

        y += 22f
        if (job.workSummary.isNotBlank()) {
            val bg = Paint().apply { color = GREEN_BG }
            val textPaint = paint(13f, INK)
            val label = if (isEstimate) "Work to be done" else "Work completed"
            val boxText = "$label: ${job.workSummary}"
            // Estimate wrapped height so the box hugs the text.
            val charsPerLine = maxOf(20, ((contentWidth - 32f) / 6.2f).toInt())
            val lines = minOf(5, maxOf(1, (boxText.length + charsPerLine - 1) / charsPerLine))
            val boxHeight = lines * 18f + 28f
            canvas.drawRoundRect(MARGIN, y - 20f, PAGE_W - MARGIN, y - 20f + boxHeight, 12f, 12f, bg)
            wrapped(canvas, boxText, MARGIN + 16f, y + 4f, contentWidth - 32f, textPaint, 18f)
            y += boxHeight + 6f
        }
        if (isEstimate) {
            y += 14f
            y = wrapped(canvas,
                "Please approve this estimate before work begins. " +
                        "This price is valid until " +
                        dateText(job.createdAt + 30L * 24 * 60 * 60 * 1000) + ".",
                MARGIN, y, contentWidth, paint(12.5f, MUTED), 17f)
            y += 34f
            val signPaint = Paint().apply { color = MUTED; strokeWidth = 1.2f }
            canvas.drawLine(MARGIN, y, MARGIN + 220f, y, signPaint)
            canvas.drawLine(MARGIN + 260f, y, MARGIN + 400f, y, signPaint)
            y += 18f
            canvas.drawText("Approved by (signature)", MARGIN, y, paint(10.5f, MUTED))
            canvas.drawText("Date", MARGIN + 260f, y, paint(10.5f, MUTED))
            footer(canvas, "Estimate only — no payment due yet.  •  Created with HVAC Voice Invoice & Reports")
        } else {
            if (settings.paymentDetails.isNotBlank()) {
                y += 10f
                canvas.drawText("How to pay", MARGIN, y, paint(13.5f, INK, bold = true))
                y += 21f
                y = wrapped(canvas, settings.paymentDetails, MARGIN, y, contentWidth,
                    paint(12.5f, MUTED), 17f)
            }
            footer(canvas, "Thank you for your business.  •  Created with HVAC Voice Invoice & Reports")
        }
    }

    private fun drawReport(
        canvas: Canvas, job: Job, settings: BusinessSettings, logo: Bitmap?
    ) {
        var y = header(canvas, settings, "Service Report", job, logo)
        val contentWidth = PAGE_W - MARGIN * 2

        canvas.drawText(job.customer.ifBlank { "Customer" }, MARGIN, y, paint(17f, INK, bold = true))
        y += 24f
        if (job.problem.isNotBlank()) {
            y = wrapped(canvas, job.problem, MARGIN, y, contentWidth, paint(13f, MUTED), 18f)
        }
        y += 18f

        fun section(title: String, body: String) {
            if (body.isBlank()) return
            canvas.drawText(title, MARGIN, y, paint(15f, NAVY, bold = true))
            y += 22f
            y = wrapped(canvas, body, MARGIN, y, contentWidth, paint(13f, INK), 19f)
            y += 16f
        }

        section("What we found", job.problem)
        section("Work completed", job.workSummary)
        // Checklist of billed work, so the customer sees exactly what was done.
        if (job.items.isNotEmpty()) {
            canvas.drawText("Work performed", MARGIN, y, paint(15f, NAVY, bold = true))
            y += 24f
            for (item in job.items) {
                canvas.drawText("✓", MARGIN, y, paint(14f, Color.rgb(22, 128, 74), bold = true))
                y = wrapped(canvas, item.name, MARGIN + 24f, y, contentWidth - 24f,
                    paint(13f, INK), 18f) + 4f
            }
            y += 12f
        }
        section("Checked & notes", job.reportNotes)
        section(
            "Result",
            "Service completed. ${job.paymentTerms.ifBlank { settings.paymentTerms }}. " +
                    "Total${if (job.taxRatePercent > 0) "" else " before tax"}: ${money(job.total())}."
        )
        footer(canvas, "This report and the invoice were created from one voice note.")
    }

    private fun trimPercent(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
}
