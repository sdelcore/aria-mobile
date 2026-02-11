package com.aria.app.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.aria.app.data.model.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class UpdateRepository(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {

    suspend fun checkForUpdate(manifestUrl: String): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(manifestUrl).build()
            val response = httpClient.newCall(request).execute()

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("HTTP ${response.code}"))
            }

            val json = JSONObject(response.body?.string() ?: "{}")
            val remoteVersionCode = json.optInt("versionCode", 0)
            val currentVersionCode = getCurrentVersionCode()

            if (remoteVersionCode > currentVersionCode) {
                val updateInfo = UpdateInfo(
                    versionCode = remoteVersionCode,
                    versionName = json.optString("versionName", ""),
                    downloadUrl = json.optString("downloadUrl", ""),
                    sha256 = json.optString("sha256", ""),
                    releaseNotes = json.optString("releaseNotes", "")
                )
                Result.success(updateInfo)
            } else {
                Result.success(null) // No update available
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Gets the cached APK file if it exists and has the correct SHA256.
     */
    fun getCachedApk(updateInfo: UpdateInfo): File? {
        val updateDir = File(context.cacheDir, "updates")
        val apkFile = File(updateDir, "aria-${updateInfo.versionName}.apk")

        if (!apkFile.exists()) return null

        // Verify SHA256 if provided
        if (updateInfo.sha256.isNotBlank()) {
            val actualHash = calculateSha256(apkFile)
            if (!actualHash.equals(updateInfo.sha256, ignoreCase = true)) {
                apkFile.delete()
                return null
            }
        }

        return apkFile
    }

    suspend fun downloadApk(
        updateInfo: UpdateInfo,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            // Check if already cached with correct hash
            getCachedApk(updateInfo)?.let { cachedFile ->
                onProgress(1f)
                return@withContext Result.success(cachedFile)
            }

            val request = Request.Builder().url(updateInfo.downloadUrl).build()
            val response = httpClient.newCall(request).execute()

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("Download failed: HTTP ${response.code}"))
            }

            val contentLength = response.body?.contentLength() ?: -1L
            val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updateDir, "aria-${updateInfo.versionName}.apk")

            response.body?.byteStream()?.use { input ->
                apkFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    var totalBytesRead = 0L
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        totalBytesRead += bytesRead
                        if (contentLength > 0) {
                            onProgress(totalBytesRead.toFloat() / contentLength.toFloat())
                        }
                    }
                }
            }

            // Verify SHA256 if provided
            if (updateInfo.sha256.isNotBlank()) {
                val actualHash = calculateSha256(apkFile)
                if (!actualHash.equals(updateInfo.sha256, ignoreCase = true)) {
                    apkFile.delete()
                    return@withContext Result.failure(Exception("SHA256 verification failed"))
                }
            }

            Result.success(apkFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun getCurrentVersionCode(): Int {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode
            }
        } catch (e: PackageManager.NameNotFoundException) {
            0
        }
    }

    private fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
