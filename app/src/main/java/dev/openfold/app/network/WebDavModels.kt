package dev.openfold.app.network

data class SpaceDrive(
    val id: String,
    val name: String,
    val driveType: String,
    val webDavUrl: String,
    val description: String = ""
)

data class RemoteEntry(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val etag: String,
    val fileId: String,
    val contentLength: Long,
    val lastModifiedEpochMs: Long,
    val sha1Checksum: String? = null
)

data class PropfindResult(
    val root: RemoteEntry,
    val children: List<RemoteEntry>
)

sealed interface UploadResult {
    data class Success(val newEtag: String?) : UploadResult
    data object PreconditionFailed : UploadResult
}

sealed interface DeleteResult {
    data object Deleted : DeleteResult
    data object PreconditionFailed : DeleteResult
}
