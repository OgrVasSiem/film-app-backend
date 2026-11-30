package database.importer

import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.imageio.ImageIO

internal class CoverArchive(
    private val source: DataSource
) {
    suspend fun save(
        file: String,
        bytes: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {

        if (!file.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,154}\\.jpg"))) {
            return@withContext false
        }

        if (bytes.isEmpty() || bytes.size > 5 * 1024 * 1024) {
            return@withContext false
        }

        if (!isValidJpeg(bytes)) {
            return@withContext false
        }

        source.connection.use { db ->
            db.prepareStatement(
                """
                INSERT INTO public.media_assets (path, mime_type, data)
                VALUES (?, 'image/jpeg', ?)
                ON CONFLICT (path) DO UPDATE SET
                    mime_type = EXCLUDED.mime_type,
                    data = EXCLUDED.data
                """.trimIndent()
            ).use {
                it.setString(1, "/api/v1/pack-covers/$file")
                it.setBytes(2, bytes)
                it.executeUpdate() > 0
            }
        }
    }

    suspend fun delete(file: String): Boolean =
        withContext(Dispatchers.IO) {
            source.connection.use { db ->
                db.prepareStatement(
                    "DELETE FROM public.media_assets WHERE path = ?"
                ).use { query ->
                    query.setString(1, "/api/v1/pack-covers/$file")
                    query.executeUpdate() > 0
                }
            }
        }
}



private fun isValidJpeg(bytes: ByteArray): Boolean {
    return try {
        ImageIO.createImageInputStream(bytes.inputStream()).use { input ->
            val readers = ImageIO.getImageReaders(input)

            if (!readers.hasNext()) return false

            val reader = readers.next()

            try {
                reader.input = input

                if (!reader.formatName.equals("JPEG", ignoreCase = true)) {
                    return false
                }

                val width = reader.getWidth(0)
                val height = reader.getHeight(0)

                if (width.toLong() * height > 16_000_000L) {
                    return false
                }

                reader.read(0) != null
            } finally {
                reader.dispose()
            }
        }
    } catch (_: IOException) {
        false
    }
}