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

        val extension = file.substringAfterLast('.', "")
        if (!file.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,154}\\.(png|jpg|jpeg|webp)"))) {
            return@withContext false
        }

        if (bytes.isEmpty() || bytes.size > 5 * 1024 * 1024) {
            return@withContext false
        }

        val mime = detectImageMime(bytes) ?: return@withContext false
        val expected = when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "image/webp"
        }
        if (mime != expected) {
            return@withContext false
        }

        // ImageIO has no WebP reader; magic-byte check above is the only validation for it.
        if (mime != "image/webp" && !isValidImage(bytes)) {
            return@withContext false
        }

        source.connection.use { db ->
            db.prepareStatement(
                """
                INSERT INTO public.media_assets (path, mime_type, data)
                VALUES (?, ?, ?)
                ON CONFLICT (path) DO UPDATE SET
                    mime_type = EXCLUDED.mime_type,
                    data = EXCLUDED.data
                """.trimIndent()
            ).use {
                it.setString(1, "/api/pack-covers/$file")
                it.setString(2, mime)
                it.setBytes(3, bytes)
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
                    query.setString(1, "/api/pack-covers/$file")
                    query.executeUpdate() > 0
                }
            }
        }
}



internal fun detectImageMime(bytes: ByteArray): String? = when {
    bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "image/jpeg"
    bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    ) -> "image/png"
    bytes.size >= 12 && bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
        bytes.copyOfRange(8, 12).contentEquals("WEBP".toByteArray()) -> "image/webp"
    else -> null
}

internal fun isValidImage(bytes: ByteArray): Boolean {
    return try {
        ImageIO.createImageInputStream(bytes.inputStream()).use { input ->
            val readers = ImageIO.getImageReaders(input)

            if (!readers.hasNext()) return false

            val reader = readers.next()

            try {
                reader.input = input

                if (!reader.formatName.equals("JPEG", ignoreCase = true) &&
                    !reader.formatName.equals("png", ignoreCase = true)
                ) {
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