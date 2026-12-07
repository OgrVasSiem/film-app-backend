package database.importer

import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import javax.imageio.ImageIO

internal fun requirePublicHost(host: String) {
    val addresses = InetAddress.getAllByName(host)
    require(addresses.isNotEmpty()) { "Poster host does not resolve" }
    for (address in addresses) {
        val raw = address.address
        val ipv6UniqueLocal = raw.size == 16 && (raw[0].toInt() and 0xfe) == 0xfc
        require(
            !address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                !address.isSiteLocalAddress && !address.isMulticastAddress && !ipv6UniqueLocal
        ) { "Poster host resolves to a non-public address" }
    }
}

internal class PosterArchive {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    fun save(db: java.sql.Connection, url: String): String {
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.toByteArray()))
        val path = "/api/posters/$hash.jpg"
        db.prepareStatement("SELECT 1 FROM public.media_assets WHERE path=?").use { q ->
            q.setString(1,path)
            if(q.executeQuery().use { it.next() }) return path
        }
        run {
            val uri = URI.create(url)
            require(uri.scheme == "https" && uri.userInfo == null && uri.host != null)
            requirePublicHost(uri.host)
            val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            val image = response.body().use {
                check(response.statusCode() == 200)
                val bytes = it.readNBytes(12_000_001)
                check(bytes.size <= 12_000_000)
                javax.imageio.stream.MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
                    val readers = ImageIO.getImageReaders(input)
                    require(readers.hasNext()) { "Unsupported poster format" }
                    val reader = readers.next()
                    try {
                        reader.input = input
                        val width = reader.getWidth(0)
                        val height = reader.getHeight(0)
                        require(width.toLong() * height <= 16_000_000L) { "Poster dimensions too large" }
                        reader.read(0)
                    } finally {
                        reader.dispose()
                    }
                }
            }
            val rgb = java.awt.image.BufferedImage(image.width,image.height,java.awt.image.BufferedImage.TYPE_INT_RGB)
            val graphics = rgb.createGraphics()
            try { graphics.drawImage(image,0,0,null) } finally { graphics.dispose() }
            val output = java.io.ByteArrayOutputStream()
            javax.imageio.stream.MemoryCacheImageOutputStream(output).use { encoded ->
                check(ImageIO.write(rgb,"jpg",encoded))
            }
            db.prepareStatement("INSERT INTO public.media_assets(path,mime_type,data) VALUES (?,'image/jpeg',?) ON CONFLICT DO NOTHING").use { q ->
                q.setString(1,path)
                q.setBytes(2,output.toByteArray())
                q.executeUpdate()
            }
        }
        return path
    }
}
