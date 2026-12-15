package com.hvacvoice.reports

import android.content.Context
import android.graphics.Canvas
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
        writePdf(estimate) { canvas -> drawBill(canvas, job, settings, "Estimate") }
        writePdf(invoice) { canvas -> drawBill(canvas, job, settings, "Invoice") }
        writePdf(report) { canvas -> drawReport(canvas, job, settings) }
        return Triple(estimate, invoice, report)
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

    private fun header(canvas: Canvas, settings: BusinessSettings, title: String, job: Job): Float {
        val band = Paint().apply { color = NAVY }
        canvas.drawRect(0f, 0f, PAGE_W.toFloat(), 96f, band)
        val accent = Paint().apply { color = SKY }
        canvas.drawRect(0f, 96f, PAGE_W.toFloat(), 102f, accent)

        canvas.drawText(settings.businessName.ifBlank { "Your HVAC Company" },
            MARGIN, 44f, paint(21f, Color.WHITE, bold = true))
        val contact = listOf(settings.phone, settings.email, settings.address)
            .filter { it.isNotBlank() }.joinToString("  •  ")
        if (contact.isNotEmpty()) {
            canvas.drawText(contact, MARGIN, 68f, paint(11f, Color.rgb(205, 239, 253)))
        }
        val titlePaint = paint(26f, Color.WHITE, bold = true)
        val titleWidth = titlePaint.measureText(title)
        canvas.drawText(title, PAGE_W - MARGIN - titleWidth, 50f, titlePaint)
        val meta = "${dateText(job.createdAt)}  •  #${1000 + (job.id % 9000)}"
        val metaPaint = paint(11f, Color.rgb(205, 239, 253))
        canvas.drawText(meta, PAGE_W - MARGIN - metaPaint.measureText(meta), 72f, metaPaint)
        return 138f
    }

    private fun footer(canvas: Canvas, text: String) {
        val linePaint = Paint().apply { color = LINE; strokeWidth = 1f }
        canvas.drawLine(MARGIN, PAGE_H - 56f, PAGE_W - MARGIN, PAGE_H - 56f, linePaint)
        canvas.drawText(text, MARGIN, PAGE_H - 36f, paint(10.5f, MUTED))
    }

    private fun drawBill(canvas: Canvas, job: Job, settings: BusinessSettings, title: String) {
        var y = header(canvas, settings, title, job)
        val contentWidth = PAGE_W - MARGIN * 2

        canvas.drawText("BILLED TO", MARGIN, y, paint(10f, MUTED, bold = true))
        canvas.drawText("PAYMENT", PAGE_W - MARGIN - 170f, y, paint(10f, MUTED, bold = true))
        y += 22f
        canvas.drawText(job.customer.ifBlank { "Customer" }, MARGIN, y, paint(16f, INK, bold = true))
        val terms = job.paymentTerms.ifBlank { settings.paymentTerms }
        canvas.drawText(terms, PAGE_W - MARGIN - 170f, y, paint(13f, INK, bold = true))
        y += 20f
        if (job.problem.isNotBlank()) {
            y = wrapped(canvas, job.problem, MARGIN, y, contentWidth, paint(12.5f, MUTED), 17f)
        }
        y += 14f

        // Item table
        val headPaint = paint(10.5f, MUTED, bold = true)
        canvas.drawText("DESCRIPTION", MARGIN, y, headPaint)
        val amountLabel = "AMOUNT"
        canvas.drawText(amountLabel, PAGE_W - MARGIN - headPaint.measureText(amountLabel), y, headPaint)
        y += 10f
        val linePaint = Paint().apply { color = LINE; strokeWidth = 1.4f }
        canvas.drawLine(MARGIN, y, PAGE_W - MARGIN, y, linePaint)
        y += 26f
        for (item in job.items) {
            val namePaint = paint(13.5f, INK)
            val priceText = money(item.price)
            val pricePaint = paint(13.5f, INK)
            val nameWidth = contentWidth - pricePaint.measureText(priceText) - 24f
            val afterName = wrapped(canvas, item.name, MARGIN, y, nameWidth, namePaint, 18f)
            canvas.drawText(priceText, PAGE_W - MARGIN - pricePaint.measureText(priceText), y, pricePaint)
            y = maxOf(afterName, y + 18f) + 8f
            val thin = Paint().apply { color = Color.rgb(237, 242, 246); strokeWidth = 1f }
            canvas.drawLine(MARGIN, y - 6f, PAGE_W - MARGIN, y - 6f, thin)
            y += 8f
            if (y > PAGE_H - 220f) break // v1: single page; confirm screen keeps items short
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

        y += 16f
        if (job.workSummary.isNotBlank()) {
            val bg = Paint().apply { color = GREEN_BG }
            val textPaint = paint(12.5f, INK)
            // Measure roughly: 3 lines max for the note box.
            canvas.drawRoundRect(MARGIN, y - 18f, PAGE_W - MARGIN, y + 58f, 12f, 12f, bg)
            wrapped(canvas, "Work completed: ${job.workSummary}",
                MARGIN + 16f, y + 6f, contentWidth - 32f, textPaint, 17f)
            y += 84f
        }
        if (settings.paymentDetails.isNotBlank()) {
            canvas.drawText("How to pay", MARGIN, y, paint(13f, INK, bold = true))
            y += 20f
            y = wrapped(canvas, settings.paymentDetails, MARGIN, y, contentWidth,
                paint(12.5f, MUTED), 17f)
        }
        footer(canvas, "Thank you for your business.  •  Created with HVAC Voice Invoice & Reports")
    }

    private fun drawReport(canvas: Canvas, job: Job, settings: BusinessSettings) {
        var y = header(canvas, settings, "Service Report", job)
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
