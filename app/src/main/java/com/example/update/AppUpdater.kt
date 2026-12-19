package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

data class ReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val releasePageUrl: String,
    val apkDownloadUrl: String?,
    val apkAssetName: String?
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface ApkDownloadResult {
    data class Success(val apkFile: File) : ApkDownloadResult
    data class Error(val message: String) : ApkDownloadResult
}

sealed interface ApkInstallResult {
    data object InstallerLaunched : ApkInstallResult
    data object NeedsInstallPermission : ApkInstallResult
    data class Error(val message: String) : ApkInstallResult
}

object AppUpdater {

    const val DEFAULT_REPOSITORY = "neka160925-code/Walkie-off"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val MAX_REDIRECTS = 5

    suspend fun checkForUpdate(
        repository: String = DEFAULT_REPOSITORY,
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val cleanRepo = sanitizeRepository(repository)
        if (!cleanRepo.contains("/") || cleanRepo.startsWith("/") || cleanRepo.endsWith("/")) {
            return@withContext UpdateCheckResult.Error("Formato de repositorio inválido (usa usuario/repo).")
        }

        val apiUrl = "https://api.github.com/repos/$cleanRepo/releases/latest"
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "RadioLinkOffline/${BuildConfig.VERSION_NAME}")
            }

            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return@withContext UpdateCheckResult.UpToDate(currentVersionName)
            }
            if (code !in 200..299) {
                return@withContext UpdateCheckResult.Error("No se pudo consultar GitHub (HTTP $code).")
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val rawTag = json.optString("tag_name").trim()
            if (rawTag.isBlank()) {
                return@withContext UpdateCheckResult.UpToDate(currentVersionName)
            }

            val cleanLocalVersion = normalizeVersionString(currentVersionName)
            val cleanRemoteVersion = normalizeVersionString(rawTag)
            val htmlUrl = json.optString("html_url")
                .ifBlank { "https://github.com/$cleanRepo/releases/latest" }
            val notes = json.optString("body").trim()

            var apkUrl: String? = null
            var apkName: String? = null
            var bestPriority = Int.MAX_VALUE
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val downloadUrl = asset.optString("browser_download_url").trim()
                    if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.startsWith("https://")) {
                        val priority = when {
                            name.equals("app-debug.apk", ignoreCase = true) -> 0
                            name.contains("debug", ignoreCase = true) -> 1
                            else -> 2
                        }
                        if (priority < bestPriority) {
                            bestPriority = priority
                            apkUrl = downloadUrl
                            apkName = name
                            if (priority == 0) break
                        }
                    }
                }
            }

            if (isNewerVersion(cleanRemoteVersion, cleanLocalVersion)) {
                UpdateCheckResult.UpdateAvailable(
                    ReleaseInfo(
                        versionName = cleanRemoteVersion,
                        tagName = rawTag,
                        releaseNotes = notes,
                        releasePageUrl = htmlUrl,
                        apkDownloadUrl = apkUrl,
                        apkAssetName = apkName
                    )
                )
            } else {
                UpdateCheckResult.UpToDate(cleanLocalVersion)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Sin conexión a Internet para buscar actualizaciones.")
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadApkToCache(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): ApkDownloadResult = withContext(Dispatchers.IO) {
        val initialUrl: String = release.apkDownloadUrl?.takeIf { it.startsWith("https://") }
            ?: return@withContext ApkDownloadResult.Error(
                "El lanzamiento v${release.versionName} no contiene un archivo .apk descargable."
            )

        // Remove stale APK update caches before downloading
        context.cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.startsWith("radiolink-update-") || file.name.endsWith(".apk.part"))) {
                runCatching { file.delete() }
            }
        }

        val safeVersion = release.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val tempFile = File(context.cacheDir, "radiolink-update-$safeVersion.apk.part")
        val targetFile = File(context.cacheDir, "radiolink-update-$safeVersion.apk")

        var connection: HttpURLConnection? = null
        try {
            onProgress(0)
            var currentUrl: String = initialUrl
            var redirectCount = 0

            while (true) {
                if (!currentUrl.startsWith("https://")) {
                    return@withContext ApkDownloadResult.Error("URL de descarga no segura.")
                }
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("User-Agent", "RadioLinkOffline/${BuildConfig.VERSION_NAME}")
                }
                connection = conn

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim()
                    conn.disconnect()
                    if (location.isNullOrBlank() || redirectCount >= MAX_REDIRECTS) {
                        return@withContext ApkDownloadResult.Error("Error al seguir redirección de descarga.")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirectCount++
                    continue
                }

                if (code !in 200..299) {
                    return@withContext ApkDownloadResult.Error("Error al descargar el APK (HTTP $code).")
                }
                break
            }

            val activeConn = connection
                ?: return@withContext ApkDownloadResult.Error("No se pudo establecer la descarga.")
            val totalBytes = activeConn.contentLengthLong
            var downloadedBytes = 0L
            var lastReportedProgress = 0

            activeConn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (!coroutineContext.isActive) {
                            runCatching { tempFile.delete() }
                            return@withContext ApkDownloadResult.Error("Descarga cancelada.")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read

                        val percent = if (totalBytes > 0L) {
                            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        } else {
                            ((downloadedBytes / (256 * 1024L)).toInt() * 5).coerceIn(5, 95)
                        }
                        if (percent != lastReportedProgress) {
                            lastReportedProgress = percent
                            onProgress(percent)
                        }
                    }
                    output.fd.sync()
                }
            }

            if (downloadedBytes <= 0L || !tempFile.exists()) {
                runCatching { tempFile.delete() }
                return@withContext ApkDownloadResult.Error("El archivo APK descargado está vacío.")
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            onProgress(100)
            ApkDownloadResult.Success(targetFile)
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            ApkDownloadResult.Error("Error al descargar el APK. Verifica tu conexión a Internet.")
        } finally {
            connection?.disconnect()
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun installDownloadedApk(context: Context, apkFile: File): ApkInstallResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallResult.Error("No se encontró el archivo .apk descargado en caché.")
        }

        if (!canRequestPackageInstalls(context)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return runCatching {
                    context.startActivity(settingsIntent)
                    ApkInstallResult.NeedsInstallPermission
                }.getOrElse {
                    ApkInstallResult.Error("No se pudo abrir los ajustes de instalación de aplicaciones.")
                }
            }
        }

        return runCatching {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            ApkInstallResult.InstallerLaunched
        }.getOrElse {
            ApkInstallResult.Error("No se pudo abrir el instalador nativo de Android.")
        }
    }

    fun sanitizeRepository(raw: String): String {
        return raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .trim('/')
            .ifBlank { DEFAULT_REPOSITORY }
    }

    fun normalizeVersionString(raw: String): String {
        return raw.trim()
            .replaceFirst(Regex("^[vV]+"), "")
            .trim()
            .substringBefore("-")
            .substringBefore("+")
            .trim()
            .ifBlank { "0.0.0" }
    }

    fun isNewerVersion(remoteVersion: String, localVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteVersion)
        val localParts = parseVersionParts(localVersion)
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val remoteNum = remoteParts.getOrElse(i) { 0 }
            val localNum = localParts.getOrElse(i) { 0 }
            if (remoteNum > localNum) return true
            if (remoteNum < localNum) return false
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> {
        return normalizeVersionString(version)
            .split(".")
            .map { segment -> segment.filter { it.isDigit() }.toIntOrNull() ?: 0 }
    }
}
