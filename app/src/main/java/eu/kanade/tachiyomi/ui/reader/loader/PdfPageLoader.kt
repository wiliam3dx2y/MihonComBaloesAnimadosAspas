package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Loader used to load a chapter from a local .pdf file using Android's [PdfRenderer].
 * Pages are rasterized on demand at high resolution and cached on disk for the lifetime of the loader
 * so navigating back and forth is instant and bubble magnification stays sharp.
 */
internal class PdfPageLoader(
    private val context: Context,
    private val file: UniFile,
) : PageLoader() {

    override var isLocal: Boolean = true

    private val renderLock = Any()
    private var renderer: PdfRenderer? = null
    private var tempPdfFile: File? = null
    private val pageCacheDir = File(context.cacheDir, "pdf_pages/${UUID.randomUUID()}")

    override suspend fun getPages(): List<ReaderPage> {
        val pageCount = synchronized(renderLock) {
            check(!isRecycled)
            val pdf = ensureRendererLocked()
            pdf.pageCount
        }
        return (0 until pageCount).map { index ->
            ReaderPage(index).apply {
                stream = { openPageStream(index) }
                status = Page.State.Ready
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        super.recycle()
        synchronized(renderLock) {
            try {
                renderer?.close()
            } catch (_: Throwable) {
            }
            renderer = null
            tempPdfFile?.delete()
            tempPdfFile = null
            pageCacheDir.deleteRecursively()
        }
    }

    private fun openPageStream(pageIndex: Int): InputStream {
        val cachedFile = File(pageCacheDir, "p_$pageIndex.jpg")
        if (cachedFile.isFile) {
            return FileInputStream(cachedFile)
        }

        val renderedFile = synchronized(renderLock) {
            check(!isRecycled) { "PdfPageLoader has been recycled" }
            if (cachedFile.isFile) {
                return@synchronized cachedFile
            }
            if (!pageCacheDir.exists()) {
                pageCacheDir.mkdirs()
            }
            val pdf = ensureRendererLocked()
            renderPageToFileLocked(pdf, pageIndex, cachedFile)
            cachedFile
        }
        return FileInputStream(renderedFile)
    }

    private fun ensureRendererLocked(): PdfRenderer {
        renderer?.let { return it }

        val pfd = try {
            context.contentResolver.openFileDescriptor(file.uri, "r")
        } catch (_: Throwable) {
            null
        }
        val opened = try {
            pfd?.let(::PdfRenderer)
        } catch (_: Throwable) {
            try {
                pfd?.close()
            } catch (_: Throwable) {
            }
            null
        } ?: run {
            // Fallback for non-seekable SAF document providers: copy to a private temp file
            if (!pageCacheDir.exists()) {
                pageCacheDir.mkdirs()
            }
            val copy = File(pageCacheDir, "source.pdf")
            file.openInputStream().use { input ->
                copy.outputStream().use { output -> input.copyTo(output) }
            }
            tempPdfFile = copy
            PdfRenderer(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY))
        }

        renderer = opened
        return opened
    }

    private fun renderPageToFileLocked(pdf: PdfRenderer, pageIndex: Int, outFile: File) {
        pdf.openPage(pageIndex).use { page ->
            val srcW = page.width.coerceAtLeast(1)
            val srcH = page.height.coerceAtLeast(1)
            val shortSide = min(srcW, srcH).toFloat()
            var scale = (TARGET_SHORT_SIDE / shortSide).coerceIn(MIN_SCALE, MAX_SCALE)

            val projectedPixels = srcW.toDouble() * scale * srcH.toDouble() * scale
            if (projectedPixels > MAX_PIXELS) {
                scale *= sqrt(MAX_PIXELS / projectedPixels).toFloat()
            }

            val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
            val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)

            val bitmap = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                val tmpFile = File(outFile.parentFile, "${outFile.name}.tmp")
                tmpFile.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private companion object {
        const val TARGET_SHORT_SIDE = 1600f
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 4f
        const val MAX_PIXELS = 6_500_000.0
        const val JPEG_QUALITY = 92
    }
}
