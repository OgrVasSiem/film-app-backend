package database

import java.awt.*
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.sql.Connection
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import javax.sql.DataSource
import kotlin.math.*

private fun render(w:Int,h:Int,paint:Graphics2D.()->Unit):ByteArray {
    val canvas=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
    val g=canvas.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.paint()
    } finally { g.dispose() }
    val bytes=ByteArrayOutputStream()
    MemoryCacheImageOutputStream(bytes).use { ImageIO.write(canvas,"jpg",it) }
    return bytes.toByteArray()
}

internal fun decode(bytes:ByteArray,target:Int):BufferedImage? = try {
    MemoryCacheImageInputStream(bytes.inputStream()).use { stream ->
        val reader=ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: return null
        try {
            if(reader.formatName.lowercase() !in setOf("png","jpeg","jpg")) return null
            reader.input=stream
            val w=reader.getWidth(0)
            val h=reader.getHeight(0)
            if(w !in 1..8192 || h !in 1..8192 || w.toLong()*h>20000000) return null
            val scale=max(1,max(w,h)/target)
            reader.read(0,reader.defaultReadParam.apply { setSourceSubsampling(scale,scale,0,0) })
        } finally { reader.dispose() }
    }
} catch(_:Exception) { null }

internal fun avatarJpeg(bytes:ByteArray):ByteArray? {
    val image=decode(bytes,640) ?: return null
    val edge=min(image.width,image.height)
    val x=(image.width-edge)/2
    val y=(image.height-edge)/2
    return render(320,320) {
        color=Color(0x222238); fillRect(0,0,320,320)
        drawImage(image,0,0,320,320,x,y,x+edge,y+edge,null)
    }
}

private fun dinosaur(i:Int)=render(320,320) {
    val ink=Color(0x192036)
    val skin=Color(intArrayOf(0x43D6AE,0xF78C55,0xAAA0FF,0xFF719B,0x60BDF8,0xF1C64A)[i])
    paint=GradientPaint(0f,0f,skin.brighter(),280f,320f,skin.darker().darker())
    fillRect(0,0,320,320)
    if(i%2==1) { translate(320,0); scale(-1.0,1.0) }
    stroke=BasicStroke(8f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)
    fun shape(s:Shape,c:Color) { color=c; fill(s);color=ink; draw(s) }
    fun oval(x:Int,y:Int,w:Int,h:Int,c:Color)=shape(Ellipse2D.Double(x.toDouble(),y.toDouble(),w.toDouble(),h.toDouble()),c)
    val cream=Color(0xffefca)
    if(i==1 || i==4) oval(28,52,180,196,skin.darker())
    if(i==0 || i==3 || i==5) for(n in 0..3) {
        val x=52+30*n
        shape(Polygon(intArrayOf(x-8,x+4,x+49),intArrayOf(121,43+abs(n-2)*14,94),3),cream)
    }
    val head=Path2D.Double().apply {
        moveTo(59.0,340.0); lineTo(74.0,146.0); curveTo(81.0,44.0,202.0,51.0,217.0,132.0)
        curveTo(304.0,124.0,313.0,237.0,188.0,240.0);lineTo(212.0,340.0);closePath()
    }
    shape(head,skin)
    color=cream;fillOval(124,253,64,138)
    if(i==1 || i==4) shape(Polygon(intArrayOf(232,265,267),intArrayOf(134,92,151),3),cream)
    if(i==2) oval(87,41,72,42,skin.darker())
    oval(124,100,58,72,Color.WHITE)
    color=ink;fillOval(149,116,26,44);fillOval(252,161,10,14)
    color=Color.WHITE;fillOval(153,122,9,12)
    color=Color(0xff957e);fillOval(107,178,35,18)
    color=ink;drawArc(168,180,109,36,190,160)
    if(i==0 || i==5) shape(Polygon(intArrayOf(220,231,240),intArrayOf(217,232,216),3),Color.WHITE)
    if(i==3 || i==4) {
        color=ink;fillRoundRect(106,115,94,52,28,28);drawLine(76,120,109,125)
        color=Color.WHITE;drawLine(133,131,123,144);drawLine(151,131,141,144)
    }
    if(i==5) {color=ink;fillRect(99,63,114,13);fillRoundRect(115,22,78,48,13,13)}
}

private fun Connection.asset(path:String,bytes:ByteArray) {
    prepareStatement("INSERT INTO public.media_assets(path,mime_type,data) VALUES(?,'image/jpeg',?) ON CONFLICT DO NOTHING").use {
        it.setString(1,path);it.setBytes(2,bytes);it.executeUpdate()
    }
}

private fun Connection.collage(schema:String,pack:Long):ByteArray? {
    val posters=prepareStatement("""SELECT m.data FROM (
        SELECT f.poster_url,min(p.position) pos FROM $schema.pack_films p JOIN $schema.films f ON f.id=p.film_id
        WHERE p.pack_id=? GROUP BY f.poster_url ORDER BY pos,f.poster_url LIMIT 5
        ) pick JOIN public.media_assets m ON m.path=pick.poster_url ORDER BY pos,pick.poster_url""").use { q ->
        q.setLong(1,pack)
        q.executeQuery().use { r->buildList { while(r.next()) decode(r.getBytes(1),720)?.let { add(it) } } }
    }
    if(posters.isEmpty()) return null
    return render(1200,540) {
        color=Color(0x0e1020); fillRect(0,0,1200,540)
        val n=posters.size
        val width=1200/n
        posters.forEachIndexed { i,img ->
            val left=i*width
            val right=left+width
            clip=Polygon(intArrayOf(if(i==0) 0 else left+43,right+37,if(i==n-1) 1200 else right-43,left-37),intArrayOf(0,0,540,540),4)
            val scale=max((width+86.0)/img.width,540.0/img.height)
            val w=ceil(img.width*scale).toInt()
            val h=ceil(img.height*scale).toInt()
            drawImage(img,left+(width-w)/2,(540-h)/3,w,h,null)
        }
        clip=null
        paint=GradientPaint(0f,245f,Color(7,9,23,0),0f,540f,Color(7,9,23,180))
        fillRect(0,0,1200,540)
    }
}

internal fun installCatalogMedia(source:DataSource) {
    source.connection.use { db ->
        db.autoCommit=false
        try {
            if(db.createStatement().use { it.executeUpdate("INSERT INTO public.catalog_artwork_setup VALUES('avatars') ON CONFLICT DO NOTHING") }==1)
                repeat(6) { db.asset("/api/avatars/dino-"+(it+1),dinosaur(it)) }
            db.asset("/api/pack-covers/genre-default.jpg",dinosaur(0))
            db.commit()
            for(schema in listOf("public","series")) {
                val packs=db.createStatement().use { statement ->
                    statement.executeQuery("SELECT id FROM $schema.editorial_packs ORDER BY id").use { r ->
                        buildList { while(r.next()) add(r.getLong(1)) }
                    }
                }
                if(packs.isEmpty()) continue
                val claimed=db.createStatement().use { it.executeUpdate("INSERT INTO public.catalog_artwork_setup VALUES('$schema') ON CONFLICT DO NOTHING") }
                if(claimed==0) continue
                for(pack in packs) {
                    val image=db.collage(schema,pack) ?: run {
                        org.slf4j.LoggerFactory.getLogger("CatalogMedia").warn("No readable poster for {} pack {}",schema,pack)
                        null
                    } ?: continue
                    val name="collage-$schema-$pack-v1.jpg"
                    db.asset("/api/pack-covers/$name",image)
                    db.prepareStatement("UPDATE $schema.film_packs SET cover_file=? WHERE id=?").use {
                        it.setString(1,name);it.setLong(2,pack);it.executeUpdate()
                    }
                }
                seedGenres(db,schema)
                db.commit()
            }
        } catch(e:Throwable) { db.rollback();throw e }
    }
}

// Snapshot only titles already visible to free viewers. New packs remain editable in Swagger.
private fun seedGenres(db:Connection,schema:String) {
    db.createStatement().use { statement ->
        statement.executeUpdate("""WITH candidates AS MATERIALIZED (
            SELECT DISTINCT ON (lower(trim(g)),coalesce(f.poiskkino_id,-f.id))
                lower(trim(g)) genre,f.id,f.votes_kp
            FROM $schema.editorial_packs e JOIN $schema.film_packs p USING(id)
            JOIN $schema.pack_films pf ON pf.pack_id=p.id JOIN $schema.films f ON f.id=pf.film_id
            CROSS JOIN unnest(f.genres) g
            WHERE NOT p.premium AND p.is_author AND trim(g)<>''
            ORDER BY 1,coalesce(f.poiskkino_id,-f.id),f.id
        ), created AS (
            INSERT INTO $schema.film_packs(title,description,premium,is_published,cover_file,is_author)
            SELECT upper(left(genre,1))||substr(genre,2),'',false,true,'genre-default.jpg',false
            FROM candidates GROUP BY genre HAVING count(*)>=2
            RETURNING id,title
        )
        INSERT INTO $schema.pack_films(pack_id,film_id,position)
        SELECT p.id,c.id,row_number() OVER(PARTITION BY p.id ORDER BY c.votes_kp DESC NULLS LAST,c.id)
        FROM created p JOIN candidates c ON p.title=upper(left(c.genre,1))||substr(c.genre,2)""")
    }
}
