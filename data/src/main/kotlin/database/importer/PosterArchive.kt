package database.importer

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import javax.imageio.ImageIO

internal class PosterArchive {
    private val directory = Path.of(System.getenv("POSTER_DIR") ?: "media/posters")
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    fun save(url: String): String {
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.toByteArray()))
        Files.createDirectories(directory)
        val target = directory.resolve("$hash.jpg")
        if (!Files.isRegularFile(target)) {
            val uri = URI.create(url)
            require(uri.scheme == "https" && uri.userInfo == null)
            val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            val image = response.body().use {
                check(response.statusCode() == 200)
                val bytes = it.readNBytes(12_000_001)
                check(bytes.size <= 12_000_000)
                requireNotNull(ImageIO.read(bytes.inputStream()))
            }
            val rgb = java.awt.image.BufferedImage(image.width,image.height,java.awt.image.BufferedImage.TYPE_INT_RGB)
            val graphics = rgb.createGraphics()
            try { graphics.drawImage(image,0,0,null) } finally { graphics.dispose() }
            val tmp = Files.createTempFile(directory,"poster-", ".tmp")
            try {
                check(ImageIO.write(rgb,"jpg",tmp.toFile()))
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE)
            } finally { Files.deleteIfExists(tmp) }
        }
        return "/api/v1/posters/$hash.jpg"
    }
}
