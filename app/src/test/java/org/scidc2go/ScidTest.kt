package org.scidc2go

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.scidc2go.chess.Game
import org.scidc2go.chess.Move
import org.scidc2go.chess.Node
import org.scidc2go.chess.Pgn
import org.scidc2go.chess.Position
import org.scidc2go.db.ChessDatabase
import org.scidc2go.db.JavaFileSet
import org.scidc2go.db.PgnDatabase
import org.scidc2go.db.Scid4Database
import org.scidc2go.db.Scid5Database
import java.io.File
import java.io.RandomAccessFile
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

class ScidTest {
    private val resDir = File(javaClass.getResource("/s5.si5")!!.toURI()).parentFile!!

    /** Zugtext ohne Zugnummern und Formatierung, zum Vergleich mit Scids Export. */
    private fun movetext(pgn: String): String {
        val body = pgn.lines().filter { !it.startsWith("[") }.joinToString(" ")
        return body.replace(Regex("\\d+\\.(\\.\\.)?"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun games(db: ChessDatabase) = (0 until db.gameCount).map { db.loadGame(it) }

    private fun scidReference(): List<Game> {
        val ref = PgnDatabase("ref", RandomAccessFile(File(resDir, "s5out.pgn"), "r").channel)
        return games(ref)
    }

    private fun compareWithReference(db: ChessDatabase) {
        val ref = scidReference()
        assertEquals(ref.size, db.gameCount)
        for (i in ref.indices) {
            val mine = db.loadGame(i)
            assertEquals(movetext(Pgn.write(ref[i])), movetext(Pgn.write(mine)))
            for (t in listOf("White", "Black", "Event", "Site", "Date", "Round", "Result", "WhiteElo", "ECO", "Annotator", "TimeControl")) {
                assertEquals(t, ref[i].tags[t], mine.tags[t])
            }
            assertEquals(db.header(i).white, ref[i].white)
        }
    }

    @Test fun readScid4() = Scid4Database(JavaFileSet(resDir, "s4")).use { compareWithReference(it) }

    @Test fun readScid5() = Scid5Database.open(JavaFileSet(resDir, "s5"), false).use { compareWithReference(it) }

    /** Erzeugt eine Zufallspartie mit Varianten, Kommentaren und NAGs. */
    private fun randomGame(rnd: Random, fen: String? = null): Game {
        val g = Game(fen)
        g.white = "Weiß ${rnd.nextInt(50)}"; g.black = "Schwarz ${rnd.nextInt(50)}"
        g.event = "Zufall"; g.date = "2026.10.${rnd.nextInt(1, 29).toString().padStart(2, '0')}"
        g.tags["WhiteElo"] = (1500 + rnd.nextInt(1000)).toString()
        g.tags["Annotator"] = "Kotlin"
        fun grow(start: Node, len: Int, depth: Int) {
            var n = start
            for (i in 0 until len) {
                val moves = n.pos.legalMoves()
                if (moves.isEmpty()) break
                // Umwandlungen und Rochaden bevorzugen, damit sie sicher vorkommen
                val special = moves.filter { it.promo != 0 || it.castle != 0 }
                val m = if (special.isNotEmpty() && rnd.nextInt(3) == 0) special.random(rnd) else moves.random(rnd)
                val parent = n
                n = n.addChild(m)
                if (rnd.nextInt(10) == 0) n.comment = "Kommentär $i"
                if (rnd.nextInt(12) == 0) n.nags.add(rnd.nextInt(1, 20))
                if (depth < 3 && rnd.nextInt(15) == 0) {
                    val alt = parent.pos.legalMoves().filter { it != m }
                    if (alt.isNotEmpty()) {
                        val v = parent.addChild(alt.random(rnd))
                        if (rnd.nextInt(3) == 0) v.preComment = "Idee"
                        grow(v, rnd.nextInt(1, 8), depth + 1)
                    }
                }
            }
        }
        if (rnd.nextInt(8) == 0) g.root.comment = "Vorab"
        grow(g.root, rnd.nextInt(0, 160), 0)
        if (rnd.nextInt(30) == 0) {
            // Nullzug
            val last = g.root.mainLine().lastOrNull() ?: g.root
            if (!last.pos.inCheck()) last.addChild(Move.NULL)
        }
        return g
    }

    @Test fun writeScid5Roundtrip() {
        val outDir = System.getenv("SCIDC2GO_OUT")?.let { File(it) } ?: createTempDirectory().toFile()
        outDir.mkdirs()
        listOf("si5", "sg5", "sn5").forEach { File(outDir, "rt.$it").delete() }
        val rnd = Random(42)
        val list = ArrayList<Game>()
        val db = Scid5Database.create(JavaFileSet(outDir, "rt"))
        db.use {
            scidReference().forEach { g -> list.add(g); it.addGame(g) }
            repeat(300) { list.add(randomGame(rnd).also { g -> db.addGame(g) }) }
            list.add(randomGame(rnd, "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1").also { db.addGame(it) })
            list.add(randomGame(rnd, "8/P1k5/8/8/8/8/5Kp1/8 w - - 0 1").also { db.addGame(it) })
            // Ersetzen
            val repl = randomGame(rnd)
            db.replaceGame(5, repl); list[5] = repl
            db.setDeleted(7, true)
        }
        Scid5Database.open(JavaFileSet(outDir, "rt"), false).use { re ->
            assertEquals(list.size, re.gameCount)
            for (i in list.indices) {
                assertEquals("Partie $i", Pgn.write(list[i]), Pgn.write(re.loadGame(i)))
            }
            assertEquals(true, re.header(7).deleted)
        }
        // Referenz-PGN für den Vergleich mit Scid
        File(outDir, "rt-expected.pgn").writeText(list.joinToString("") { Pgn.write(it) })
    }

    @Test fun deleteScid5Games() {
        val dir = createTempDirectory().toFile()
        val rnd = Random(7)
        val list = ArrayList<Game>()
        Scid5Database.create(JavaFileSet(dir, "del")).use { db ->
            repeat(20) { list.add(randomGame(rnd).also { g -> db.addGame(g) }) }
            db.setDeleted(4, true)
            db.deleteGames(listOf(0, 3, 19, 10))
            for (i in listOf(19, 10, 3, 0)) list.removeAt(i)
            assertEquals(list.size, db.gameCount)
            // nach dem Löschen anfügen und ersetzen
            list.add(randomGame(rnd).also { g -> db.addGame(g) })
            val repl = randomGame(rnd)
            db.replaceGame(2, repl); list[2] = repl
        }
        Scid5Database.open(JavaFileSet(dir, "del"), false).use { re ->
            assertEquals(list.size, re.gameCount)
            assertEquals(list.size * Scid5Database.ENTRY_SIZE.toLong(), File(dir, "del.si5").length())
            for (i in list.indices) assertEquals("Partie $i", Pgn.write(list[i]), Pgn.write(re.loadGame(i)))
            // die frühere Partie 4 ist jetzt Partie 2 und hat ihre Löschmarkierung behalten
            assertEquals(true, re.header(2).deleted)
            assertEquals(1, (0 until re.gameCount).count { re.header(it).deleted })
        }
        Scid5Database.open(JavaFileSet(dir, "del"), true).use { db ->
            db.deleteGames((0 until db.gameCount).toList())
            assertEquals(0, db.gameCount)
        }
        assertEquals(0L, File(dir, "del.si5").length())
    }

    @Test fun convertToScid5() {
        val dir = createTempDirectory().toFile()
        // Scid 4 → Scid 5: muss wieder Scids eigenem PGN-Export entsprechen
        Scid4Database(JavaFileSet(resDir, "s4")).use { src ->
            assertEquals(emptyList<Int>(), Scid5Database.convert(src, JavaFileSet(dir, "aus4")))
        }
        Scid5Database.open(JavaFileSet(dir, "aus4"), false).use { compareWithReference(it) }
        // PGN → Scid 5
        val pgn = PgnDatabase("sample", RandomAccessFile(File(resDir, "sample.pgn"), "r").channel)
        val expected = games(pgn)
        var last = -1
        pgn.use { assertEquals(emptyList<Int>(), Scid5Database.convert(it, JavaFileSet(dir, "auspgn")) { n -> last = n }) }
        assertEquals(expected.size, last)
        Scid5Database.open(JavaFileSet(dir, "auspgn"), false).use { re ->
            assertEquals(expected.size, re.gameCount)
            for (i in expected.indices) assertEquals(Pgn.write(expected[i]), Pgn.write(re.loadGame(i)))
        }
        // Löschmarkierungen bleiben erhalten, ein vorhandener Name wird abgelehnt
        Scid5Database.open(JavaFileSet(dir, "aus4"), true).use { it.setDeleted(1, true) }
        Scid5Database.open(JavaFileSet(dir, "aus4"), false).use { Scid5Database.convert(it, JavaFileSet(dir, "kopie")) }
        Scid5Database.open(JavaFileSet(dir, "kopie"), false).use { re ->
            assertEquals(listOf(false, true, false), (0 until re.gameCount).map { re.header(it).deleted })
        }
        val err = runCatching {
            Scid5Database.open(JavaFileSet(dir, "aus4"), false).use { Scid5Database.convert(it, JavaFileSet(dir, "kopie")) }
        }.exceptionOrNull()
        assertTrue(err is java.io.IOException)
        assertEquals(setOf("aus4", "auspgn", "kopie"), dir.list()!!.map { it.substringBefore('.') }.toSet())
        assertEquals(9, dir.list()!!.size)
    }

    @Test fun compactScid5() {
        val dir = createTempDirectory().toFile()
        val rnd = Random(11)
        val list = ArrayList<Game>()
        Scid5Database.create(JavaFileSet(dir, "kp")).use { db ->
            repeat(40) { list.add(randomGame(rnd).also { g -> db.addGame(g) }) }
            // ungenutzter Platz durch Ersetzen und Löschen, Namen nur in gelöschten Partien
            repeat(5) { i -> val g = randomGame(rnd); db.replaceGame(i * 3, g); list[i * 3] = g }
            val lonely = randomGame(rnd).apply { white = "Nur hier"; event = "Einmalig" }
            db.addGame(lonely)
            db.deleteGames(listOf(db.gameCount - 1, 20))
            list.removeAt(20)
            for (i in listOf(1, 7, 30)) db.setDeleted(i, true)
        }
        // eine andere Datenbank mit gleichem Basisnamen darf nicht berührt werden
        File(dir, "kp.pgn").writeText("[Event \"x\"]\n\n*\n")
        val sizeBefore = File(dir, "kp.sg5").length()
        val namesBefore = File(dir, "kp.sn5").length()
        val removed = Scid5Database.compact(JavaFileSet(dir, "kp"))
        assertEquals(listOf(1, 7, 30), removed)
        for (i in removed.reversed()) list.removeAt(i)
        Scid5Database.open(JavaFileSet(dir, "kp"), false).use { re ->
            assertEquals(list.size, re.gameCount)
            for (i in list.indices) {
                assertEquals("Partie $i", Pgn.write(list[i]), Pgn.write(re.loadGame(i)))
                assertEquals(false, re.header(i).deleted)
            }
        }
        assertTrue(File(dir, "kp.sg5").length() < sizeBefore)
        assertTrue(File(dir, "kp.sn5").length() < namesBefore)
        assertEquals(setOf("kp.si5", "kp.sg5", "kp.sn5", "kp.pgn"), dir.list()!!.toSet())
        // weiter beschreibbar
        Scid5Database.open(JavaFileSet(dir, "kp"), true).use { it.addGame(list[0]) }
        Scid5Database.open(JavaFileSet(dir, "kp"), false).use { assertEquals(list.size + 1, it.gameCount) }
    }

    private fun scidRoundtrip(g: Game): Game {
        val enc = org.scidc2go.db.ScidFormat.encodeGame(g)
        return org.scidc2go.db.ScidFormat.decodeGame(enc.data, enc.entry) { _, _ -> "?" }
    }

    /** Zu lange Tags werden an einer Zeichengrenze gekürzt, Umlaute bleiben lesbar. */
    @Test fun longUtf8TagKeepsCharacters() {
        val g = Pgn.parseGame("[Annotator \"${"ä".repeat(200)}\"]\n[Ünterwegs \"x\"]\n\n1. e4 *")
        g.tags["${"ö".repeat(130)}"] = "y"
        val back = scidRoundtrip(g)
        assertEquals("ä".repeat(127), back.tags["Annotator"])
        assertEquals("x", back.tags["Ünterwegs"])
        assertEquals("y", back.tags["ö".repeat(120)])
    }

    /** Ein NUL im Kommentar darf die folgenden Kommentare nicht verschieben. */
    @Test fun nulInComment() {
        val g = Pgn.parseGame("1. e4 e5 2. Nf3 *")
        val (a, b, c) = g.root.mainLine()
        a.comment = "eins\u0000zwei"; b.comment = "drei"; c.comment = "vier"
        val back = scidRoundtrip(g).root.mainLine()
        assertEquals(listOf("einszwei", "drei", "vier"), back.map { it.comment })
    }

    /** Beschädigte Partiedaten werden mit einer Meldung abgewiesen, nicht mit einer IndexOutOfBoundsException. */
    @Test fun corruptGameDataIsRejected() {
        val cases = mapOf(
            "König e1 nach links unten vom Brett" to byteArrayOf(0, 0, 0x01, 15),
            "König schlägt eigenen Bauern" to byteArrayOf(0, 0, 0x07, 15),
            "Ende nach den Tags" to byteArrayOf(0),
            "Ende vor der Wertlänge" to byteArrayOf(3, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte()),
            "Ende nach Standardtag" to byteArrayOf(241.toByte()),
        )
        for ((label, data) in cases) {
            try {
                org.scidc2go.db.ScidFormat.decodeGame(data, org.scidc2go.db.ScidIndexEntry()) { _, _ -> "?" }
                throw AssertionError("$label: nicht abgewiesen")
            } catch (_: java.io.IOException) {
            } catch (e: RuntimeException) {
                throw AssertionError("$label: ${e.javaClass.simpleName}", e)
            }
        }
    }

    @Test fun ecoOutOfRange() {
        val f = org.scidc2go.db.ScidFormat
        assertEquals("E99", f.ecoToString(f.ecoFromString("E99")))
        assertEquals("", f.ecoToString(f.ecoFromString("E99") + 131))
        assertEquals("", f.ecoToString(65535))
    }
}
