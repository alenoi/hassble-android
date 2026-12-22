package dev.eigger.hassble.ext.diag

import dev.eigger.hassble.config.ConfigLoader
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Uploads a report file with the HA media source API
 * (`POST /api/media_source/local_source/upload`). The token must belong to an admin user,
 * and the HA media folder `local` must exist.
 * HA accepts only image, video and audio parts, so the part header says `image/png`.
 * The file keeps its name and its bytes. Probe of 2026-12-22 on the HA of the project:
 * `application/gzip`, `application/octet-stream` and `application/pdf` get HTTP 400,
 * `image/png` gets 200 for a `.json.gz` file. A second upload of the same name
 * replaces the file, so a repeated upload is safe (ext/trip/TripUploader.kt).
 */
class ReportUploader(private val http: OkHttpClient = ConfigLoader.sharedHttpClient) {
    /** Returns null on success, else a short reason. The reason holds no URL and no token. */
    fun upload(restBase: String, token: String, mediaDir: String, fileName: String, bytes: ByteArray): String? {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            // HA reads the parts in this order: media_content_id, then file.
            .addFormDataPart("media_content_id", "media-source://media_source/local/$mediaDir")
            .addFormDataPart("file", fileName, bytes.toRequestBody("image/png".toMediaType()))
            .build()
        val request = Request.Builder()
            .url("$restBase/api/media_source/local_source/upload")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        return try {
            http.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) null else "HTTP ${resp.code}"
            }
        } catch (e: IOException) {
            e.javaClass.simpleName
        } catch (e: IllegalArgumentException) {
            "bad URL"
        }
    }
}
