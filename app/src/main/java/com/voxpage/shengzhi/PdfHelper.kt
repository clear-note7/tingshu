package com.voxpage.shengzhi

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PdfHelper {

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (!initialized) {
            PDFBoxResourceLoader.init(context.applicationContext)
            initialized = true
        }
    }

    /**
     * 离线提取 PDF 文本，返回 (文本内容, 总页数)
     */
    fun extractTextFromPdf(context: Context, uri: Uri): Pair<String, Int> {
        init(context)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选 PDF 文件")
        input.use { stream ->
            PDDocument.load(stream).use { document ->
                val pageCount = document.numberOfPages
                val stripper = PDFTextStripper()
                stripper.sortByPosition = true
                val rawText = stripper.getText(document) ?: ""
                return Pair(rawText.trim(), pageCount)
            }
        }
    }

    /**
     * 离线生成 A4 中文排版 PDF，返回总页数
     */
    fun exportTextToPdf(
        context: Context,
        outputUri: Uri,
        title: String,
        content: String
    ): Int {
        val pageWidth = 595
        val pageHeight = 842
        val marginX = 48f
        val marginTop = 52f
        val marginBottom = 52f
        val contentWidth = (pageWidth - marginX * 2).toInt()

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1C1917")
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#78716C")
            textSize = 9.5f
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D6D3D1")
            strokeWidth = 0.8f
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1C1917")
            textSize = 11.5f
            typeface = Typeface.DEFAULT
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#78716C")
            textSize = 9f
            textAlign = Paint.Align.CENTER
        }

        val safeTitle = title.trim().ifEmpty { "播音听书 · VoxPage 文档" }
        val safeContent = content.ifEmpty { "（空白文档）" }
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

        val layout = StaticLayout.Builder
            .obtain(safeContent, 0, safeContent.length, bodyPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(5f, 1.25f)
            .setIncludePad(true)
            .build()

        // First pass: calculate line ranges for every page
        val firstPageBodyTop = marginTop + 50f
        val otherPageBodyTop = marginTop + 14f
        val bodyBottomLimit = pageHeight - marginBottom - 16f

        val pageRanges = mutableListOf<Pair<Int, Int>>()
        var lineIdx = 0
        val totalLines = layout.lineCount
        while (lineIdx < totalLines) {
            val isFirst = pageRanges.isEmpty()
            val topY = if (isFirst) firstPageBodyTop else otherPageBodyTop
            val maxBodyHeight = bodyBottomLimit - topY
            val startLine = lineIdx
            val startPixelY = layout.getLineTop(startLine)

            while (lineIdx < totalLines) {
                val endPixelY = layout.getLineBottom(lineIdx)
                if (endPixelY - startPixelY > maxBodyHeight && lineIdx > startLine) {
                    break
                }
                lineIdx++
            }
            pageRanges.add(Pair(startLine, lineIdx))
        }
        if (pageRanges.isEmpty()) {
            pageRanges.add(Pair(0, 0))
        }

        val totalPages = pageRanges.size
        val pdf = PdfDocument()
        try {
            pageRanges.forEachIndexed { idx, (startLine, endLine) ->
                val pageNum = idx + 1
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
                val page = pdf.startPage(pageInfo)
                val canvas = page.canvas

                if (idx == 0) {
                    canvas.drawText(safeTitle, marginX, marginTop + 16f, titlePaint)
                    canvas.drawText("由 播音听书 · VoxPage 导出 · $dateStr", marginX, marginTop + 34f, metaPaint)
                    canvas.drawLine(marginX, marginTop + 42f, pageWidth - marginX, marginTop + 42f, linePaint)
                }

                if (endLine > startLine) {
                    val bodyTop = if (idx == 0) firstPageBodyTop else otherPageBodyTop
                    val startPixelY = layout.getLineTop(startLine).toFloat()
                    val endPixelY = layout.getLineBottom(endLine - 1).toFloat()
                    val sliceHeight = endPixelY - startPixelY

                    canvas.save()
                    canvas.clipRect(
                        marginX,
                        bodyTop,
                        marginX + contentWidth,
                        bodyTop + sliceHeight
                    )
                    canvas.translate(marginX, bodyTop - startPixelY)
                    layout.draw(canvas)
                    canvas.restore()
                }

                canvas.drawText(
                    "第 $pageNum / $totalPages 页",
                    pageWidth / 2f,
                    pageHeight - 28f,
                    footerPaint
                )
                pdf.finishPage(page)
            }

            val out = context.contentResolver.openOutputStream(outputUri)
                ?: throw IllegalStateException("无法写入目标 PDF 文件")
            out.use { pdf.writeTo(it) }
            return totalPages
        } finally {
            pdf.close()
        }
    }
}
