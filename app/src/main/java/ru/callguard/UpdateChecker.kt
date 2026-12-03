package ru.callguard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/*
 * Проверка и установка обновлений Argus.
 *
 * Почему устроено именно так. Репозиторий с исходниками (moe0men/callguard) приватный,
 * поэтому анонимный запрос к
 * https://api.github.com/repos/moe0men/callguard/releases/latest возвращает 404.
 * Встраивать в APK токен нельзя: токен можно извлечь из приложения и получить доступ
 * к приватному репозиторию, поэтому обновления раздаются через публичное зеркало.
 *
 * Схема:
 *  1. CI собирает APK и при выпуске тега v* публикует его в приватном репозитории и
 *     дополнительно в публичном зеркале moe0men/argus-releases: APK в Releases и
 *     манифест latest.json в ветке main.
 *  2. Приложение читает манифест с raw.githubusercontent.com. Публичный репозиторий
 *     отдаётся без авторизации и без лимитов GitHub API, а URL стабилен и не меняется
 *     от релиза к релизу.
 *  3. Если манифест недоступен или битый, используется резервный вариант:
 *     api.github.com/repos/moe0men/argus-releases/releases/latest (репозиторий публичный,
 *     токен не нужен), из ответа берётся ссылка на .apk.
 *
 * Манифест — это внешние данные, а не команды. Ссылка проверяется по схеме, а после
 * скачивания сверяется SHA-256 из манифеста (если он там есть). Установка всё равно
 * проходит через системный диалог Android, поэтому приложение не ставит APK молча.
 */

/**
 * Информация о доступном обновлении.
 *
 * [version] и [url] — минимальный набор, который уже использует UI (вызов
 * `UpdateInfo(version, url)` продолжает компилироваться). Остальные поля добавлены
 * в конец конструктора со значениями по умолчанию, поэтому старые вызовы не ломаются.
 *
 * @param versionCode код версии из манифеста; 0 означает «неизвестен».
 * @param sha256 ожидаемая SHA-256 APK в hex (нижний регистр) или null.
 * @param notes краткий список изменений для показа пользователю.
 * @param sizeBytes ожидаемый размер APK в байтах; 0 означает «неизвестен».
 */
data class UpdateInfo(
    val version: String,
    val url: String,
    val versionCode: Int = 0,
    val sha256: String? = null,
    val notes: String? = null,
    val sizeBytes: Long = 0L,
) {
    /**
     * Дополнительный конструктор для вызова `UpdateInfo(version, versionCode, url)`
     * (порядок полей из манифеста). Старый `UpdateInfo(version, url)` работает через
     * основной конструктор, потому что новые поля имеют значения по умолчанию.
     */
    constructor(version: String, versionCode: Int, url: String) :
        this(version, url, versionCode)
}

/** Проверка и установка обновлений из GitHub Releases через публичное зеркало. */
object UpdateChecker {

    /** Стабильный публичный манифест последней версии (raw.githubusercontent.com, без авторизации). */
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/moe0men/argus-releases/main/latest.json"

    /** Резервный источник: последний релиз публичного зеркала (без токена). */
    const val RELEASES_API =
        "https://api.github.com/repos/moe0men/argus-releases/releases/latest"

    private const val USER_AGENT = "Argus-Android"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val APK_CONNECT_TIMEOUT_MS = 15_000
    private const val APK_READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 64 * 1024

    /** Версия установленного приложения (versionName). */
    fun currentVersion(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    /** Код версии установленного приложения (versionCode). */
    fun currentVersionCode(ctx: Context): Int =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()

    /**
     * Проверяет обновления. Сначала читает публичный манифест, затем — резервный
     * releases/latest. Никогда не бросает исключений: при любой проблеме возвращает null.
     */
    fun latest(): UpdateInfo? = try {
        fetchManifest() ?: fetchReleaseApi()
    } catch (t: Throwable) {
        null
    }

    /** Сравнение версий по строке. Поведение сохранено для существующего UI. */
    fun isNewer(remote: String, current: String): Boolean {
        val a = remote.split(".", "-").mapNotNull { it.toIntOrNull() }
        val b = current.split(".", "-").mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * Сравнение с учётом versionCode. Если известны оба кода версии, решает именно код
     * (это то, что проверяет Android при установке): понижение версии и пересборка
     * той же версии обновлением не считаются. Если код неизвестен — сравниваются строки.
     */
    fun isNewer(remote: UpdateInfo, currentVersion: String, currentVersionCode: Int): Boolean {
        if (remote.versionCode > 0 && currentVersionCode > 0) {
            if (remote.versionCode != currentVersionCode) {
                return remote.versionCode > currentVersionCode
            }
            return false
        }
        return isNewer(remote.version, currentVersion)
    }

    /** Удобная перегрузка для UI: сравнение с установленной версией текущего контекста. */
    fun isNewer(ctx: Context, remote: UpdateInfo): Boolean =
        isNewer(remote, currentVersion(ctx), currentVersionCode(ctx))

    /**
     * Скачивает APK обновления в кэш приложения.
     *
     * @param expectedSha256 ожидаемая SHA-256 (hex); если задана, файл проверяется и при
     * несовпадении удаляется, а вызов завершается исключением.
     * @param onProgress прогресс 0f..1f; 0f в начале и 1f после успешного скачивания.
     * @return готовый файл `cacheDir/updates/update.apk`.
     */
    fun download(
        ctx: Context,
        url: String,
        expectedSha256: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): File = downloadTo(
        dir = File(ctx.cacheDir, "updates").apply { mkdirs() },
        url = url,
        expectedSha256 = expectedSha256,
        onProgress = onProgress,
    )

    /**
     * Ядро скачивания, вынесенное из [download] без привязки к [Context]:
     * так его можно проверить локально (тестовый HTTP-сервер + временный каталог).
     */
    internal fun downloadTo(
        dir: File,
        url: String,
        expectedSha256: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): File {
        val expected = normalizeSha256(expectedSha256)
        require(expectedSha256 == null || expected != null) {
            "Некорректная ожидаемая контрольная сумма SHA-256"
        }

        dir.mkdirs()
        val file = File(dir, "update.apk")
        // Пишем во временный файл, чтобы не затереть предыдущую удачную загрузку
        // и не отдать FileProvider недокачанный APK.
        val temp = File(dir, "update.apk.part")
        temp.delete()

        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.connectTimeout = APK_CONNECT_TIMEOUT_MS
            conn.readTimeout = APK_READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/octet-stream")
            // Без сжатия: Content-Length тогда совпадает с числом записанных байт.
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Cache-Control", "no-cache")

            val code = conn.responseCode
            if (code !in 200..299) {
                error("Не удалось скачать обновление: HTTP $code")
            }

            val total = conn.contentLengthLong
            val digest = if (expected != null) MessageDigest.getInstance("SHA-256") else null
            var written = 0L
            var lastPercent = -1

            onProgress?.invoke(0f)
            conn.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = ((written * 100) / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress?.invoke((written.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (total > 0 && written != total) {
                error("Файл обновления скачан не полностью: $written из $total байт")
            }

            if (expected != null && digest != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                if (!actual.equals(expected, ignoreCase = true)) {
                    error(
                        "Контрольная сумма SHA-256 не совпала: " +
                            "ожидалась $expected, получена $actual"
                    )
                }
            }

            if (file.exists() && !file.delete()) {
                error("Не удалось заменить предыдущий файл обновления")
            }
            if (!temp.renameTo(file)) {
                error("Не удалось сохранить скачанный файл обновления")
            }
            onProgress?.invoke(1f)
            return file
        } catch (t: Throwable) {
            // Не оставляем после себя частично скачанный или битый файл.
            temp.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    /** Установка APK через FileProvider и системный диалог (как раньше). */
    fun install(ctx: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !ctx.packageManager.canRequestPackageInstalls()
        ) {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }

        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Чтение манифеста из публичного зеркала. */
    private fun fetchManifest(): UpdateInfo? {
        val body = readBody(MANIFEST_URL, "application/json") ?: return null
        return parseManifest(body)
    }

    /** Резервный путь: последний релиз публичного зеркала через GitHub API. */
    private fun fetchReleaseApi(): UpdateInfo? {
        val body = readBody(RELEASES_API, "application/vnd.github+json") ?: return null
        return try {
            val json = JSONObject(body)
            val version = json.optString("tag_name").trim().removePrefix("v")
            val assets = json.optJSONArray("assets") ?: return null
            val notes = json.optString("body").trim().ifEmpty { null }
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val url = asset.optString("browser_download_url").trim()
                if (!url.endsWith(".apk", ignoreCase = true)) continue
                return UpdateInfo(
                    version = version,
                    url = url,
                    // В API релиза versionCode нет: приложение сравнит строки версий.
                    versionCode = 0,
                    sha256 = normalizeSha256(asset.optString("digest")),
                    notes = notes,
                    sizeBytes = asset.optLong("size", 0L).coerceAtLeast(0L),
                )
            }
            null
        } catch (t: Throwable) {
            null
        }
    }

    /** Разбор latest.json. Возвращает null, если манифест неполный или битый. */
    private fun parseManifest(body: String): UpdateInfo? = try {
        val json = JSONObject(body)
        val version = json.optString("version").trim().removePrefix("v")
        val url = json.optString("url").trim()
        if (version.isEmpty() || !url.startsWith("http")) {
            null
        } else {
            UpdateInfo(
                version = version,
                url = url,
                versionCode = json.optInt("versionCode", 0).coerceAtLeast(0),
                sha256 = normalizeSha256(json.optString("sha256")),
                notes = json.optString("notes").trim().ifEmpty { null },
                sizeBytes = json.optLong("sizeBytes", 0L).coerceAtLeast(0L),
            )
        }
    } catch (t: Throwable) {
        null
    }

    /** GET-запрос небольшого JSON-документа. Соединение всегда закрывается. */
    private fun readBody(url: String, accept: String): String? {
        val conn = URL(url).openConnection() as? HttpURLConnection ?: return null
        return try {
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode !in 200..299) {
                null
            } else {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } catch (t: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** Оставляет в sha256 только 64 hex-символа (принимает и форму `sha256:<hex>`). */
    private fun normalizeSha256(value: String?): String? {
        val hex = value?.trim()?.lowercase()?.removePrefix("sha256:") ?: return null
        if (hex.length != 64) return null
        return hex.takeIf { candidate -> candidate.all { it in "0123456789abcdef" } }
    }
}
