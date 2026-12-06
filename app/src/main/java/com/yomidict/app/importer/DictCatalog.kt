package com.yomidict.app.importer

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class DownloadableDict(
    val id: String,
    val title: String,
    val matchTitle: String,
    val subtitle: String,
    val sizeLabel: String,
    val fileName: String,
    val url: String
)

object DictCatalog {
    private const val BASE = "https://github.com/sniper02z/yomidict-android/releases/download/v1.0.0"

    val BUILTIN: List<DownloadableDict> = listOf(
        DownloadableDict(
            id = "warodai",
            title = "WARODAI",
            matchTitle = "WARODAI",
            subtitle = "Большой японско-русский словарь (97 тыс. статей + фразы, оригинал warodai.txt)",
            sizeLabel = "19.5 МБ",
            fileName = "warodai.txt",
            url = "$BASE/warodai.txt"
        ),
        DownloadableDict(
            id = "jmdict_ru",
            title = "JMdict-RU",
            matchTitle = "JMdict-RU",
            subtitle = "Полный современный словарь + примеры Tatoeba (219 тыс. статей)",
            sizeLabel = "20.4 МБ",
            fileName = "jmdict_ru_full.zip",
            url = "$BASE/jmdict_ru_full.zip"
        ),
        DownloadableDict(
            id = "kanjidic2_ru",
            title = "KANJIDIC2-RU",
            matchTitle = "KANJIDIC2-RU",
            subtitle = "Словарь кандзи: чтения, значения, черты, ключи (13 тыс. иероглифов)",
            sizeLabel = "0.3 МБ",
            fileName = "kanjidic2_ru.zip",
            url = "$BASE/kanjidic2_ru.zip"
        ),
        DownloadableDict(
            id = "jmnedict_ru",
            title = "JMnedict-RU",
            matchTitle = "JMnedict-RU",
            subtitle = "Имена, фамилии, топонимы, станции и организации (743 тыс. записей)",
            sizeLabel = "22.4 МБ",
            fileName = "jmnedict_ru.zip",
            url = "$BASE/jmnedict_ru.zip"
        )
    )

    fun downloadToCache(
        context: Context,
        item: DownloadableDict,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File {
        val outFile = File(context.cacheDir, "dl_${item.fileName}")
        var currentUrl = item.url
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (true) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20000
                    readTimeout = 60000
                    setRequestProperty("User-Agent", "YomiDict-Android/1.0")
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location")
                    conn.disconnect()
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    if (redirects > 8) throw IllegalStateException("Too many redirects")
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code при скачивании ${item.fileName}")
                }
                break
            }

            val total = conn!!.contentLengthLong
            var downloaded = 0L
            var lastReport = 0L
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (downloaded - lastReport >= 131072 || downloaded == total) {
                            lastReport = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            onProgress(downloaded, total)
            return outFile
        } catch (e: Exception) {
            outFile.delete()
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    fun fileToUri(file: File): Uri = Uri.fromFile(file)
}
