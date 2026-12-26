package app.cratehop.spotify

import android.net.Uri
import app.cratehop.contract.SourceException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class ExportifyFilesTest {
    private val net = "\ufeffTrack URI,Track Name,Album Name,Artist Name(s),Release Date,Duration (ms),Popularity,Explicit,Added By,Added At,Genres,Record Label,Danceability,Energy\r\n" +
        "spotify:track:4uLU6hMCjMI75M1A2tKUQC,\"Hello, \"\"World\"\"\",Album,\"Tyler, The Creator;B\",2020,213573,5,true,me,2024-01-02T03:04:05Z,\"hip hop,rap, rap\",Label,0.5,0.731\r\n" +
        "spotify:episode:4uLU6hMCjMI75M1A2tKUQC,Talk,,,,,,,,,,,,\r\n,undefined,,,,,,,,,,,,\r\n" +
        "4uLU6hMCjMI75M1A2tKUQD,\"Two\nlines\",Album,C,2020,,5,false,me,,,Label,,7\r\n"
    private val app = "Titel-URI,Titelname,Künstler-URI(s),Künstlername(n),e,Albumname,g,h,i,j,k,l,Dauer,n,Explizit,p,ISRC,r,Hinzugefügt\n" +
        "spotify:track:4uLU6hMCjMI75M1A2tKUQC,Song,\"spotify:artist:1uNFoZAHBGtllmzznpCI3s, spotify:artist:0hCNtLu0JehylgoiP8L4Gh\",\"Tyler\\, The Creator, B\",,Al,,,,,,,1000,,TRUE,,USABC,,2024-05-05\n"
    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } } }.toByteArray()
    private fun read(vararg files: Pair<String, ByteArray>, reader: ExportifyReader = ExportifyReader()) = files.forEach { (n, b) -> reader.add(n, b.inputStream()) }.let { reader.result() }
    private fun fails(part: String, what: () -> Unit) { try { what() } catch (e: SourceException) { assertEquals(SourceException.Kind.UNREADABLE, e.kind); assertTrue(e.message!!, part in e.message!!); return }; fail("should fail: $part") }

    @Test fun csvKeepsGenresAndEnergy() {
        val l = read("Gym_🎧_é.csv" to net.toByteArray()).single(); val t = l.tracks[0]
        assertEquals("Gym 🎧 é", l.list.name); assertEquals(HASH_GYM, l.list.id); assertEquals(4, l.list.count)
        assertEquals("Hello, \"World\"", t.title); assertEquals(listOf("Tyler, The Creator", "B"), t.artists); assertEquals(213573L, t.durationMs); assertTrue(t.explicit)
        assertEquals(listOf("hip hop", "rap"), t.genres); assertEquals(0.731, t.energy!!, 0.0); assertEquals("2024-01-02T03:04:05Z", t.addedAt)
        assertEquals("spotify:track:4uLU6hMCjMI75M1A2tKUQD", l.tracks[1].uri); assertEquals("Two\nlines", l.tracks[1].title); assertEquals(null, l.tracks[1].energy); assertEquals(listOf("Talk", "(removed song)"), l.skipped)
    }

    @Test fun translatedHeadersOfTheOtherExportify() {
        val t = read("x.csv" to app.toByteArray()).single().tracks.single()
        assertEquals(listOf("Tyler, The Creator", "B"), t.artists); assertEquals(1000L, t.durationMs); assertEquals("USABC", t.isrc); assertEquals("2024-05-05", t.addedAt); assertEquals(2, t.artistIds.size); assertTrue(t.explicit)
    }

    @Test fun idsMatchTheBrowserVersion() { assertEquals(HASH_GYM, ExportifyReader.hash("csv:Gym_🎧_é")); assertEquals(HASH_LIKED, ExportifyReader.hash("csv:Liked_Songs")) }

    @Test fun zipOfPlaylists() {
        val z = zip("a/Liked_Songs.csv" to net, "a/Gym.csv" to app, "b/Gym.csv" to net, "__MACOSX/._Gym.csv" to "junk", "readme.txt" to "hi", "albums.csv" to "Track URI,Track Name,Artist Name\nspotify:album:x,A,B\n")
        val l = read("spotify_playlists.zip" to z, "Gym.csv" to app.toByteArray())
        assertEquals(listOf("Liked Songs", "Gym", "Gym"), l.map { it.list.name }); assertTrue(l[0].list.liked); assertEquals(3, l.map { it.list.id }.toSet().size)
        assertEquals(l.map { it.list.id }, read("again.zip" to z).map { it.list.id })
    }

    @Test fun damagedAndWrongFiles() {
        val z = zip("Gym.csv" to net, "Two.csv" to app)
        fails("damaged") { read("x.zip" to z.copyOf(z.size - 60)) }; fails("damaged") { read("x.zip" to z.copyOf(200)) }
        fails("no playlists") { read("x.zip" to zip("a.txt" to "x")) }; fails("no playlists") { read("photo.jpg" to ByteArray(5000) { (it * 7).toByte() }) }; fails("no playlists") { read("Playlist1.json" to "{}".toByteArray()) }
    }

    @Test fun hostileFilesStopEarly() {
        val bomb = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for (n in listOf("skipped.bin", "a.csv")) { z.putNextEntry(ZipEntry(n)); val b = ByteArray(1 shl 20) { 'a'.code.toByte() }; repeat(300) { z.write(b) }; z.closeEntry() } } }.toByteArray()
        assertTrue(bomb.size < 2 shl 20); fails("too large") { read("bomb.zip" to bomb) }
        fails("damaged") { read("a.csv" to ("Track Name,Artist Name\n\"" + "x".repeat(200_000)).toByteArray()) }
        fails("too large") { read("many.zip" to zip(*Array(30) { "p$it.csv" to app }), reader = ExportifyReader(maxEntries = 20)) }
        fails("too large") { read("a.csv" to ("Track Name,Artist Name\n" + "s,a\n".repeat(50)).toByteArray(), reader = ExportifyReader(maxSongs = 40)) }
        val endless = object : InputStream() { var n = 0L; override fun read() = if (n++ < 2) "PK"[n.toInt() - 1].code else 0; override fun read(b: ByteArray, o: Int, l: Int): Int { if (n < 2) { b[o] = read().toByte(); return 1 }; b.fill(0, o, o + l); return l } }
        fails("too large") { ExportifyReader().add("x.zip", endless) }
    }

    @Test fun readsPickedFiles() = runBlocking {
        val app = RuntimeEnvironment.getApplication(); val uri = Uri.parse("content://files/Road%20trip.csv")
        shadowOf(app.contentResolver).registerInputStream(uri, net.byteInputStream())
        assertEquals("Road trip", ExportifyFiles(app).read(listOf(uri)).single().list.name)
    }

    private companion object { const val HASH_GYM = "i34ojoz33dlra"; const val HASH_LIKED = "18zerhxz9y9sot" }
}
