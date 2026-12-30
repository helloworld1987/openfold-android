package dev.openfold.app.network

import dev.openfold.app.auth.OidcAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException

class OpenCloudHttpException(val code: Int, message: String) : IOException(message)

class OpenCloudApi(
    private val authManager: OidcAuthManager,
    private val httpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Lists all OpenCloud Spaces (Personal, Project Spaces, Shares) via LibreGraph.
     */
    suspend fun listSpaces(): List<SpaceDrive> = withContext(Dispatchers.IO) {
        val serverUrl = authManager.currentServerUrl()
            ?: throw IOException("Kein OpenCloud-Server konfiguriert")
        val url = "$serverUrl/graph/v1.0/me/drives"

        executeAuthenticated { token ->
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .get()
                .build()
        }.use { resp ->
            if (!resp.isSuccessful) {
                throw OpenCloudHttpException(resp.code, "Spaces laden fehlgeschlagen (HTTP ${resp.code})")
            }
            val body = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val values = root["value"]?.jsonArray ?: return@withContext emptyList()

            values.mapNotNull { elem ->
                val obj = elem.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.content ?: id
                val driveType = obj["driveType"]?.jsonPrimitive?.content ?: "project"
                val description = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val webDavUrl = obj["root"]?.jsonObject?.get("webDavUrl")?.jsonPrimitive?.content
                    ?: obj["webDavUrl"]?.jsonPrimitive?.content
                    ?: "$serverUrl/dav/spaces/$id"

                SpaceDrive(
                    id = id,
                    name = name,
                    driveType = driveType,
                    webDavUrl = webDavUrl.trimEnd('/'),
                    description = description
                )
            }.sortedWith(
                compareBy<SpaceDrive> {
                    when (it.driveType) {
                        "personal" -> 0
                        "project" -> 1
                        else -> 2
                    }
                }.thenBy { it.name.lowercase() }
            )
        }
    }

    /**
     * Issues a WebDAV PROPFIND (Depth 0 for ultra-fast Tree-ETag check, Depth 1 for directory listing).
     */
    suspend fun propfind(
        spaceDavBaseUrl: String,
        relativePath: String,
        depth: Int
    ): PropfindResult = withContext(Dispatchers.IO) {
        val targetUrl = buildDavUrl(spaceDavBaseUrl, relativePath)
        val reqBody = PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE)

        executeAuthenticated { token ->
            Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $token")
                .header("Depth", depth.toString())
                .method("PROPFIND", reqBody)
                .build()
        }.use { resp ->
            if (resp.code != 207 && !resp.isSuccessful) {
                throw OpenCloudHttpException(
                    resp.code,
                    "PROPFIND fehlgeschlagen für '$relativePath' (HTTP ${resp.code})"
                )
            }
            val body = resp.body ?: throw IOException("Leere PROPFIND-Antwort")
            body.charStream().use { reader ->
                WebDavParser.parsePropfind(reader, targetUrl)
            }
        }
    }

    suspend fun listSubdirectories(spaceDavBaseUrl: String, relativePath: String): List<RemoteEntry> {
        return propfind(spaceDavBaseUrl, relativePath, depth = 1)
            .children
            .filter { it.isDirectory }
    }

    suspend fun mkcol(spaceDavBaseUrl: String, relativePath: String) = withContext(Dispatchers.IO) {
        val targetUrl = buildDavUrl(spaceDavBaseUrl, relativePath)
        executeAuthenticated { token ->
            Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $token")
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
        }.use { resp ->
            // 201 Created or 405 Method Not Allowed (already exists)
            if (resp.code != 201 && resp.code != 405 && !resp.isSuccessful) {
                throw OpenCloudHttpException(
                    resp.code,
                    "Ordner erstellen fehlgeschlagen für '$relativePath' (HTTP ${resp.code})"
                )
            }
        }
    }

    suspend fun downloadFile(
        spaceDavBaseUrl: String,
        relativePath: String,
        destTempFile: File
    ): String? = withContext(Dispatchers.IO) {
        val targetUrl = buildDavUrl(spaceDavBaseUrl, relativePath)
        executeAuthenticated { token ->
            Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        }.use { resp ->
            if (!resp.isSuccessful) {
                throw OpenCloudHttpException(
                    resp.code,
                    "Download fehlgeschlagen für '$relativePath' (HTTP ${resp.code})"
                )
            }
            val body = resp.body ?: throw IOException("Leerer Download-Body")
            destTempFile.parentFile?.mkdirs()
            body.byteStream().use { input ->
                destTempFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            resp.header("ETag")?.let { WebDavParser.stripQuotes(it) }
        }
    }

    suspend fun uploadFile(
        spaceDavBaseUrl: String,
        relativePath: String,
        sourceFile: File,
        expectedRemoteEtag: String?,
        createOnly: Boolean = false
    ): UploadResult = withContext(Dispatchers.IO) {
        val targetUrl = buildDavUrl(spaceDavBaseUrl, relativePath)
        val mtimeSeconds = (sourceFile.lastModified() / 1000L).coerceAtLeast(1L)

        executeAuthenticated { token ->
            val builder = Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $token")
                .header("X-OC-Mtime", mtimeSeconds.toString())
                .put(sourceFile.asRequestBody(OCTET_STREAM))

            if (!expectedRemoteEtag.isNullOrBlank()) {
                builder.header("If-Match", "\"$expectedRemoteEtag\"")
            } else if (createOnly) {
                builder.header("If-None-Match", "*")
            }
            builder.build()
        }.use { resp ->
            when {
                resp.code == 412 -> UploadResult.PreconditionFailed
                resp.isSuccessful -> {
                    val newEtag = resp.header("ETag")?.let { WebDavParser.stripQuotes(it) }
                    UploadResult.Success(newEtag)
                }
                else -> throw OpenCloudHttpException(
                    resp.code,
                    "Upload fehlgeschlagen für '$relativePath' (HTTP ${resp.code})"
                )
            }
        }
    }

    suspend fun deleteRemote(
        spaceDavBaseUrl: String,
        relativePath: String,
        expectedRemoteEtag: String?
    ): DeleteResult = withContext(Dispatchers.IO) {
        val targetUrl = buildDavUrl(spaceDavBaseUrl, relativePath)
        executeAuthenticated { token ->
            val builder = Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $token")
                .delete()
            if (!expectedRemoteEtag.isNullOrBlank()) {
                builder.header("If-Match", "\"$expectedRemoteEtag\"")
            }
            builder.build()
        }.use { resp ->
            when {
                resp.code == 412 -> DeleteResult.PreconditionFailed
                resp.code == 404 || resp.isSuccessful -> DeleteResult.Deleted
                else -> throw OpenCloudHttpException(
                    resp.code,
                    "Löschen fehlgeschlagen für '$relativePath' (HTTP ${resp.code})"
                )
            }
        }
    }

    private suspend fun executeAuthenticated(buildRequest: (String) -> Request): Response {
        val token = authManager.getValidAccessToken(forceRefresh = false)
        val firstResp = httpClient.newCall(buildRequest(token)).execute()
        if (firstResp.code != 401) {
            return firstResp
        }
        firstResp.close()
        val refreshedToken = authManager.getValidAccessToken(forceRefresh = true)
        return httpClient.newCall(buildRequest(refreshedToken)).execute()
    }

    companion object {
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val OCTET_STREAM = "application/octet-stream".toMediaType()

        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
  <d:prop>
    <d:getetag/>
    <d:getlastmodified/>
    <d:getcontentlength/>
    <d:resourcetype/>
    <oc:id/>
    <oc:checksums/>
  </d:prop>
</d:propfind>"""

        fun buildDavUrl(spaceDavBaseUrl: String, relativePath: String): String {
            val cleanBase = spaceDavBaseUrl.trimEnd('/')
            val cleanRel = relativePath.trim('/')
            if (cleanRel.isEmpty()) return cleanBase

            val builder = cleanBase.toHttpUrl().newBuilder()
            for (segment in cleanRel.split('/')) {
                if (segment.isNotEmpty()) {
                    builder.addPathSegment(segment)
                }
            }
            return builder.build().toString()
        }
    }
}
