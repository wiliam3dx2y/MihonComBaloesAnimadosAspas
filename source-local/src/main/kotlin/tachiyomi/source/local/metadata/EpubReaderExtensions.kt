package tachiyomi.source.local.metadata

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import mihon.core.archive.EpubReader
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Fills manga and chapter metadata using this epub file's metadata.
 */
fun EpubReader.fillMetadata(manga: SManga, chapter: SChapter) {
    val ref = getPackageHref()
    val doc = getPackageDocument(ref)

    val title = doc.getElementsByTag("dc:title").first()
    val creator = doc.getElementsByTag("dc:creator").first()
    val description = doc.getElementsByTag("dc:description").first()
    var date = doc.getElementsByTag("dc:date").first()
    if (date == null) {
        date = doc.select("meta[property=dcterms:modified]").first()
    }

    val creatorText = creator?.text()?.trim()?.takeUnless(::isPlaceholderMetadata)
    val descriptionText = description?.text()?.trim()?.takeUnless(::isPlaceholderMetadata)
    val titleText = title?.text()?.trim()?.takeUnless(::isPlaceholderMetadata)

    creatorText?.let { manga.author = it }
    descriptionText?.let { manga.description = it }

    titleText?.let { chapter.name = it }

    doc.getElementsByTag("dc:publisher").eachText()
        .map { it.trim() }
        .filterNot(::isPlaceholderMetadata)
        .ifEmpty { listOfNotNull(creatorText) }
        .takeIf { it.isNotEmpty() }
        ?.let { chapter.scanlators = it }

    if (date != null) {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.getDefault())
        try {
            val parsedDate = dateFormat.parse(date.text())
            if (parsedDate != null) {
                chapter.date_upload = parsedDate.time
            }
        } catch (e: ParseException) {
            // Empty
        }
    }
}

private fun isPlaceholderMetadata(value: String): Boolean {
    if (value.isBlank()) return true
    return value.lowercase(Locale.ROOT) in PLACEHOLDER_METADATA_VALUES
}

private val PLACEHOLDER_METADATA_VALUES = setOf(
    "unknown",
    "untitled",
    "desconhecido",
    "sem título",
    "sem titulo",
    "none",
    "n/a",
)
