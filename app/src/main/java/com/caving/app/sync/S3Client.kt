package com.caving.app.sync

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** An object from a bucket listing. [etag] has no quotes (an MD5 for plain uploads on most servers). */
data class S3Object(val key: String, val size: Long, val etag: String)

class S3Exception(val status: Int, message: String) : IOException(message)

/**
 * A minimal S3 client (list, get, put, delete) signed with AWS Signature Version 4, the same as
 * the desktop manager's `s3.rs`. Path-style URLs, so it works with AWS and self-hosted servers.
 * Uploads stream from the file with an unsigned payload.
 */
class S3Client(private val cfg: CloudConfig) {
    private val base: String
    private val host: String
    private val region = cfg.region.trim().ifEmpty { "us-east-1" }
    private val bucket = cfg.bucket.trim()

    init {
        val b = cfg.endpoint.trim().trimEnd('/')
        val scheme = b.substringBefore("://", "")
        require(scheme == "http" || scheme == "https") { "The server address must start with http:// or https://" }
        val rest = b.substringAfter("://")
        require(rest.isNotEmpty() && !rest.contains('/')) { "The server address is just the server (no path); the bucket has its own field" }
        require(bucket.isNotEmpty() && !bucket.contains('/')) { "Invalid bucket name" }
        host = rest.removeSuffix(if (scheme == "https") ":443" else ":80")
        base = "$scheme://$host"
    }

    /** Every object whose key starts with [prefix]. */
    fun listAll(prefix: String): List<S3Object> {
        val out = mutableListOf<S3Object>()
        var token: String? = null
        do {
            val q = buildList {
                add("list-type" to "2")
                add("prefix" to prefix)
                token?.let { add("continuation-token" to it) }
            }
            val c = open("GET", "", q, EMPTY_SHA256)
            token = c.use { parseListing(it.body(), out) }
        } while (token != null)
        return out
    }

    /** Downloads [key] to [dest], through a temporary file next to it. */
    fun download(key: String, dest: File) {
        val tmp = File(dest.parentFile, ".${dest.name}.part")
        try {
            open("GET", key, emptyList(), EMPTY_SHA256).use { c ->
                c.body().use { inp -> tmp.outputStream().use { inp.copyTo(it, 64 * 1024) } }
            }
            if (!tmp.renameTo(dest)) {
                dest.delete()
                if (!tmp.renameTo(dest)) throw IOException("Couldn't save ${dest.name}")
            }
        } finally {
            tmp.delete()
        }
    }

    /** Uploads a file. Returns the new ETag. */
    fun upload(key: String, src: File): String {
        val len = src.length()
        val c = open("PUT", key, emptyList(), if (len == 0L) EMPTY_SHA256 else UNSIGNED, length = len) { out ->
            src.inputStream().use { it.copyTo(out, 64 * 1024) }
        }
        return c.use { it.etag() }
    }

    fun putBytes(key: String, data: ByteArray): String {
        val c = open("PUT", key, emptyList(), hex(sha256(data)), length = data.size.toLong()) { it.write(data) }
        return c.use { it.etag() }
    }

    fun delete(key: String) {
        try {
            open("DELETE", key, emptyList(), EMPTY_SHA256).use { }
        } catch (e: S3Exception) {
            if (e.status != 404) throw e
        }
    }

    private class Response(val conn: HttpURLConnection) : AutoCloseable {
        fun body(): InputStream = conn.inputStream
        fun etag(): String = conn.getHeaderField("ETag").orEmpty().trim('"')
        override fun close() {
            runCatching { conn.inputStream.close() }
            conn.disconnect()
        }
    }

    private fun open(
        method: String,
        key: String,
        query: List<Pair<String, String>>,
        payloadHash: String,
        length: Long = -1,
        write: ((java.io.OutputStream) -> Unit)? = null,
    ): Response {
        val path = if (key.isEmpty()) "/${uriEncode(bucket, false)}" else "/${uriEncode(bucket, false)}/${uriEncode(key, false)}"
        val date = amzDate(System.currentTimeMillis())
        val headers = listOf("host" to host, "x-amz-content-sha256" to payloadHash, "x-amz-date" to date)
        val auth = authorization(cfg.accessKey, cfg.secretKey, region, method, path, query, headers, payloadHash, date)
        val qs = canonicalQuery(query)
        // No certificate pinning: the server is whichever one the user sets up, so there's no
        // certificate to pin. HTTPS endpoints get the system's normal certificate checks.
        val conn = URL(if (qs.isEmpty()) "$base$path" else "$base$path?$qs").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 120_000
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        for ((k, v) in headers) if (k != "host") conn.setRequestProperty(k, v)
        conn.setRequestProperty("Authorization", auth)
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (length >= 0 && (method == "PUT" || method == "POST")) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(length)
            conn.outputStream.use { out -> write?.invoke(out) }
        }
        val status = try {
            conn.responseCode
        } catch (e: IOException) {
            conn.disconnect()
            throw IOException("Couldn't reach $base: ${e.message}", e)
        }
        if (status !in 200..299) {
            val text = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            conn.disconnect()
            throw S3Exception(status, errorText(status, text))
        }
        return Response(conn)
    }

    companion object {
        const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private const val UNSIGNED = "UNSIGNED-PAYLOAD"

        fun errorText(status: Int, xml: String): String {
            fun tag(name: String) = Regex("<$name>([^<]*)</$name>").find(xml)?.groupValues?.get(1)
            val code = tag("Code")
            val hint = when {
                status == 403 && code == "SignatureDoesNotMatch" -> " (check the secret key, and the region)"
                status == 403 && code == "InvalidAccessKeyId" -> " (check the access key)"
                status == 403 -> " (check the keys, and that they may use this bucket)"
                code == "NoSuchBucket" -> " (check the bucket name)"
                else -> ""
            }
            val msg = listOfNotNull(code, tag("Message")).joinToString(": ")
            return "$status $msg$hint".trim()
        }

        /**
         * Adds a ListObjectsV2 page to [out]; returns the continuation token if there's more.
         * A pull parser with DOCTYPE processing off (XmlPullParser's default, checked here; some
         * parsers reject setting it), so a listing can't declare entities or make it fetch anything.
         */
        fun parseListing(input: InputStream, out: MutableList<S3Object>): String? {
            val p = XmlPullParserFactory.newInstance().newPullParser()
            check(!p.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) { "XML parser processes DOCTYPEs" }
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, null)
            var truncated = false
            var token = ""
            var entry: MutableMap<String, String>? = null // the <Contents> being read
            while (true) {
                when (p.next()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.END_TAG -> if (p.depth == 2 && p.name == "Contents") {
                        val e = entry ?: continue
                        out += S3Object(e["Key"].orEmpty(), e["Size"]?.toLongOrNull() ?: 0, e["ETag"].orEmpty().trim('"'))
                        entry = null
                    }
                    XmlPullParser.START_TAG -> when {
                        p.depth == 2 && p.name == "Contents" -> entry = mutableMapOf()
                        p.depth == 2 && p.name == "IsTruncated" -> truncated = p.nextText().trim() == "true"
                        p.depth == 2 && p.name == "NextContinuationToken" -> token = p.nextText().trim()
                        p.depth == 3 && entry != null -> entry[p.name] = p.nextText()
                    }
                }
            }
            return if (truncated && token.isNotEmpty()) token else null
        }

        /** The Authorization header. [headers] must include host, x-amz-date and x-amz-content-sha256. */
        fun authorization(
            accessKey: String,
            secretKey: String,
            region: String,
            method: String,
            path: String,
            query: List<Pair<String, String>>,
            headers: List<Pair<String, String>>,
            payloadHash: String,
            amzDate: String,
        ): String {
            val hs = headers.map { it.first.lowercase(Locale.ROOT) to it.second.trim() }.sortedBy { it.first }
            val canonicalHeaders = hs.joinToString("") { "${it.first}:${it.second}\n" }
            val signed = hs.joinToString(";") { it.first }
            val canonical = "$method\n$path\n${canonicalQuery(query)}\n$canonicalHeaders\n$signed\n$payloadHash"
            val day = amzDate.substring(0, 8)
            val scope = "$day/$region/s3/aws4_request"
            val toSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(sha256(canonical.toByteArray()))}"
            var key = hmac("AWS4$secretKey".toByteArray(), day)
            for (part in listOf(region, "s3", "aws4_request")) key = hmac(key, part)
            val signature = hex(hmac(key, toSign))
            return "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signed, Signature=$signature"
        }

        fun canonicalQuery(query: List<Pair<String, String>>): String =
            query.map { uriEncode(it.first, true) to uriEncode(it.second, true) }
                .sortedWith(compareBy({ it.first }, { it.second }))
                .joinToString("&") { "${it.first}=${it.second}" }

        /** Percent-encodes everything but unreserved characters (and '/', unless [slash]). */
        fun uriEncode(s: String, slash: Boolean): String {
            val sb = StringBuilder()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                val ch = c.toChar()
                when {
                    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~' -> sb.append(ch)
                    ch == '/' && !slash -> sb.append('/')
                    else -> sb.append('%').append(String.format(Locale.ROOT, "%02X", c))
                }
            }
            return sb.toString()
        }

        fun amzDate(millis: Long): String =
            SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))

        private fun hmac(key: ByteArray, data: String): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())

        private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        fun hex(b: ByteArray): String = b.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xff) }
    }
}
