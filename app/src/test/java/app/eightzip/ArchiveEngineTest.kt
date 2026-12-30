package app.eightzip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ArchiveEngineTest {
    @Test
    fun roundTripAllFormats() {
        val tmp = Files.createTempDirectory("8zip").toFile()
        val src = tmp.resolve("data").apply { mkdirs() }
        src.resolve("a.txt").writeText("hello")
        src.resolve("sub").mkdirs()
        src.resolve("sub/b.txt").writeText("world")

        for (fmt in Format.values().filter { it.canCreate }) {
            val archive = tmp.resolve("out.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), archive, fmt)
            assertTrue(ArchiveEngine.list(archive).any { it.name.endsWith("a.txt") })
            val dest = tmp.resolve("x_${fmt.ext}")
            ArchiveEngine.extract(archive, dest)
            assertEquals("hello", dest.resolve("data/a.txt").readText())
            assertEquals("world", dest.resolve("data/sub/b.txt").readText())
        }
    }
}

class PasswordArchiveTest {
    private fun fixture(): Pair<java.io.File, java.io.File> {
        val tmp = Files.createTempDirectory("8zip-pw").toFile()
        val src = tmp.resolve("secret").apply { mkdirs() }
        src.resolve("a.txt").writeText("top secret")
        src.resolve("sub").mkdirs()
        src.resolve("sub/b.txt").writeText("also secret")
        return tmp to src
    }

    @Test
    fun encryptedRoundTrip() {
        for (fmt in listOf(Format.SEVEN_Z, Format.ZIP)) {
            val (tmp, src) = fixture()
            val archive = tmp.resolve("pw.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), archive, fmt, password = "p@ss word".toCharArray())
            // names stay listable without a password
            assertTrue(ArchiveEngine.list(archive).any { it.name.endsWith("a.txt") })
            // ciphertext must not contain the plaintext
            assertTrue(!String(archive.readBytes(), Charsets.ISO_8859_1).contains("top secret"))
            val dest = tmp.resolve("ok")
            ArchiveEngine.extract(archive, dest, password = "p@ss word".toCharArray())
            assertEquals("top secret", dest.resolve("secret/a.txt").readText())
            assertEquals("also secret", dest.resolve("secret/sub/b.txt").readText())
        }
    }

    @Test
    fun missingPasswordIsReported() {
        for (fmt in listOf(Format.SEVEN_Z, Format.ZIP)) {
            val (tmp, src) = fixture()
            val archive = tmp.resolve("pw.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), archive, fmt, password = "pw".toCharArray())
            val dest = tmp.resolve("nope")
            try { ArchiveEngine.extract(archive, dest); org.junit.Assert.fail("${fmt.label}: expected PasswordRequiredException") }
            catch (e: PasswordRequiredException) { }
            assertTrue("dest should be cleaned up", !dest.exists())
        }
    }

    @Test
    fun wrongPasswordIsReported() {
        for (fmt in listOf(Format.SEVEN_Z, Format.ZIP)) {
            val (tmp, src) = fixture()
            val archive = tmp.resolve("pw.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), archive, fmt, password = "right".toCharArray())
            val dest = tmp.resolve("bad")
            try { ArchiveEngine.extract(archive, dest, password = "wrong".toCharArray()); org.junit.Assert.fail("${fmt.label}: expected WrongPasswordException") }
            catch (e: WrongPasswordException) { }
            assertTrue("dest should be cleaned up", !dest.exists())
        }
    }

    @Test
    fun tarRejectsPassword() {
        val (tmp, src) = fixture()
        try { ArchiveEngine.compress(listOf(src), tmp.resolve("x.tar"), Format.TAR, password = "pw".toCharArray()); org.junit.Assert.fail() }
        catch (e: java.io.IOException) { }
    }
}

class RarTest {
    private fun rarFile(name: String = "t.rar"): java.io.File {
        val f = Files.createTempDirectory("8zip-rar").toFile().resolve(name)
        f.writeBytes(javaClass.getResourceAsStream("/hello.rar")!!.readBytes())
        return f
    }

    @Test
    fun listsAndExtractsRar4() {
        val rar = rarFile()
        assertEquals("hello.txt", ArchiveEngine.list(rar).single().name)
        val dest = rar.parentFile.resolve("out")
        ArchiveEngine.extract(rar, dest)
        assertEquals("hello from rar\n", dest.resolve("hello.txt").readText())
    }

    @Test
    fun rar5GivesFriendlyError() {
        val f = Files.createTempDirectory("8zip-rar5").toFile().resolve("v5.rar")
        f.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) + ByteArray(64))
        try { ArchiveEngine.list(f); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("RAR5")) }
    }

    @Test
    fun garbageRarIsAnError() {
        val f = Files.createTempDirectory("8zip-bad").toFile().resolve("bad.rar")
        f.writeText("this is not a rar file at all")
        try { ArchiveEngine.extract(f, f.parentFile.resolve("o")); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { }
    }

    @Test
    fun rarCannotBeCreated() {
        val tmp = Files.createTempDirectory("8zip-nocreate").toFile()
        try { ArchiveEngine.compress(listOf(tmp), tmp.resolve("x.rar"), Format.RAR); org.junit.Assert.fail() }
        catch (e: java.io.IOException) { }
    }
}


class Rar5AndDeleteTest {
    private fun rar5(): java.io.File {
        val f = Files.createTempDirectory("8zip-rar5b").toFile().resolve("v5.rar")
        f.writeBytes(javaClass.getResourceAsStream("/hello5.rar")!!.readBytes())
        return f
    }

    @Test
    fun detectsRar5Signature() {
        assertTrue(ArchiveEngine.isRar5(rar5()))
        val v4 = Files.createTempDirectory("8zip-v4").toFile().resolve("v4.rar")
        v4.writeBytes(javaClass.getResourceAsStream("/hello.rar")!!.readBytes())
        assertTrue(!ArchiveEngine.isRar5(v4))
    }

    @Test
    fun rar5WithoutBackendIsFriendlyError() {
        ArchiveEngine.rar5Reader = null
        try { ArchiveEngine.list(rar5()); org.junit.Assert.fail() }
        catch (e: java.io.IOException) { assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("RAR5")) }
    }

    @Test
    fun rar5IsRoutedToTheBackendWithSafePaths() {
        val seen = mutableListOf<String>()
        ArchiveEngine.rar5Reader = object : Rar5Reader {
            override fun list(archive: java.io.File) = listOf(EntryInfo("x.txt", 1, false))
            override fun extract(archive: java.io.File, resolve: (String) -> java.io.File, progress: Progress, accept: (String) -> Boolean) {
                val out = resolve("dir/x.txt"); out.parentFile.mkdirs(); out.writeText("via backend"); progress.onFile("dir/x.txt"); seen += "ok"
                try { resolve("../evil.txt"); org.junit.Assert.fail("traversal must be blocked") } catch (e: java.io.IOException) { seen += "blocked" }
            }
        }
        try {
            val rar = rar5()
            assertEquals("x.txt", ArchiveEngine.list(rar).single().name)
            val dest = rar.parentFile.resolve("o")
            ArchiveEngine.extract(rar, dest)
            assertEquals("via backend", dest.resolve("dir/x.txt").readText())
            assertEquals(listOf("ok", "blocked"), seen)
        } finally { ArchiveEngine.rar5Reader = null }
    }

    @Test
    fun deleteTreeRemovesFoldersButNeverFollowsSymlinks() {
        val tmp = Files.createTempDirectory("8zip-del").toFile()
        val keep = tmp.resolve("keep").apply { mkdirs() }
        keep.resolve("precious.txt").writeText("do not delete")
        val victim = tmp.resolve("victim").apply { mkdirs() }
        victim.resolve("a.txt").writeText("a")
        victim.resolve("sub").mkdirs(); victim.resolve("sub/b.txt").writeText("b")
        Files.createSymbolicLink(victim.resolve("link").toPath(), keep.toPath())
        ArchiveEngine.deleteTree(victim)
        assertTrue(!victim.exists())
        assertEquals("do not delete", keep.resolve("precious.txt").readText())
        val single = tmp.resolve("one.txt").apply { writeText("x") }
        ArchiveEngine.deleteTree(single)
        assertTrue(!single.exists())
    }
}


class PartialExtractTest {
    private fun fixture(): Pair<java.io.File, java.io.File> {
        val tmp = Files.createTempDirectory("8zip-part").toFile()
        val src = tmp.resolve("data").apply { mkdirs() }
        src.resolve("a.txt").writeText("A")
        src.resolve("c.txt").writeText("C")
        src.resolve("sub").mkdirs()
        src.resolve("sub/b.txt").writeText("B")
        src.resolve("sub/deep").mkdirs()
        src.resolve("sub/deep/d.txt").writeText("D")
        src.resolve("subway.txt").writeText("not inside sub")
        return tmp to src
    }

    private fun archives(): List<Triple<String, java.io.File, CharArray?>> {
        val (tmp, src) = fixture()
        val out = mutableListOf<Triple<String, java.io.File, CharArray?>>()
        for (fmt in Format.values().filter { it.canCreate }) {
            val f = tmp.resolve("plain.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), f, fmt)
            out += Triple(fmt.label, f, null)
            if (fmt.supportsPassword) {
                val pw = "s3cret".toCharArray()
                val e = tmp.resolve("enc.${fmt.ext}")
                ArchiveEngine.compress(listOf(src), e, fmt, password = pw)
                out += Triple("${fmt.label}+password", e, pw)
            }
        }
        return out
    }

    @Test
    fun extractsOnlyTheSelectedFile() {
        for ((label, f, pw) in archives()) {
            val dest = f.parentFile.resolve("one_${f.name}")
            ArchiveEngine.extract(f, dest, password = pw, only = listOf("data/a.txt"))
            assertEquals("$label a.txt", "A", dest.resolve("data/a.txt").readText())
            assertTrue("$label: c.txt must not be extracted", !dest.resolve("data/c.txt").exists())
            assertTrue("$label: sub must not be extracted", !dest.resolve("data/sub").exists())
        }
    }

    @Test
    fun selectingAFolderTakesEverythingInsideButNotLookalikes() {
        for ((label, f, pw) in archives()) {
            val dest = f.parentFile.resolve("dir_${f.name}")
            ArchiveEngine.extract(f, dest, password = pw, only = listOf("data/sub/"))
            assertEquals("$label b.txt", "B", dest.resolve("data/sub/b.txt").readText())
            assertEquals("$label d.txt", "D", dest.resolve("data/sub/deep/d.txt").readText())
            assertTrue("$label: a.txt must not be extracted", !dest.resolve("data/a.txt").exists())
            assertTrue("$label: 'subway.txt' shares a prefix with 'sub' but isn't inside it", !dest.resolve("data/subway.txt").exists())
        }
    }

    @Test
    fun noSelectionMeansEverything() {
        for ((label, f, pw) in archives()) {
            val dest = f.parentFile.resolve("all_${f.name}")
            ArchiveEngine.extract(f, dest, password = pw)
            assertEquals(label, "D", dest.resolve("data/sub/deep/d.txt").readText())
            assertEquals(label, "C", dest.resolve("data/c.txt").readText())
        }
    }

    @Test
    fun rarSelection() {
        val rar = Files.createTempDirectory("8zip-rarsel").toFile().resolve("t.rar")
        rar.writeBytes(javaClass.getResourceAsStream("/hello.rar")!!.readBytes())
        val hit = rar.parentFile.resolve("hit"); ArchiveEngine.extract(rar, hit, only = listOf("hello.txt"))
        assertEquals("hello from rar\n", hit.resolve("hello.txt").readText())
        val miss = rar.parentFile.resolve("miss"); ArchiveEngine.extract(rar, miss, only = listOf("other.txt"))
        assertTrue(!miss.resolve("hello.txt").exists())
    }
}


class DeleteOriginalsTest {
    private fun fixture(): Pair<java.io.File, List<java.io.File>> {
        val tmp = Files.createTempDirectory("8zip-orig").toFile()
        val folder = tmp.resolve("photos").apply { mkdirs() }
        folder.resolve("1.jpg").writeText("one"); folder.resolve("2.jpg").writeText("two")
        folder.resolve("sub").mkdirs(); folder.resolve("sub/3.jpg").writeText("three")
        val file = tmp.resolve("notes.txt").apply { writeText("notes") }
        return tmp to listOf(folder, file)
    }

    @Test
    fun originalsAreDeletedOnlyAfterAVerifiedArchive() {
        for (fmt in Format.values().filter { it.canCreate }) {
            val (tmp, sources) = fixture()
            val archive = tmp.resolve("out.${fmt.ext}")
            ArchiveEngine.compress(sources, archive, fmt)
            ArchiveEngine.deleteSourcesAfterCompress(sources, archive)
            assertTrue("${fmt.label}: originals should be gone", sources.none { it.exists() })
            val back = tmp.resolve("back_${fmt.ext}")
            ArchiveEngine.extract(archive, back)
            assertEquals(fmt.label, "three", back.resolve("photos/sub/3.jpg").readText())
            assertEquals(fmt.label, "notes", back.resolve("notes.txt").readText())
        }
    }

    @Test
    fun brokenArchiveKeepsTheOriginals() {
        val (tmp, sources) = fixture()
        val fake = tmp.resolve("fake.zip").apply { writeText("not really a zip") }
        try { ArchiveEngine.deleteSourcesAfterCompress(sources, fake); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { }
        assertTrue("originals must survive", sources.all { it.exists() })
        val missing = tmp.resolve("missing.7z")
        try { ArchiveEngine.deleteSourcesAfterCompress(sources, missing); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { }
        assertTrue(sources.all { it.exists() })
    }

    @Test
    fun incompleteArchiveKeepsTheOriginals() {
        val (tmp, sources) = fixture()
        val onlyOne = tmp.resolve("partial.zip")
        ArchiveEngine.compress(listOf(sources[1]), onlyOne, Format.ZIP)   // archive holds just notes.txt
        try { ArchiveEngine.deleteSourcesAfterCompress(sources, onlyOne); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("incomplete")) }
        assertTrue(sources.all { it.exists() })
    }

    @Test
    fun archiveInsideTheSourcesIsRefused() {
        val (tmp, sources) = fixture()
        val inside = sources[0].resolve("inside.zip")
        ArchiveEngine.compress(listOf(sources[1]), inside, Format.ZIP)
        try { ArchiveEngine.deleteSourcesAfterCompress(sources, inside); org.junit.Assert.fail("expected IOException") }
        catch (e: java.io.IOException) { }
        assertTrue(sources.all { it.exists() })
    }
}


class TrashTest {
    private fun setup(): Triple<java.io.File, Trash, java.io.File> {
        val tmp = Files.createTempDirectory("8zip-trash").toFile()
        val docs = tmp.resolve("docs").apply { mkdirs() }
        return Triple(tmp, Trash(tmp.resolve(".8zip-trash")), docs)
    }

    @Test
    fun trashAndRestoreAFileAndAFolder() {
        val (_, trash, docs) = setup()
        val file = docs.resolve("a.txt").apply { writeText("A") }
        val folder = docs.resolve("pics").apply { mkdirs() }
        folder.resolve("1.jpg").writeText("one"); folder.resolve("deep").mkdirs(); folder.resolve("deep/2.jpg").writeText("two")

        trash.moveToTrash(file); trash.moveToTrash(folder)
        assertTrue(!file.exists() && !folder.exists())
        val items = trash.list()
        assertEquals(setOf("a.txt", "pics"), items.map { it.name }.toSet())
        assertTrue(items.first { it.name == "pics" }.isDirectory)
        assertEquals(6L, items.first { it.name == "pics" }.size)   // "one" + "two"

        for (it in items) trash.restore(it.id)
        assertEquals("A", file.readText())
        assertEquals("two", folder.resolve("deep/2.jpg").readText())
        assertTrue(trash.list().isEmpty())
    }

    @Test
    fun restoreNeverOverwritesAndRecreatesMissingFolders() {
        val (_, trash, docs) = setup()
        val f = docs.resolve("report.txt").apply { writeText("old") }
        val item = trash.moveToTrash(f)
        f.writeText("new one made since")                       // something took the name meanwhile
        val back = trash.restore(item.id)
        assertEquals("report (1).txt", back.name)
        assertEquals("old", back.readText())
        assertEquals("new one made since", f.readText())        // untouched

        val g = docs.resolve("gone/inner.txt").apply { parentFile.mkdirs(); writeText("G") }
        val item2 = trash.moveToTrash(g)
        docs.resolve("gone").deleteRecursively()                // original folder no longer exists
        assertEquals("G", trash.restore(item2.id).readText())
        assertTrue(docs.resolve("gone/inner.txt").exists())
    }

    @Test
    fun deletePermanentlyEmptyAndPurge() {
        val (_, trash, docs) = setup()
        val ids = (1..3).map { trash.moveToTrash(docs.resolve("f$it").apply { writeText("x") }).id }
        trash.deletePermanently(ids[0])
        assertEquals(2, trash.list().size)
        assertEquals(0, trash.purgeDeletedBefore(0))                        // nothing is older than the epoch
        assertEquals(2, trash.list().size)
        assertEquals(2, trash.purgeDeletedBefore(System.currentTimeMillis() + 10_000))   // everything is older than "soon"
        assertTrue(trash.list().isEmpty())
        trash.moveToTrash(docs.resolve("g").apply { writeText("x") }); trash.empty()
        assertTrue(trash.list().isEmpty())
    }

    @Test
    fun refusesToTrashSomethingAlreadyInTheTrash() {
        val (_, trash, docs) = setup()
        trash.moveToTrash(docs.resolve("a").apply { writeText("x") })
        val inside = trash.dir.listFiles()!!.first()
        try { trash.moveToTrash(inside); org.junit.Assert.fail("expected IOException") } catch (e: java.io.IOException) { }
        try { trash.moveToTrash(docs.resolve("missing")); org.junit.Assert.fail("expected IOException") } catch (e: java.io.IOException) { }
    }

    @Test
    fun symlinksAreMovedNotFollowed() {
        val (tmp, trash, docs) = setup()
        val keep = tmp.resolve("keep").apply { mkdirs() }.also { it.resolve("precious.txt").writeText("safe") }
        val folder = docs.resolve("withlink").apply { mkdirs() }
        Files.createSymbolicLink(folder.resolve("link").toPath(), keep.toPath())
        val item = trash.moveToTrash(folder)
        trash.deletePermanently(item.id)
        assertEquals("safe", keep.resolve("precious.txt").readText())
    }

    @Test
    fun deleteOriginalsCanUseTheTrash() {
        val (tmp, trash, docs) = setup()
        val a = docs.resolve("a.txt").apply { writeText("A") }
        val archive = tmp.resolve("out.zip")
        ArchiveEngine.compress(listOf(a), archive, Format.ZIP)
        ArchiveEngine.deleteSourcesAfterCompress(listOf(a), archive) { trash.moveToTrash(it) }
        assertTrue(!a.exists())
        trash.restore(trash.list().single().id)
        assertEquals("A", a.readText())
    }
}


class SniffTest {
    @Test
    fun identifiesEveryFormatFromItsBytesNotItsName() {
        val tmp = Files.createTempDirectory("8zip-sniff").toFile()
        val src = tmp.resolve("data").apply { mkdirs() }.also { it.resolve("a.txt").writeText("hello") }
        for (fmt in Format.values().filter { it.canCreate }) {
            val real = tmp.resolve("real.${fmt.ext}")
            ArchiveEngine.compress(listOf(src), real, fmt)
            val disguised = tmp.resolve("download_${fmt.ext}.bin").also { real.copyTo(it) }
            assertEquals(fmt.label, fmt, ArchiveEngine.sniff(disguised))
        }
        val rar = tmp.resolve("x.dat").also { it.writeBytes(javaClass.getResourceAsStream("/hello.rar")!!.readBytes()) }
        assertEquals(Format.RAR, ArchiveEngine.sniff(rar))
        val rar5 = tmp.resolve("y.dat").also { it.writeBytes(javaClass.getResourceAsStream("/hello5.rar")!!.readBytes()) }
        assertEquals(Format.RAR, ArchiveEngine.sniff(rar5))
    }

    @Test
    fun nonArchivesAreNotMistaken() {
        val tmp = Files.createTempDirectory("8zip-sniff2").toFile()
        assertEquals(null, ArchiveEngine.sniff(tmp.resolve("text.txt").apply { writeText("just some text, long enough not to matter") }))
        assertEquals(null, ArchiveEngine.sniff(tmp.resolve("empty").apply { writeBytes(ByteArray(0)) }))
        assertEquals(null, ArchiveEngine.sniff(tmp.resolve("missing")))
        assertEquals(null, ArchiveEngine.sniff(tmp.resolve("png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) }))
    }
}


class LatestDownloadTest {
    private fun file(dir: java.io.File, name: String, ageMs: Long, content: String = "x", now: Long): java.io.File =
        dir.resolve(name).apply { writeText(content); setLastModified(now - ageMs) }

    @Test
    fun picksTheNewestArchiveAndIgnoresEverythingElse() {
        val dir = Files.createTempDirectory("8zip-dl").toFile()
        val now = System.currentTimeMillis()
        file(dir, "old.zip", 5 * 86_400_000L, now = now)
        val newest = file(dir, "new.7z", 60_000L, now = now)
        file(dir, "newer.apk", 10_000L, now = now)                // installers don't count
        file(dir, "tool.jar", 10_000L, now = now)
        file(dir, "photo.jpg", 5_000L, now = now)                 // not an archive
        file(dir, ".hidden.zip", 5_000L, now = now)               // hidden
        file(dir, "empty.zip", 5_000L, content = "", now = now)   // empty
        file(dir, "still-writing.zip", 500L, now = now)           // touched <2s ago: probably mid-download
        file(dir, "movie.zip.crdownload", 5_000L, now = now)      // partial download
        dir.resolve("folder.zip").mkdirs()                        // a folder, not a file
        assertEquals(newest, LatestDownload.find(dir, now))
    }

    @Test
    fun noArchivesMeansNull() {
        val dir = Files.createTempDirectory("8zip-dl2").toFile()
        val now = System.currentTimeMillis()
        assertEquals(null, LatestDownload.find(dir, now))
        file(dir, "notes.txt", 60_000L, now = now)
        assertEquals(null, LatestDownload.find(dir, now))
        assertEquals(null, LatestDownload.find(dir.resolve("missing"), now))
    }

    @Test
    fun recognisesEveryArchiveType() {
        val now = System.currentTimeMillis()
        for (n in listOf("a.zip", "a.7z", "a.rar", "a.tar", "a.tar.gz", "a.tgz", "A.ZIP")) {
            val dir = Files.createTempDirectory("8zip-dl3").toFile()
            val f = file(dir, n, 60_000L, now = now)
            assertEquals(n, f, LatestDownload.find(dir, now))
        }
    }
}


class CompatibilityTest {
    private fun fixture(): Pair<java.io.File, List<java.io.File>> {
        val tmp = Files.createTempDirectory("8zip-compat").toFile()
        val folder = tmp.resolve("MyFolder").apply { mkdirs() }
        folder.resolve("a.txt").writeText("A"); folder.resolve("sub/deep").mkdirs(); folder.resolve("sub/deep/b.txt").writeText("B")
        val single = tmp.resolve("single.txt").apply { writeText("S") }
        return tmp to listOf(folder, single)
    }

    private fun fileNames(a: java.io.File) = ArchiveEngine.list(a).filter { !it.isDirectory }.map { it.name.trimEnd('/') }.sorted()

    @Test
    fun everyFormatStoresTheSameCleanPaths() {
        val (tmp, srcs) = fixture()
        val expected = listOf("MyFolder/a.txt", "MyFolder/sub/deep/b.txt", "single.txt")
        for (fmt in Format.values().filter { it.canCreate }) {
            val plain = tmp.resolve("p.${fmt.ext}"); ArchiveEngine.compress(srcs, plain, fmt)
            assertEquals("${fmt.label} plain", expected, fileNames(plain))
            if (fmt.supportsPassword) {
                val enc = tmp.resolve("e.${fmt.ext}"); ArchiveEngine.compress(srcs, enc, fmt, password = "pw".toCharArray())
                assertEquals("${fmt.label} AES", expected, fileNames(enc))          // used to leak a "parent/" prefix for zip
            }
        }
        val legacy = tmp.resolve("l.zip"); ArchiveEngine.compress(srcs, legacy, Format.ZIP, password = "pw".toCharArray(), legacyZipCrypto = true)
        assertEquals("zip ZipCrypto", expected, fileNames(legacy))
    }

    @Test
    fun sevenZipFolderEntriesHaveNoTrailingSlash() {
        val (tmp, srcs) = fixture()
        val a = tmp.resolve("x.7z"); ArchiveEngine.compress(srcs, a, Format.SEVEN_Z)
        val dirs = ArchiveEngine.list(a).filter { it.isDirectory }.map { it.name }
        assertTrue(dirs.toString(), dirs.isNotEmpty() && dirs.none { it.endsWith("/") })
    }

    @Test
    fun legacyZipCryptoRoundTripsAndWrongPasswordIsCaught() {
        val (tmp, srcs) = fixture()
        val z = tmp.resolve("legacy.zip"); ArchiveEngine.compress(srcs, z, Format.ZIP, password = "s3cret".toCharArray(), legacyZipCrypto = true)
        val out = tmp.resolve("o"); ArchiveEngine.extract(z, out, password = "s3cret".toCharArray())
        assertEquals("B", out.resolve("MyFolder/sub/deep/b.txt").readText())
        try { ArchiveEngine.extract(z, tmp.resolve("o2"), password = "nope".toCharArray()); org.junit.Assert.fail("expected WrongPasswordException") }
        catch (e: WrongPasswordException) { }
        try { ArchiveEngine.extract(z, tmp.resolve("o3")); org.junit.Assert.fail("expected PasswordRequiredException") }
        catch (e: PasswordRequiredException) { }
    }

    @Test
    fun legacyIsRejectedForFormatsWithoutPasswords() {
        val (tmp, srcs) = fixture()
        try { ArchiveEngine.compress(srcs, tmp.resolve("x.tar"), Format.TAR, password = "pw".toCharArray(), legacyZipCrypto = true); org.junit.Assert.fail() }
        catch (e: java.io.IOException) { }
    }
}


class VerifyTest {
    private fun fixture(): Pair<java.io.File, List<java.io.File>> {
        val tmp = Files.createTempDirectory("8zip-verify").toFile()
        val folder = tmp.resolve("data").apply { mkdirs() }
        folder.resolve("text.txt").writeText("some compressible text ".repeat(5000))
        folder.resolve("rand.bin").writeBytes(ByteArray(400_000).also { java.util.Random(7).nextBytes(it) })
        folder.resolve("sub").mkdirs(); folder.resolve("sub/small.txt").writeText("small")
        folder.resolve("empty.txt").writeText("")
        return tmp to listOf(folder)
    }

    @Test
    fun goodArchivesVerifyInEveryFormatAndMode() {
        val (tmp, srcs) = fixture()
        for (fmt in Format.values().filter { it.canCreate }) {
            val a = tmp.resolve("g.${fmt.ext}"); ArchiveEngine.compress(srcs, a, fmt)
            assertEquals("${fmt.label}", 4, ArchiveEngine.verify(a))
            if (fmt.supportsPassword) {
                val e = tmp.resolve("e.${fmt.ext}"); ArchiveEngine.compress(srcs, e, fmt, password = "pw".toCharArray())
                assertEquals("${fmt.label} AES", 4, ArchiveEngine.verify(e, "pw".toCharArray()))
            }
        }
        val z = tmp.resolve("legacy.zip"); ArchiveEngine.compress(srcs, z, Format.ZIP, password = "pw".toCharArray(), legacyZipCrypto = true)
        assertEquals(4, ArchiveEngine.verify(z, "pw".toCharArray()))
    }

    @Test
    fun corruptedArchivesAreCaught() {
        val (tmp, srcs) = fixture()
        for (fmt in Format.values().filter { it.canCreate }) {
            val a = tmp.resolve("bad.${fmt.ext}"); ArchiveEngine.compress(srcs, a, fmt)
            val bytes = a.readBytes()
            // A plain .tar has no checksums over file data, so only truncation/header damage can be detected there.
            for (pos in if (fmt == Format.TAR) emptyList() else listOf(bytes.size / 3, bytes.size / 2)) {   // flip bits inside the data
                val damaged = bytes.copyOf().also { it[pos] = (it[pos].toInt() xor 0x5A).toByte() }
                val b = tmp.resolve("damaged_${pos}.${fmt.ext}"); b.writeBytes(damaged)
                try { ArchiveEngine.verify(b); org.junit.Assert.fail("${fmt.label}: damage at byte $pos went unnoticed") }
                catch (e: java.io.IOException) { }
            }
            val cut = tmp.resolve("cut.${fmt.ext}"); cut.writeBytes(bytes.copyOf(bytes.size * 2 / 3))   // a truncated copy
            try { ArchiveEngine.verify(cut); org.junit.Assert.fail("${fmt.label}: truncation went unnoticed") }
            catch (e: java.io.IOException) { }
        }
    }
}


class AuditRegressionTest {
    private fun fixture(): Pair<java.io.File, java.io.File> {
        val tmp = Files.createTempDirectory("8zip-audit").toFile()
        val folder = tmp.resolve("data").apply { mkdirs() }
        folder.resolve("a.txt").writeText("some text ".repeat(200)); folder.resolve("empty").mkdirs()
        return tmp to folder
    }

    private fun expectIOException(what: String, block: () -> Unit) {
        try { block() } catch (e: java.io.IOException) { return }
        org.junit.Assert.fail("$what: expected IOException")
    }

    /** Folders used to carry an empty Zip64 field that nothing needs and strict readers may reject. */
    @Test
    fun plainZipHasNoZip64FieldsInLocalHeaders() {
        val (tmp, folder) = fixture()
        val zip = tmp.resolve("x.zip"); ArchiveEngine.compress(listOf(folder), zip, Format.ZIP)
        val b = java.nio.ByteBuffer.wrap(zip.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        net.lingala.zip4j.ZipFile(zip).use { z ->
            for (h in z.fileHeaders) {
                val at = h.offsetLocalHeader.toInt()
                var p = at + 30 + b.getShort(at + 26)
                val end = p + b.getShort(at + 28)
                while (p < end) { assertTrue(h.fileName, b.getShort(p).toInt() != 0x0001); p += 4 + b.getShort(p + 2) }
            }
        }
    }

    @Test
    fun failedCompressLeavesNothingBehind() {
        val (tmp, folder) = fixture()
        val out = tmp.resolve("out").apply { mkdirs() }
        for (fmt in Format.values().filter { it.canCreate }) {
            expectIOException(fmt.label) {
                ArchiveEngine.createVerified(listOf(folder, tmp.resolve("vanished.txt").also { it.writeText("x") }), out.resolve("x.${fmt.ext}"), fmt,
                    { name -> if (name == "vanished.txt") { tmp.resolve("vanished.txt").delete(); throw java.io.IOException("gone") } })
            }
            assertEquals(fmt.label, emptyList<String>(), out.list()!!.toList())
        }
        ArchiveEngine.createVerified(listOf(folder), out.resolve("ok.zip"), Format.ZIP)
        assertEquals(listOf("ok.zip"), out.list()!!.toList())
    }

    @Test
    fun damagedZipIsReportedWhenExtracting() {
        val (tmp, _) = fixture()
        val zip = tmp.resolve("stored.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            val data = "PAYLOAD-PAYLOAD".toByteArray()
            z.putNextEntry(java.util.zip.ZipEntry("f.txt").apply {
                method = java.util.zip.ZipEntry.STORED; size = data.size.toLong(); crc = java.util.zip.CRC32().apply { update(data) }.value
            })
            z.write(data); z.closeEntry()
        }
        zip.writeBytes(String(zip.readBytes(), Charsets.ISO_8859_1).replace("PAYLOAD-", "PAYL0AD-").toByteArray(Charsets.ISO_8859_1))
        expectIOException("damaged") { ArchiveEngine.extract(zip, tmp.resolve("o")) }
    }

    @Test
    fun symlinksInAnEncryptedZipAreNotCreated() {
        val (tmp, _) = fixture()
        val outside = tmp.resolve("outside.txt")
        val zip = tmp.resolve("evil.zip"); val pw = "pw".toCharArray()
        net.lingala.zip4j.ZipFile(zip, pw).use { z ->
            z.addStream(outside.path.byteInputStream(), net.lingala.zip4j.model.ZipParameters().apply {
                fileNameInZip = "link"; isEncryptFiles = true; encryptionMethod = net.lingala.zip4j.model.enums.EncryptionMethod.AES
            })
        }
        // Mark the entry as a unix symlink in the central directory.
        val b = zip.readBytes(); val cd = String(b, Charsets.ISO_8859_1).lastIndexOf("PK\u0001\u0002")
        b[cd + 5] = 3; b[cd + 40] = 0xFF.toByte(); b[cd + 41] = 0xA1.toByte(); zip.writeBytes(b)
        val out = tmp.resolve("o"); ArchiveEngine.extract(zip, out, password = pw)
        assertTrue(!Files.isSymbolicLink(out.resolve("link").toPath()))
        assertTrue(!outside.exists())
    }

    @Test
    fun namesAndroidRefusesAreReplaced() {
        val (tmp, _) = fixture()
        val zip = tmp.resolve("mac.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("Shot 10:30?.txt")); z.write("hi".toByteArray()); z.closeEntry()
        }
        val out = tmp.resolve("o"); ArchiveEngine.extract(zip, out)
        assertEquals("hi", out.resolve("Shot 10_30_.txt").readText())
    }

    /** Names picked from the list must be the ones extraction looks for, also without the UTF-8 flag. */
    @Test
    fun partialExtractWorksForUnflaggedNames() {
        val (tmp, _) = fixture()
        val zip = tmp.resolve("mac.zip")
        org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(zip).use { z ->
            z.setUseLanguageEncodingFlag(false)
            z.putArchiveEntry(org.apache.commons.compress.archivers.zip.ZipArchiveEntry("café.txt")); z.write("hi".toByteArray()); z.closeArchiveEntry()
        }
        val name = ArchiveEngine.list(zip).single().name
        val out = tmp.resolve("o"); ArchiveEngine.extract(zip, out, only = listOf(name))
        assertEquals("hi", out.resolve(name).readText())
    }
}
