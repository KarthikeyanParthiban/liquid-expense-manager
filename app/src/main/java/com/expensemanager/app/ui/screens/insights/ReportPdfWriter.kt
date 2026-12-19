package com.expensemanager.app.ui.screens.insights

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.expensemanager.app.core.insights.MonthlyReport
import com.expensemanager.app.core.util.CurrencyFormatter
import com.expensemanager.app.core.util.DateTimeUtils
import java.io.File
import kotlin.math.roundToInt

/** Renders a [MonthlyReport] to a one-page A4 PDF in the app's cache (shared via FileProvider). */
object ReportPdfWriter {

    private const val PAGE_WIDTH = 595  // A4 at 72 dpi
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 48f

    fun write(context: Context, report: MonthlyReport): File {
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create())
        val canvas = page.canvas

        val title = Paint().apply { textSize = 22f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(17, 24, 39); isAntiAlias = true }
        val heading = Paint().apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(17, 24, 39); isAntiAlias = true }
        val body = Paint().apply { textSize = 11f; color = Color.rgb(55, 65, 81); isAntiAlias = true }
        val muted = Paint().apply { textSize = 9f; color = Color.rgb(107, 114, 128); isAntiAlias = true }
        val right = Paint(body).apply { textAlign = Paint.Align.RIGHT }
        val bar = Paint().apply { color = Color.rgb(0, 122, 255) }
        val track = Paint().apply { color = Color.rgb(229, 231, 235) }

        var y = MARGIN + 10
        val rightX = PAGE_WIDTH - MARGIN
        canvas.drawText("LQD monthly report", MARGIN, y, muted); y += 24
        canvas.drawText(DateTimeUtils.formatMonthYear(report.monthStart), MARGIN, y, title); y += 30

        fun row(label: String, value: String) {
            canvas.drawText(label, MARGIN, y, body)
            canvas.drawText(value, rightX, y, right)
            y += 17
        }

        canvas.drawText("Summary", MARGIN, y, heading); y += 18
        row("Income", CurrencyFormatter.format(report.income))
        row("Spending", CurrencyFormatter.format(report.spend))
        row("Net", signedAmount(report.net))
        report.savingsRate?.let {
            if (it >= 0) row("Savings rate", "${(it * 100).roundToInt()}%")
            else row("Overspent vs income", "${(-it * 100).roundToInt()}%")
        }
        row(if (report.daysInMonth < 28) "Average daily spend (so far)" else "Average daily spend", CurrencyFormatter.format(report.dailyAverageSpend))
        row("Spending vs previous month", signed(report.spendChange))
        row("Transactions", report.transactionCount.toString())
        y += 12

        if (report.categories.isNotEmpty()) {
            canvas.drawText("Spending by category", MARGIN, y, heading); y += 18
            val barLeft = MARGIN + 170f
            val barRight = rightX - 90f
            for (c in report.categories.take(10)) {
                canvas.drawText(c.category.displayName, MARGIN, y, body)
                canvas.drawRect(barLeft, y - 8, barRight, y - 2, track)
                canvas.drawRect(barLeft, y - 8, barLeft + (barRight - barLeft) * c.share.toFloat(), y - 2, bar)
                canvas.drawText(CurrencyFormatter.format(c.amount), rightX, y, right)
                y += 17
            }
            y += 12
        }

        if (report.topMerchants.isNotEmpty()) {
            canvas.drawText("Top merchants", MARGIN, y, heading); y += 18
            report.topMerchants.forEach { (name, amount) -> row(name.take(40), CurrencyFormatter.format(amount)) }
            y += 12
        }

        if (report.budgets.isNotEmpty()) {
            canvas.drawText("Budgets", MARGIN, y, heading); y += 18
            report.budgets.forEach {
                row(it.category.displayName, "${CurrencyFormatter.format(it.spent)} of ${CurrencyFormatter.format(it.limit)} (${(it.fraction * 100).roundToInt()}%)")
            }
        }

        canvas.drawText("Generated on device by LQD. No data left your phone.", MARGIN, PAGE_HEIGHT - MARGIN, muted)
        document.finishPage(page)

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "LQD_Report_${DateTimeUtils.formatMonthYear(report.monthStart).replace(' ', '_')}.pdf")
        file.outputStream().use { document.writeTo(it) }
        document.close()
        return file
    }

    private fun signed(amount: Double): String =
        (if (amount > 0) "+" else if (amount < 0) "−" else "") + CurrencyFormatter.format(kotlin.math.abs(amount))
}
