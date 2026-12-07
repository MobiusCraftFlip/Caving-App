package com.caving.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

class SyncTest {
    /** An in-memory bucket with MD5 ETags, like S3. */
    class FakeRemote : Remote {
        val files = sortedMapOf<String, ByteArray>()
        val markers = sortedSetOf<String>()
        var calls = 0

        fun etag(b: ByteArray) = S3Client.hex(MessageDigest.getInstance("MD5").digest(b))
        fun put(rel: String, text: String) { files[rel] = text.toByteArray() }
        fun text(rel: String) = files[rel]?.let { String(it) }

        override fun list() = files.mapValues { RemoteFile(etag(it.value), it.value.size.toLong()) } to markers.toSet()
        override fun download(rel: String, dest: File) { calls++; dest.writeBytes(files[rel] ?: throw IOException("404 $rel")) }
        override fun upload(rel: String, src: File): String { calls++; files[rel] = src.readBytes(); return etag(files[rel]!!) }
        override fun delete(rel: String) { calls++; files.remove(rel) }
        override fun makeFolder(rel: String) { markers += rel }
        override fun deleteFolder(rel: String) { markers -= rel }
    }

    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var engine: SyncEngine
    private lateinit var remote: FakeRemote
    private var clock = 1_700_000_000_000L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("sync").toFile()
        root = File(dir, "library").apply { mkdirs() }
        engine = SyncEngine(root, File(dir, "state.tsv"), File(dir, "base"), "Pixel 7")
        remote = FakeRemote()
    }

    /** Writes a local file with a distinct modification time (as an edit would). */
    private fun write(rel: String, text: String) {
        val f = File(root, rel)
        f.parentFile!!.mkdirs()
        f.writeText(text)
        clock += 5000
        f.setLastModified(clock)
    }

    private fun local(rel: String) = File(root, rel).takeIf { it.isFile }?.readText()
    private fun sync() = engine.sync(remote, "test")

    @Test
    fun firstSyncKeepsEverything() {
        write("Caves/ExamplePot.jpg", "scan")
        write("Same.md", "same")
        write("Differs.md", "phone")
        remote.put("Club/Topo.pdf", "topo")
        remote.put("Same.md", "same")
        remote.put("Differs.md", "cloud")

        val r = sync()
        assertEquals("cloud has the phone's file", "scan", remote.text("Caves/ExamplePot.jpg"))
        assertEquals("phone has the cloud's file", "topo", local("Club/Topo.pdf"))
        assertEquals("cloud", local("Differs.md"))
        val copy = r.conflicts.single()
        assertTrue(copy, copy.startsWith("Differs (conflict Pixel 7 ") && copy.endsWith(").md"))
        assertEquals("phone", local(copy))
        assertEquals("phone", remote.text(copy))
        assertEquals(listOf<String>(), r.failed)

        val again = sync()
        assertEquals("Up to date", again.summary())
    }

    @Test
    fun changesGoBothWays() {
        write("a.md", "1")
        write("b.md", "1")
        write("c.md", "1")
        write("d.md", "1")
        sync()

        write("a.md", "phone edit")
        remote.put("b.md", "cloud edit")
        File(root, "c.md").delete()
        remote.files.remove("d.md")
        val r = sync()

        assertEquals("phone edit", remote.text("a.md"))
        assertEquals("cloud edit", local("b.md"))
        assertFalse("deleted here, so deleted there", remote.files.containsKey("c.md"))
        assertEquals("deleted there, so deleted here", null, local("d.md"))
        assertEquals(1, r.uploaded)
        assertEquals(1, r.downloaded)
        assertEquals(1, r.deletedHere)
        assertEquals(1, r.deletedThere)
        assertEquals("Up to date", sync().summary())
    }

    @Test
    fun aChangeBeatsADelete() {
        write("a.md", "1")
        write("b.md", "1")
        sync()
        write("a.md", "edited here")
        remote.files.remove("a.md")
        File(root, "b.md").delete()
        remote.put("b.md", "edited there")
        sync()
        assertEquals("edited here", remote.text("a.md"))
        assertEquals("edited there", local("b.md"))
    }

    @Test
    fun bothChangedKeepsBoth() {
        write("Notes/trip.md", "1")
        sync()
        write("Notes/trip.md", "phone")
        remote.put("Notes/trip.md", "cloud")
        val r = sync()
        assertEquals("cloud", local("Notes/trip.md"))
        assertEquals("phone", local(r.conflicts.single()))
        assertTrue(r.summary(), r.summary().contains("1 changed in both places"))
        assertEquals("Up to date", sync().summary())
    }

    @Test
    fun documentTypesAreCombined() {
        write("Caves/.doctypes", "survey\tExamplePot.jpg\ntopo\tP1.pdf\n")
        sync()
        // Here: P1 unmarked, P2 marked. There: ExamplePot changed to a route, P3 marked.
        write("Caves/.doctypes", "survey\tExamplePot.jpg\ntopo\tP2.pdf\n")
        remote.put("Caves/.doctypes", "route\tExamplePot.jpg\ntopo\tP1.pdf\ntopo\tP3.pdf\n")
        val r = sync()
        assertEquals(1, r.merged)
        val expected = "route\tExamplePot.jpg\ntopo\tP2.pdf\ntopo\tP3.pdf\n"
        assertEquals(expected, local("Caves/.doctypes"))
        assertEquals(expected, remote.text("Caves/.doctypes"))
        assertEquals("Up to date", sync().summary())
    }

    @Test
    fun hiddenAndTemporaryFilesStayPut() {
        write(".x.md.123.tmp", "temp")
        write("Caves/.ExamplePot.jpg.part", "half")
        write("Caves/.doctypes", "survey\tExamplePot.jpg\n")
        sync()
        assertEquals(setOf("Caves/.doctypes"), remote.files.keys)
        assertTrue(SyncEngine.isSynced("Caves/.doctypes", false))
        assertFalse(SyncEngine.isSynced(".hidden/a.md", false))
        assertFalse(SyncEngine.isSynced("a/../b", false))
        assertFalse(SyncEngine.isSynced("a//b", false))
    }

    @Test
    fun folders() {
        File(root, "Empty here").mkdirs()
        remote.markers += "Empty there"
        sync()
        assertTrue("Empty here" in remote.markers)
        assertTrue(File(root, "Empty there").isDirectory)

        // Removed in the cloud (with a file in it): removed here.
        write("Trip/notes.md", "n")
        sync()
        remote.files.remove("Trip/notes.md")
        remote.markers -= "Trip"
        sync()
        assertFalse(File(root, "Trip").exists())

        // Removed here: the marker goes from the cloud.
        File(root, "Empty here").delete()
        sync()
        assertFalse("Empty here" in remote.markers)
    }

    @Test
    fun anEmptyCloudChangesNothing() {
        write("a.md", "1")
        sync()
        remote.files.clear()
        val e = runCatching { sync() }.exceptionOrNull()
        assertTrue(e?.message, e is IOException && e.message!!.contains("empty"))
        assertEquals("1", local("a.md"))
        // Starting afresh puts it back up instead of deleting it here.
        engine.reset()
        sync()
        assertEquals("1", remote.text("a.md"))
    }

    @Test
    fun anotherLibraryStartsAfresh() {
        write("a.md", "1")
        sync()
        val other = FakeRemote()
        engine.sync(other, "another bucket")
        assertEquals("1", local("a.md"))
        assertEquals("1", other.text("a.md"))
    }

    @Test
    fun failuresAreRetried() {
        write("a.md", "1")
        write("b.md", "1")
        val flaky = object : Remote by remote {
            override fun upload(rel: String, src: File): String =
                if (rel == "a.md") throw IOException("timeout") else remote.upload(rel, src)
        }
        val r = engine.sync(flaky, "test")
        assertEquals(listOf("a.md: timeout"), r.failed)
        assertEquals("1", remote.text("b.md"))
        val again = sync()
        assertEquals(1, again.uploaded)
        assertEquals("1", remote.text("a.md"))
    }

    @Test
    fun mergeRules() {
        val base = mapOf("a" to "survey", "b" to "topo")
        val mine = mapOf("a" to "survey", "c" to "route")
        val theirs = mapOf("a" to "topo", "b" to "topo", "d" to "survey")
        assertEquals(mapOf("a" to "topo", "c" to "route", "d" to "survey"), SyncEngine.mergeTypeMaps(base, mine, theirs))
    }

    // ---------- S3 ----------

    /** The examples in AWS's "Signature Calculations for the Authorization Header". */
    @Test
    fun signsLikeAws() {
        val headers = listOf(
            "host" to "examplebucket.s3.amazonaws.com",
            "range" to "bytes=0-9",
            "x-amz-content-sha256" to S3Client.EMPTY_SHA256,
            "x-amz-date" to "20130524T000000Z",
        )
        val auth = S3Client.authorization(
            "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1",
            "GET", "/test.txt", emptyList(), headers, S3Client.EMPTY_SHA256, "20130524T000000Z",
        )
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
                "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            auth,
        )
        val list = S3Client.authorization(
            "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1",
            "GET", "/", listOf("max-keys" to "2", "prefix" to "J"), headers.filter { it.first != "range" },
            S3Client.EMPTY_SHA256, "20130524T000000Z",
        )
        assertTrue(list, list.endsWith("Signature=34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7"))
        assertEquals("Caves/ExamplePot%20survey%20%282%29.jpg", S3Client.uriEncode("Caves/ExamplePot survey (2).jpg", false))
        assertEquals("a%2Fb", S3Client.uriEncode("a/b", true))
        assertEquals("20130524T000000Z", S3Client.amzDate(1369353600000))
    }

    @Test
    fun listing() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
  <Name>b</Name><Prefix>lib/</Prefix><IsTruncated>true</IsTruncated><NextContinuationToken>abc==</NextContinuationToken>
  <Contents><Key>lib/ExamplePot &amp; co.jpg</Key><ETag>&quot;9b2cf535f27731c974343645a3985328&quot;</ETag><Size>1234</Size></Contents>
</ListBucketResult>"""
        val out = mutableListOf<S3Object>()
        assertEquals("abc==", S3Client.parseListing(xml.byteInputStream(), out))
        assertEquals(listOf(S3Object("lib/ExamplePot & co.jpg", 1234, "9b2cf535f27731c974343645a3985328")), out)
        // No XXE: a DOCTYPE's entities are never expanded (an undeclared entity is an error).
        val evil = """<?xml version="1.0"?>
<!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/hostname">]>
<ListBucketResult><Contents><Key>&x;</Key><Size>1</Size></Contents></ListBucketResult>"""
        val got = mutableListOf<S3Object>()
        val leaked = runCatching { S3Client.parseListing(evil.byteInputStream(), got) }.isSuccess &&
            got.any { it.key.isNotEmpty() }
        assertFalse("entity expanded: $got", leaked)
        assertEquals(
            "403 SignatureDoesNotMatch: nope (check the secret key, and the region)",
            S3Client.errorText(403, "<Error><Code>SignatureDoesNotMatch</Code><Message>nope</Message></Error>"),
        )
    }

    /** The file the desktop manager writes (serde_json, pretty) and sends to the phone. */
    @Test
    fun managerSettings() {
        val text = """{
  "endpoint": "https://s3.example.org",
  "region": "",
  "bucket": "caving",
  "prefix": "club/library",
  "access_key": "AK",
  "secret_key": "s\"e\\cé"
}"""
        val c = CloudConfig.fromJson(text)
        assertEquals(CloudConfig("https://s3.example.org", "", "caving", "club/library", "AK", "s\"e\\cé"), c)
        assertTrue(c.isComplete)
        assertEquals("club/library/", c.keyPrefix)
        assertEquals(c, CloudConfig.fromJson(c.toJson()))
        assertEquals(CloudConfig(bucket = "b"), CloudConfig.fromJson("""{"bucket": "b", "extra": {"x": [1, "]"]}, "n": 3}"""))
    }

    /**
     * The real-server tests' settings, from CAVING_S3_TEST: the manager's JSON (as its tests and
     * tools/garage-test-server.sh use), or `endpoint|bucket|access key|secret key`.
     */
    private fun realServerConfig(prefix: String): CloudConfig? {
        val spec = System.getenv("CAVING_S3_TEST")?.trim() ?: return null
        return if (spec.startsWith("{")) CloudConfig.fromJson(spec).copy(prefix = prefix)
        else spec.split('|').let { (endpoint, bucket, ak, sk) -> CloudConfig(endpoint, "", bucket, prefix, ak, sk) }
    }

    /** What the manager put in the cloud: set CAVING_S3_TEST as below, and CAVING_S3_PREFIX to its folder. */
    @Test
    fun managerUploads() {
        val prefix = System.getenv("CAVING_S3_PREFIX")
        val cfg = prefix?.let { realServerConfig(it) }
        assumeTrue("CAVING_S3_TEST / CAVING_S3_PREFIX not set", cfg != null)
        cfg!!
        val r = engine.sync(S3Remote(S3Client(cfg), cfg.keyPrefix), cfg.identity)
        println("MANAGER FILES: " + root.walkTopDown().filter { it != root }.map { it.relativeTo(root).invariantSeparatorsPath + if (it.isDirectory) "/" else " (${it.length()})" }.sorted().toList())
        println("DOCTYPES: " + local(".doctypes"))
        assertEquals(listOf<String>(), r.failed)
    }

    /**
     * Against a real S3 server (or tools/garage-test-server.sh): set CAVING_S3_TEST (see
     * [realServerConfig]). Works under the folder `caving-app-test/`.
     */
    @Test
    fun realServer() {
        val cfg = realServerConfig("caving-app-test")
        assumeTrue("CAVING_S3_TEST not set", cfg != null)
        cfg!!
        val s3 = S3Client(cfg)
        for (o in s3.listAll(cfg.keyPrefix)) s3.delete(o.key)
        val r = S3Remote(s3, cfg.keyPrefix)

        write("Caves/ExamplePot survey (2).jpg", "x".repeat(200_000))
        write("Caves/.doctypes", "survey\tExamplePot survey (2).jpg\n")
        write("it's & ü.md", "# hi")
        File(root, "Empty").mkdirs()
        s3.putBytes("caving-app-test/From manager/topo.pdf", "pdf".toByteArray())
        val first = engine.sync(r, cfg.identity)
        assertEquals(listOf<String>(), first.failed)
        assertEquals("pdf", local("From manager/topo.pdf"))
        val keys = s3.listAll(cfg.keyPrefix).map { it.key.removePrefix(cfg.keyPrefix) }.toSet()
        assertEquals(
            setOf("Caves/ExamplePot survey (2).jpg", "Caves/.doctypes", "it's & ü.md", "Empty/", "From manager/topo.pdf"),
            keys,
        )
        assertEquals("Up to date", engine.sync(r, cfg.identity).summary())
        s3.delete("caving-app-test/it's & ü.md")
        engine.sync(r, cfg.identity)
        assertEquals(null, local("it's & ü.md"))
        for (o in s3.listAll(cfg.keyPrefix)) s3.delete(o.key)
    }
}
