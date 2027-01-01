package com.filezy.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * A file's icon: a solid rounded tile in the category color with the extension on it (like "PDF").
 * Archives get a flat yellow page with a zipper, and their format on the band (ZIP, 7Z, RAR ...).
 * Code files get a </> page in the language's color with its name; text files (Markdown, JSON, config, table, log, subtitle ...) have their own mark.
 * The paint is shared (drawing happens on the UI thread only), so creating one per row costs almost nothing.
 */
class ExtIconDrawable(
    ext: String,
    private val color: Int,
    private val face: Typeface,
    private val page: IconPage? = null
) : Drawable() {

    private val label = page?.name
        ?: (if (page != null) LANGUAGES[ext.lowercase()] else null)
        ?: ext.uppercase().take(4)
    private var alphaValue = 255
    private var ink = Color.WHITE
    private var filter: ColorFilter? = null

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        if (page != null) {
            drawPage(canvas, side, page)
            return
        }
        val l = b.exactCenterX() - side / 2f
        val t = b.exactCenterY() - side / 2f
        paint.color = color
        paint.alpha = alphaValue
        paint.colorFilter = filter
        val radius = side * 0.27f
        canvas.drawRoundRect(l, t, l + side, t + side, radius, radius, paint)
        if (label.isEmpty()) return
        paint.color = Color.WHITE
        paint.alpha = alphaValue
        paint.typeface = face
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = side * (if (label.length > 3) 0.23f else 0.27f)
        canvas.drawText(label, b.exactCenterX(), b.exactCenterY() + paint.textSize * 0.36f, paint)
    }

    /** Drawn on a 108 x 108 grid; the page (x 17..91, y 6..99) is centred in the bounds. */
    private fun drawPage(canvas: Canvas, side: Float, p: IconPage) {
        val save = canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        canvas.scale(side / 96f, side / 96f)
        ink = p.style.mark
        canvas.translate(-54f, -52.5f)

        use(p.style.body)
        canvas.drawPath(sheet, paint)
        use(p.style.fold)
        canvas.drawPath(fold, paint)
        when (p.style) {
            IconStyle.ARCHIVE -> drawZipper(canvas)
            IconStyle.JSON -> drawMark(canvas, "{:}", 32f, 57f)
            IconStyle.MARKDOWN -> {
                drawStrokes(canvas, checkMarks, 4f)
                drawStrokes(canvas, checkLines, 5f)
            }
            IconStyle.TEXT -> drawStrokes(canvas, textLines, 5f)
            IconStyle.CONFIG -> drawGear(canvas, p.style.body)
            IconStyle.TABLE -> drawStrokes(canvas, tableMark, 4f)
            IconStyle.LOG -> drawLog(canvas)
            IconStyle.SUBTITLE -> drawStrokes(canvas, subtitleMark, 4f)
            IconStyle.PDF -> drawPdf(canvas)
            IconStyle.WORD -> drawStrokes(canvas, textLines, 5f)
            IconStyle.SHEET -> drawStrokes(canvas, tableMark, 4f)
            IconStyle.SLIDES -> drawBars(canvas)
            IconStyle.DISK, IconStyle.IMG -> drawDisk(canvas, p.style.body)
            IconStyle.BINARY -> drawChip(canvas, p.style.body)
            IconStyle.DATABASE -> drawStrokes(canvas, dbMark, 4f)
            IconStyle.FONT -> drawMark(canvas, "Aa", 34f, 59f)
            IconStyle.AUDIO -> drawNote(canvas)
            IconStyle.VIDEO -> drawPlay(canvas, p.style.body)
            else -> drawStrokes(canvas, codeMark, 6f)
        }

        // band with the format or language name, made smaller until a long name fits
        use(p.style.band)
        canvas.drawRect(17f, 74f, 91f, 92f, paint)
        if (label.isNotEmpty()) {
            use(p.style.text)
            paint.typeface = face
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 16f
            val width = paint.measureText(label)
            if (width > 68f) paint.textSize = 16f * 68f / width
            canvas.drawText(label, 54f, 83f + paint.textSize * 0.36f, paint)
        }
        canvas.restoreToCount(save)
    }

    /** Zipper: tape, teeth, then the pull. */
    private fun drawZipper(canvas: Canvas) {
        use(BROWN)
        canvas.drawRoundRect(36f, 6f, 52f, 47f, 2f, 2f, paint)
        use(Color.WHITE)
        for (i in 0 until 8) {
            val x = if (i % 2 == 0) 39f else 43f
            val y = 8f + i * 5f
            canvas.drawRoundRect(x, y, x + 6f, y + 3f, 1f, 1f, paint)
        }
        use(CREAM)
        canvas.drawRoundRect(38f, 44f, 50f, 53f, 3f, 3f, paint)
        canvas.drawRoundRect(39f, 51f, 49f, 69f, 5f, 5f, paint)
        use(BROWN)
        canvas.drawRoundRect(42f, 59f, 46f, 66f, 2f, 2f, paint)
    }

    private fun drawGear(canvas: Canvas, hole: Int) {
        use(ink)
        for (i in 0 until 8) {
            val s = canvas.save()
            canvas.rotate(i * 45f, 54f, 48f)
            canvas.drawRoundRect(49f, 26f, 59f, 38f, 3f, 3f, paint)
            canvas.restoreToCount(s)
        }
        canvas.drawCircle(54f, 48f, 16f, paint)
        use(hole)
        canvas.drawCircle(54f, 48f, 6f, paint)
    }

    /** A title block with two lines under it. */
    private fun drawPdf(canvas: Canvas) {
        use(ink)
        canvas.drawRoundRect(30f, 30f, 78f, 48f, 4f, 4f, paint)
        canvas.drawRoundRect(30f, 54f, 78f, 59f, 2.5f, 2.5f, paint)
        canvas.drawRoundRect(30f, 63f, 62f, 68f, 2.5f, 2.5f, paint)
    }

    private fun drawBars(canvas: Canvas) {
        use(ink)
        canvas.drawRoundRect(31f, 50f, 43f, 66f, 3f, 3f, paint)
        canvas.drawRoundRect(48f, 32f, 60f, 66f, 3f, 3f, paint)
        canvas.drawRoundRect(65f, 42f, 77f, 66f, 3f, 3f, paint)
    }

    private fun drawDisk(canvas: Canvas, hole: Int) {
        use(ink)
        canvas.drawCircle(54f, 47f, 22f, paint)
        use(hole)
        canvas.drawCircle(54f, 47f, 7f, paint)
    }

    /** A chip with three pins on each side. */
    private fun drawChip(canvas: Canvas, core: Int) {
        use(ink)
        for (i in 0 until 3) {
            val d = i * 8f
            canvas.drawRoundRect(44f + d, 26f, 48f + d, 68f, 2f, 2f, paint)
            canvas.drawRoundRect(33f, 37f + d, 75f, 41f + d, 2f, 2f, paint)
        }
        canvas.drawRoundRect(39f, 32f, 69f, 62f, 5f, 5f, paint)
        use(core)
        canvas.drawRoundRect(47f, 40f, 61f, 54f, 2f, 2f, paint)
    }

    /** Two joined music notes. */
    private fun drawNote(canvas: Canvas) {
        drawStrokes(canvas, noteStems, 5f)
        use(ink)
        canvas.drawCircle(38f, 61f, 8f, paint)
        canvas.drawCircle(66f, 57f, 8f, paint)
    }

    private fun drawPlay(canvas: Canvas, triangle: Int) {
        use(ink)
        canvas.drawCircle(54f, 47f, 22f, paint)
        use(triangle)
        canvas.drawPath(playMark, paint)
    }

    /** Three log rows: a dot and a line. */
    private fun drawLog(canvas: Canvas) {
        use(ink)
        for (i in 0 until 3) {
            val y = 34f + i * 13f
            canvas.drawCircle(32f, y, 3.5f, paint)
            canvas.drawRoundRect(40f, y - 2.5f, if (i == 2) 66f else 79f, y + 2.5f, 2.5f, 2.5f, paint)
        }
    }

    private fun drawStrokes(canvas: Canvas, path: Path, width: Float) {
        use(ink)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawMark(canvas: Canvas, mark: String, size: Float, baseline: Float) {
        use(Color.WHITE)
        paint.typeface = face
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size
        canvas.drawText(mark, 54f, baseline, paint)
    }

    private fun use(c: Int) {
        paint.color = c
        paint.alpha = alphaValue
        paint.colorFilter = filter
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        filter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 96

    override fun getIntrinsicHeight(): Int = 96

    companion object {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var mono: Typeface? = null

        private val BROWN = 0xFF8A5200.toInt()
        private val CREAM = 0xFFFFF6D8.toInt()

        private val sheet = Path().apply {
            moveTo(28f, 6f)
            lineTo(68f, 6f)
            lineTo(91f, 29f)
            lineTo(91f, 88f)
            quadTo(91f, 99f, 80f, 99f)
            lineTo(28f, 99f)
            quadTo(17f, 99f, 17f, 88f)
            lineTo(17f, 17f)
            quadTo(17f, 6f, 28f, 6f)
            close()
        }
        private val fold = Path().apply {
            moveTo(68f, 6f)
            lineTo(91f, 29f)
            lineTo(76f, 29f)
            quadTo(68f, 29f, 68f, 21f)
            close()
        }

        private val codeMark = Path().apply {
            moveTo(40f, 34f)
            lineTo(28f, 47f)
            lineTo(40f, 60f)
            moveTo(68f, 34f)
            lineTo(80f, 47f)
            lineTo(68f, 60f)
            moveTo(60f, 31f)
            lineTo(48f, 63f)
        }
        private val textLines = Path().apply {
            moveTo(30f, 32f)
            lineTo(60f, 32f)
            moveTo(30f, 42f)
            lineTo(78f, 42f)
            moveTo(30f, 52f)
            lineTo(78f, 52f)
            moveTo(30f, 62f)
            lineTo(62f, 62f)
        }

        private val checkMarks = Path().apply {
            for (i in 0 until 3) {
                val y = 33f + i * 15f
                moveTo(29f, y)
                lineTo(33f, y + 4f)
                lineTo(40f, y - 4f)
            }
        }
        private val checkLines = Path().apply {
            for (i in 0 until 3) {
                val y = 33f + i * 15f
                moveTo(50f, y)
                lineTo(77f, y)
            }
        }
        private val dbMark = Path().apply {
            addOval(34f, 28f, 74f, 40f, Path.Direction.CW)
            moveTo(34f, 34f)
            lineTo(34f, 60f)
            quadTo(34f, 66f, 54f, 66f)
            quadTo(74f, 66f, 74f, 60f)
            lineTo(74f, 34f)
            moveTo(34f, 47f)
            quadTo(34f, 53f, 54f, 53f)
            quadTo(74f, 53f, 74f, 47f)
        }
        private val noteStems = Path().apply {
            moveTo(44f, 61f)
            lineTo(44f, 34f)
            lineTo(72f, 29f)
            lineTo(72f, 57f)
        }
        private val playMark = Path().apply {
            moveTo(47f, 36f)
            lineTo(66f, 47f)
            lineTo(47f, 58f)
            close()
        }
        private val tableMark = Path().apply {
            addRect(30f, 32f, 78f, 64f, Path.Direction.CW)
            moveTo(30f, 43f)
            lineTo(78f, 43f)
            moveTo(30f, 53f)
            lineTo(78f, 53f)
            moveTo(54f, 32f)
            lineTo(54f, 64f)
        }
        private val subtitleMark = Path().apply {
            addRoundRect(28f, 31f, 80f, 65f, 6f, 6f, Path.Direction.CW)
            moveTo(36f, 48f)
            lineTo(47f, 48f)
            moveTo(55f, 48f)
            lineTo(72f, 48f)
            moveTo(36f, 56f)
            lineTo(61f, 56f)
        }

        /** Files that are not code: extension to the mark, color and band name. */
        private val KNOWN_FILES: Map<String, IconPage> = HashMap<String, IconPage>().apply {
            fun add(style: IconStyle, vararg names: Pair<String, String>) {
                for ((ext, name) in names) put(ext, IconPage(style, name))
            }
            add(IconStyle.TEXT, "txt" to "TEXT", "text" to "TEXT", "txt2" to "TEXT", "rtf" to "RTF", "list" to "LIST", "tex" to "TEX")
            add(IconStyle.MARKDOWN, "md" to "MD", "markdown" to "MD")
            add(IconStyle.JSON, "json" to "JSON")
            add(
                IconStyle.CONFIG, "ini" to "INI", "conf" to "CONFIG", "cfg" to "CONFIG", "properties" to "PROPERTIES",
                "prop" to "PROP", "rc" to "RC", "toml" to "TOML", "yml" to "YAML", "yaml" to "YAML", "env" to "ENV",
                "gitignore" to "GITIGNORE"
            )
            add(IconStyle.TABLE, "csv" to "CSV", "tsv" to "TSV")
            add(IconStyle.LOG, "log" to "LOG")
            add(IconStyle.PDF, "pdf" to "PDF")
            add(IconStyle.WORD, "doc" to "WORD", "docx" to "WORD", "odt" to "ODT")
            add(IconStyle.SHEET, "xls" to "EXCEL", "xlsx" to "EXCEL", "ods" to "ODS")
            add(IconStyle.SLIDES, "ppt" to "PPT", "pptx" to "PPT", "odp" to "ODP")
            add(IconStyle.IMG, "img" to "IMG")
            add(IconStyle.DISK, "iso" to "ISO")
            add(IconStyle.BINARY, "dex" to "DEX", "so" to "SO", "bin" to "BIN")
            add(IconStyle.DATABASE, "db" to "DB", "sqlite" to "SQLITE", "sqlite3" to "SQLITE")
            add(IconStyle.FONT, "ttf" to "TTF", "otf" to "OTF", "woff" to "WOFF", "woff2" to "WOFF2")
            add(IconStyle.SUBTITLE, "srt" to "SRT", "vtt" to "VTT", "lrc" to "LYRICS")
        }

        /** Extension to the name shown on the band of a code file. */
        private val LANGUAGES = mapOf(
            "lua" to "LUA", "luau" to "LUAU", "py" to "PYTHON", "pyw" to "PYTHON", "sh" to "BASH", "bash" to "BASH",
            "js" to "JAVASCRIPT", "mjs" to "JAVASCRIPT", "cjs" to "JAVASCRIPT", "jsx" to "REACT", "ts" to "TYPESCRIPT",
            "tsx" to "REACT", "java" to "JAVA", "kt" to "KOTLIN", "kts" to "KOTLIN", "c" to "C", "h" to "C",
            "cpp" to "C++", "hpp" to "C++", "cs" to "C#", "go" to "GO", "rs" to "RUST", "php" to "PHP",
            "rb" to "RUBY", "swift" to "SWIFT", "dart" to "DART", "pl" to "PERL", "r" to "R", "sql" to "SQL",
            "html" to "HTML", "htm" to "HTML", "css" to "CSS", "xml" to "XML", "vue" to "VUE", "smali" to "SMALI",
            "ps1" to "POWERSHELL", "bat" to "BATCH", "gradle" to "GRADLE", "svg" to "SVG", "cmake" to "CMAKE", "mk" to "MAKE"
        )

        private fun codeStyle(x: String): IconStyle = when (x) {
            "lua", "luau" -> IconStyle.LUA
            "py", "pyw" -> IconStyle.PYTHON
            "sh", "bash", "ps1", "bat" -> IconStyle.SHELL
            "js", "mjs", "cjs", "jsx" -> IconStyle.JAVASCRIPT
            "ts", "tsx" -> IconStyle.TYPESCRIPT
            "java", "kt", "kts", "gradle" -> IconStyle.JVM
            "html", "htm", "css", "svg" -> IconStyle.WEB
            else -> IconStyle.CODE
        }

        private fun pageFor(ext: String, category: Int): IconPage? {
            if (category == FileTypes.ARCHIVE) return IconPage(IconStyle.ARCHIVE)
            // shown when there is no album art or video thumbnail
            if (category == FileTypes.AUDIO) return IconPage(IconStyle.AUDIO)
            if (category == FileTypes.VIDEO) return IconPage(IconStyle.VIDEO)
            // pictures and APKs keep their usual icon
            if (category != FileTypes.OTHER && category != FileTypes.DOC) return null
            val x = ext.lowercase()
            return KNOWN_FILES[x] ?: if (x in LANGUAGES) IconPage(codeStyle(x)) else null
        }

        fun of(ctx: Context, ext: String, category: Int): ExtIconDrawable {
            val face = mono ?: (ResourcesCompat.getFont(ctx, R.font.jbm_bold) ?: Typeface.DEFAULT_BOLD).also { mono = it }
            val color = when (category) {
                FileTypes.ARCHIVE -> R.color.fz_arc
                FileTypes.IMAGE -> R.color.fz_img
                FileTypes.VIDEO -> R.color.fz_vid
                FileTypes.AUDIO -> R.color.fz_aud
                FileTypes.APK -> R.color.fz_apk
                FileTypes.DOC -> R.color.fz_doc
                else -> R.color.fz_other
            }
            return ExtIconDrawable(ext, ContextCompat.getColor(ctx, color), face, pageFor(ext, category))
        }
    }
}

/** The colors of a page icon: page, folded corner, name band, name and the mark in the middle. */
enum class IconStyle(
    val body: Int,
    val fold: Int,
    val band: Int,
    val text: Int = 0xFFFFFFFF.toInt(),
    val mark: Int = 0xFFFFFFFF.toInt()
) {
    ARCHIVE(0xFFFFC928.toInt(), 0xFFFFF0B3.toInt(), 0xFF8A5200.toInt(), text = 0xFFFFF6D8.toInt()),
    LUA(0xFF2F6BFF.toInt(), 0xFFBFD2FF.toInt(), 0xFF17379C.toInt()),
    PYTHON(0xFF19B8A6.toInt(), 0xFFC4F3EC.toInt(), 0xFF0A6B60.toInt()),
    SHELL(0xFF2EBE62.toInt(), 0xFFC6F1D4.toInt(), 0xFF157A3A.toInt()),
    JAVASCRIPT(0xFFF7DF1E.toInt(), 0xFFFFF6A8.toInt(), 0xFF323330.toInt(), text = 0xFFF7DF1E.toInt(), mark = 0xFF323330.toInt()),
    TYPESCRIPT(0xFFF0476B.toInt(), 0xFFFFC9D4.toInt(), 0xFFA81E40.toInt()),
    JVM(0xFFD63FA8.toInt(), 0xFFF7C6E8.toInt(), 0xFF8C1F6C.toInt()),
    WEB(0xFFF4622E.toInt(), 0xFFFFD0BF.toInt(), 0xFFA93608.toInt()),
    CODE(0xFF4F6D8F.toInt(), 0xFFC9D6E6.toInt(), 0xFF2C4158.toInt()),
    JSON(0xFFFF8A2A.toInt(), 0xFFFFD9B8.toInt(), 0xFFB84E00.toInt()),
    MARKDOWN(0xFF8B5CF6.toInt(), 0xFFDDD0FF.toInt(), 0xFF4C22B0.toInt()),
    TEXT(0xFF8797B3.toInt(), 0xFFD5DDEA.toInt(), 0xFF55627C.toInt()),
    CONFIG(0xFF8D6E63.toInt(), 0xFFE0D3CE.toInt(), 0xFF5D4037.toInt()),
    TABLE(0xFF0F8A5F.toInt(), 0xFFBDE8D6.toInt(), 0xFF07593C.toInt()),
    LOG(0xFF8A9A2B.toInt(), 0xFFE4EBB4.toInt(), 0xFF59651A.toInt()),
    SUBTITLE(0xFF0891B2.toInt(), 0xFFBCE9F4.toInt(), 0xFF05586D.toInt()),
    PDF(0xFFE53935.toInt(), 0xFFFFCDD2.toInt(), 0xFF9B1B18.toInt()),
    WORD(0xFF1565C0.toInt(), 0xFFC3DBF7.toInt(), 0xFF0B3F78.toInt()),
    SHEET(0xFF1E7E34.toInt(), 0xFFC8E6CE.toInt(), 0xFF10501F.toInt()),
    SLIDES(0xFFD9541E.toInt(), 0xFFF8D2C0.toInt(), 0xFF8F3208.toInt()),
    IMG(0xFFF9C80E.toInt(), 0xFFFFEE9C.toInt(), 0xFF3D3200.toInt(), text = 0xFFF9C80E.toInt(), mark = 0xFF3D3200.toInt()),
    DISK(0xFF607D8B.toInt(), 0xFFD3DEE3.toInt(), 0xFF37474F.toInt()),
    BINARY(0xFF5C6BC0.toInt(), 0xFFD1D6F2.toInt(), 0xFF303F8F.toInt()),
    DATABASE(0xFFC2185B.toInt(), 0xFFF6C2D6.toInt(), 0xFF7E0E3A.toInt()),
    FONT(0xFF00796B.toInt(), 0xFFBFE5E0.toInt(), 0xFF004D44.toInt()),
    AUDIO(0xFFEC407A.toInt(), 0xFFFBCBDB.toInt(), 0xFFA3154A.toInt()),
    VIDEO(0xFF7B1FA2.toInt(), 0xFFE1C4EC.toInt(), 0xFF4A1063.toInt())
}

/** A page icon; [name] replaces the text on the band when it is not the extension or language name. */
class IconPage(val style: IconStyle, val name: String? = null)

/** Draws [base] (a folder) with [badge] (an app icon) in its bottom right corner. */
class BadgedDrawable(private val base: Drawable, private val badge: Drawable?) : Drawable() {

    override fun draw(canvas: Canvas) {
        val b = bounds
        base.bounds = b
        base.draw(canvas)
        val icon = badge ?: return
        val s = (minOf(b.width(), b.height()) * 0.56f).toInt()
        icon.setBounds(b.right - s, b.bottom - s, b.right, b.bottom)
        icon.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        badge?.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        badge?.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 96

    override fun getIntrinsicHeight(): Int = 96
}
