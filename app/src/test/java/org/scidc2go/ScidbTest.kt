package org.scidc2go

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.scidc2go.chess.Pgn
import org.scidc2go.db.JavaFileSet
import org.scidc2go.db.ScidbDatabase
import org.scidc2go.db.ScidbGameDecoder
import java.io.File
import java.io.ByteArrayOutputStream
import kotlin.io.path.createTempDirectory

/**
 * Partiedatensatz von Hand nach den Regeln von Scidbs sci_encoder.cpp aufgebaut
 * (Standardstellung, Lauf, NAG, Kommentare, Variante mit Vorkommentar, Rochade).
 */
class ScidbTest {
    private fun ByteArrayOutputStream.u16(v: Int) { write(v shr 8); write(v) }
    private fun ByteArrayOutputStream.u24(v: Int) { write(v shr 16); write(v shr 8); write(v) }
    private fun ByteArrayOutputStream.str(s: String) { write(s.toByteArray()); write(0) }

    private fun record(): ByteArray {
        val moves = byteArrayOf(0x4, 0x4) // keine weiteren Züge
        val head = ByteArrayOutputStream()
        head.u16(518)
        head.u24(2 + 3 + 2 + 2 + moves.size)
        head.u16(2)
        head.write(0x5F); head.write(0xCF)
        head.write(moves)
        return head.toByteArray()
    }

    /** Index mit einer Partie (Weiß 7, Schwarz 3, Turnier 5). */
    private fun writeIndex(dir: File, positionData: Int = 0, gameFlags: Int = 0) {
        val sci = ByteArrayOutputStream()
        sci.write("Scidb.i".toByteArray()); sci.write(0)
        sci.u16(94); sci.u24(1); sci.write(0); sci.write(0); sci.write(0); sci.u16(0); sci.u16(0)
        sci.str("Testdatenbank")
        while (sci.size() < 128) sci.write(0)
        val e = IntArray(14)
        val white = 7; val black = 3; val event = 5
        e[2] = (white shl 8) or (black shr 16)
        e[3] = ((black and 0xFFFF) shl 16) or (2 shl 5) or 17
        e[4] = positionData
        e[6] = 10
        e[10] = gameFlags shl 8
        e[8] = (event shl 8) or 4
        e[11] = (518 shl 8) or 2
        e[12] = (2650 shl 20) or (6 shl 4)
        e[13] = (2700 shl 20) or ((2024 - 1200) shl 10) or (3 shl 3)
        for (v in e) { sci.u16(v ushr 16); sci.u16(v and 0xFFFF) }
        File(dir, "t.sci").writeBytes(sci.toByteArray())
    }

    @Test fun readDatabase() {
        val dir = createTempDirectory().toFile()
        writeIndex(dir, positionData = (2 * 100 + 2 + 1) shl 20, gameFlags = 1) // ECO-Tag C02, gelöscht
        // Namen: Spieler, Orte, Turniere, Kommentatoren
        val scn = ByteArrayOutputStream()
        scn.write("Scidb.n".toByteArray()); scn.write(0); scn.u16(94)
        scn.write(0); scn.u24(5)
        scn.write("player\u0000\u0000".toByteArray()); scn.u24(2); scn.u24(1); scn.u24(1); scn.u24(8)
        scn.u24(3); scn.write(8); scn.write("Carlsen,".toByteArray()); scn.write(0)
        scn.u24(7); scn.write(0); scn.write(1); scn.write("K".toByteArray()); scn.write(0)
        scn.write("site\u0000\u0000\u0000\u0000".toByteArray()); scn.u24(1); scn.u24(1); scn.u24(1); scn.u24(1)
        scn.u24(0); scn.write(4); scn.write("Wijk".toByteArray()); scn.u16(0)
        scn.write("event\u0000\u0000\u0000".toByteArray()); scn.u24(1); scn.u24(1); scn.u24(1); scn.u24(6)
        // Turnierdatum 2024.01.13: Tag in flags (Bit 10–14, 0x8000 = Datum folgt), Jahr und Monat danach
        scn.u24(5); scn.write(6); scn.write("Tata S".toByteArray()); scn.u24(0)
        scn.u16(0x8000 or (13 shl 10)); scn.u16((2024 - 1200) or (1 shl 10))
        scn.write("annota\u0000\u0000".toByteArray()); scn.u24(0); scn.u24(0); scn.u24(0); scn.u24(0)
        File(dir, "t.scn").writeBytes(scn.toByteArray())
        // Partien
        val rec = record()
        val scg = ByteArrayOutputStream()
        scg.write("Scidb.g".toByteArray()); scg.write(0); scg.write(0); scg.write(0)
        scg.u24(rec.size + 3); scg.write(rec)
        File(dir, "t.scg").writeBytes(scg.toByteArray())

        ScidbDatabase(JavaFileSet(dir, "t")).use { db ->
            assertEquals(1, db.gameCount)
            val h = db.header(0)
            assertEquals("K", h.white)
            assertEquals("Carlsen,", h.black)
            assertEquals("Tata S", h.event)
            assertEquals("Wijk", h.site)
            assertEquals("2024.06.17", h.date)
            assertEquals("4.2", h.round)
            assertEquals("1/2-1/2", h.result)
            assertEquals(2700, h.whiteElo)
            assertEquals("C02", h.eco)
            assertTrue(h.deleted)
            val g = db.loadGame(0)
            assertEquals(2, g.plyCount)
            assertEquals("C02", g.tags["ECO"])
            assertEquals("2024.01.13", g.tags["EventDate"])
        }
        // Ohne ECO-Tag gilt der von Scidb berechnete Schlüssel (hier B90 mit Unterteilung 5)
        writeIndex(dir, positionData = (190 shl 11) + 5 + 1)
        ScidbDatabase(JavaFileSet(dir, "t")).use { db ->
            assertEquals("B90", db.header(0).eco)
            assertFalse(db.header(0).deleted)
        }
        dir.deleteRecursively()
    }

    @Test fun decodeRecord() {
        val moves = byteArrayOf(
            0xE7.toByte(), 1, 2,               // 2.Nf3, NAG, Kommentar
            3, 2, 0xA8.toByte(), 4, 4,         // (Kommentar 2.Nc3)
            0x22, 0xDA.toByte(), 0x61, 0x0E,   // 2...Nc6 3.Bc4 Nf6 4.O-O
            4, 2,                              // Ende mit Kommentar
        )
        val text = ByteArrayOutputStream().apply { str("Springer"); str("<xml><:de>Idee</:de></xml>"); str("Ende") }.toByteArray()
        val head = ByteArrayOutputStream()
        head.u16(518 or (1 shl 15) or (1 shl 14))
        val dataOffset = 2 + 3 + 2 + 2 + moves.size
        head.u24(dataOffset)
        head.u16(2)
        head.write(0x5F); head.write(0xCF)    // Lauf: 1.e4 e5
        head.write(moves)
        head.u24(text.size); head.write(text)
        head.write(13); head.str("Italienisch"); head.write(128); head.str("Quelle"); head.str("Test"); head.write(0)
        head.write(byteArrayOf(1, 2, 2, 2))   // NAG-Wert und Kommentarflags
        val game = ScidbGameDecoder(head.toByteArray()).decode()
        val pgn = Pgn.write(game)
        val body = pgn.substringAfter("\n\n").replace(Regex("\\s+"), " ").trim()
        assertEquals("1. e4 e5 2. Nf3 \$1 {Springer} ( {Idee} 2. Nc3 ) 2... Nc6 3. Bc4 Nf6 4. O-O {Ende} *", body)
        assertEquals("Italienisch", game.tags["Opening"])
        assertEquals("Test", game.tags["Quelle"])
    }

    /** Partiedatensatz nach 1.e4 e5 (Lauf) mit den Zugbytes [moves]. */
    private fun recordWith(moves: ByteArray): ByteArray {
        val head = ByteArrayOutputStream()
        head.u16(518)
        head.u24(2 + 3 + 2 + 2 + moves.size)
        head.u16(2)
        head.write(0x5F); head.write(0xCF)
        head.write(moves)
        return head.toByteArray()
    }

    private fun assertRejected(label: String, block: () -> Unit) {
        try {
            block()
            throw AssertionError("$label: nicht abgewiesen")
        } catch (_: java.io.IOException) {
        } catch (e: RuntimeException) {
            throw AssertionError("$label: ${e.javaClass.simpleName}", e)
        } catch (e: StackOverflowError) {
            throw AssertionError("$label: StackOverflowError", e)
        }
    }

    /** 2.Nf3 mit [depth] ineinander verschachtelten Varianten 2.Nc3. */
    private fun nested(depth: Int): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(0xE7)
        repeat(depth) { b.write(3); b.write(0xA8) }
        repeat(depth + 1) { b.write(4); b.write(4) }
        return recordWith(b.toByteArray())
    }

    /** Wie Scidb höchstens 300 Variantenebenen; tiefere Daten sind beschädigt und dürfen den Stapel nicht sprengen. */
    @Test fun variationDepthIsLimited() {
        val g = ScidbGameDecoder(nested(300)).decode()
        var n = g.root.mainLine()[1]
        var levels = 0
        while (n.children.size > 1) { n = n.children[1]; levels++ }
        assertEquals(1, levels)
        assertRejected("301 Ebenen") { ScidbGameDecoder(nested(301)).decode() }
        assertRejected("100000 Ebenen") { ScidbGameDecoder(nested(100000)).decode() }
    }

    @Test fun castlingNeedsRight() =
        assertRejected("2.O-O mit Läufer und Springer auf f1/g1") { ScidbGameDecoder(recordWith(byteArrayOf(0x0E, 4, 4))).decode() }

    @Test fun shortNameFile() {
        val dir = createTempDirectory().toFile()
        try {
            writeIndex(dir)
            File(dir, "t.scn").writeBytes("Scidb.n\u0000".toByteArray())
            File(dir, "t.scg").writeBytes(ByteArray(10))
            assertRejected(".scn mit 8 Bytes") { ScidbDatabase(JavaFileSet(dir, "t")).close() }
        } finally {
            dir.deleteRecursively()
        }
    }
}
