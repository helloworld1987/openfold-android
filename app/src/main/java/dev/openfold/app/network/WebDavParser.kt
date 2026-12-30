package dev.openfold.app.network

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Reader
import java.net.URI
import java.net.URLDecoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Streaming WebDAV PROPFIND XML parser tailored for OpenCloud / oCIS responses.
 */
object WebDavParser {

    fun parsePropfind(
        reader: Reader,
        queriedUrl: String
    ): PropfindResult {
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val parser = factory.newPullParser()
        parser.setInput(reader)

        val basePath = normalizeDecodedPath(extractUrlPath(queriedUrl))
        val entries = mutableListOf<ParsedResponse>()

        var currentHref: String? = null
        var inPropstat = false
        var statusOk = false
        var isCollection = false
        var etag = ""
        var fileId = ""
        var contentLength = 0L
        var lastModifiedMs = 0L
        var sha1: String? = null

        var currentTag: String? = null
        var inResourcetype = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase()
                    currentTag = name
                    when (name) {
                        "response" -> {
                            currentHref = null
                            inPropstat = false
                            statusOk = false
                            isCollection = false
                            etag = ""
                            fileId = ""
                            contentLength = 0L
                            lastModifiedMs = 0L
                            sha1 = null
                        }
                        "propstat" -> {
                            inPropstat = true
                            statusOk = false
                        }
                        "resourcetype" -> inResourcetype = true
                        "collection" -> if (inResourcetype) isCollection = true
                    }
                }

                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (currentTag) {
                            "href" -> currentHref = text
                            "status" -> if (inPropstat) {
                                statusOk = text.contains(" 200 ")
                            }
                            "getetag" -> etag = stripQuotes(text)
                            "id", "fileid" -> if (fileId.isEmpty()) fileId = text
                            "getcontentlength" -> contentLength = text.toLongOrNull() ?: 0L
                            "getlastmodified" -> lastModifiedMs = parseHttpDate(text)
                            "checksum" -> {
                                val parsedSha1 = extractSha1(text)
                                if (parsedSha1 != null) sha1 = parsedSha1
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val name = parser.name.lowercase()
                    when (name) {
                        "resourcetype" -> inResourcetype = false
                        "propstat" -> inPropstat = false
                        "response" -> {
                            val href = currentHref
                            if (href != null) {
                                entries += ParsedResponse(
                                    hrefPath = normalizeDecodedPath(extractUrlPath(href)),
                                    isDirectory = isCollection,
                                    etag = etag,
                                    fileId = fileId,
                                    contentLength = contentLength,
                                    lastModifiedMs = lastModifiedMs,
                                    sha1 = sha1
                                )
                            }
                        }
                    }
                    currentTag = null
                }
            }
            eventType = parser.next()
        }

        var rootEntry: RemoteEntry? = null
        val children = mutableListOf<RemoteEntry>()

        for (item in entries) {
            if (item.hrefPath == basePath) {
                rootEntry = RemoteEntry(
                    relativePath = "",
                    name = item.hrefPath.substringAfterLast('/'),
                    isDirectory = item.isDirectory,
                    etag = item.etag,
                    fileId = item.fileId,
                    contentLength = item.contentLength,
                    lastModifiedEpochMs = item.lastModifiedMs,
                    sha1Checksum = item.sha1
                )
            } else {
                val prefix = if (basePath.isEmpty()) "" else "$basePath/"
                val rel = if (item.hrefPath.startsWith(prefix)) {
                    item.hrefPath.removePrefix(prefix).trim('/')
                } else {
                    item.hrefPath.substringAfterLast('/').trim('/')
                }
                if (rel.isNotEmpty()) {
                    children += RemoteEntry(
                        relativePath = rel,
                        name = rel.substringAfterLast('/'),
                        isDirectory = item.isDirectory,
                        etag = item.etag,
                        fileId = item.fileId,
                        contentLength = item.contentLength,
                        lastModifiedEpochMs = item.lastModifiedMs,
                        sha1Checksum = item.sha1
                    )
                }
            }
        }

        val resolvedRoot = rootEntry ?: RemoteEntry(
            relativePath = "",
            name = basePath.substringAfterLast('/'),
            isDirectory = true,
            etag = "",
            fileId = "",
            contentLength = 0L,
            lastModifiedEpochMs = 0L
        )

        return PropfindResult(
            root = resolvedRoot,
            children = children.sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        )
    }

    private data class ParsedResponse(
        val hrefPath: String,
        val isDirectory: Boolean,
        val etag: String,
        val fileId: String,
        val contentLength: Long,
        val lastModifiedMs: Long,
        val sha1: String?
    )

    internal fun stripQuotes(raw: String): String {
        return raw.trim().removePrefix("W/").trim().removeSurrounding("\"")
    }

    private fun extractSha1(checksumText: String): String? {
        // OpenCloud format e.g. "SHA1:2fd4e1c67a2d28fced849ee1bb76e7391b93eb12 MD5:..."
        val tokens = checksumText.split(' ', '\n', '\t')
        for (token in tokens) {
            if (token.startsWith("SHA1:", ignoreCase = true)) {
                return token.substring(5).trim().lowercase()
            }
        }
        return null
    }

    private fun extractUrlPath(urlOrPath: String): String {
        return runCatching {
            val uri = URI(urlOrPath)
            uri.rawPath ?: urlOrPath
        }.getOrElse { urlOrPath }
    }

    internal fun normalizeDecodedPath(rawPath: String): String {
        val decoded = runCatching {
            // Preserve literal '+' signs in file names when decoding URL paths
            URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
        }.getOrElse { rawPath }
        return decoded.trim('/')
    }

    internal fun parseHttpDate(raw: String): Long {
        return runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }
}
