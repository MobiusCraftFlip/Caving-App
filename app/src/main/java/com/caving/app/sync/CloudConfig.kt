package com.caving.app.sync

import java.io.File

/**
 * Where the shared library is: an S3 bucket. Stored in the app's private `files/cloud.json`, in the
 * same format the desktop manager saves and sends over USB ("Send to phone").
 */
data class CloudConfig(
    val endpoint: String = "",
    val region: String = "",
    val bucket: String = "",
    /** Folder in the bucket that holds the library ("" = the whole bucket). */
    val prefix: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
) {
    val isComplete: Boolean
        get() = endpoint.isNotBlank() && bucket.isNotBlank() && accessKey.isNotEmpty() && secretKey.isNotEmpty()

    /** The prefix as used in keys: "" or "folder/". */
    val keyPrefix: String
        get() = prefix.trim().trim('/').let { if (it.isEmpty()) "" else "$it/" }

    /** Identifies the library: a different one means starting syncing afresh. */
    val identity: String
        get() = "${endpoint.trim().trimEnd('/')}|${bucket.trim()}|$keyPrefix"

    val isPlainHttp: Boolean get() = endpoint.trim().startsWith("http://")

    fun toJson(): String = MiniJson.write(
        linkedMapOf(
            "endpoint" to endpoint, "region" to region, "bucket" to bucket, "prefix" to prefix,
            "access_key" to accessKey, "secret_key" to secretKey,
        )
    )

    companion object {
        fun fromJson(text: String): CloudConfig {
            val m = MiniJson.parseObject(text)
            return CloudConfig(
                endpoint = m["endpoint"].orEmpty(),
                region = m["region"].orEmpty(),
                bucket = m["bucket"].orEmpty(),
                prefix = m["prefix"].orEmpty(),
                accessKey = m["access_key"].orEmpty(),
                secretKey = m["secret_key"].orEmpty(),
            )
        }

        fun load(file: File): CloudConfig =
            runCatching { if (file.isFile) fromJson(file.readText()) else CloudConfig() }.getOrDefault(CloudConfig())

        fun save(file: File, cfg: CloudConfig) {
            val tmp = File(file.parentFile, ".${file.name}.tmp")
            tmp.writeText(cfg.toJson())
            if (!tmp.renameTo(file)) {
                file.writeText(cfg.toJson())
                tmp.delete()
            }
        }
    }
}

/** Just enough JSON for a flat object of strings (other values are skipped). */
internal object MiniJson {
    fun parseObject(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun string(): String {
            require(text[i] == '"') { "Expected a string at $i" }
            i++
            val sb = StringBuilder()
            while (true) {
                require(i < text.length) { "Unterminated string" }
                val c = text[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val e = text[i++]
                        when (e) {
                            'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                            'u' -> { sb.append(text.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
        fun skipValue() {
            ws()
            when (text[i]) {
                '"' -> string()
                '{', '[' -> {
                    var depth = 0
                    do {
                        when (text[i]) {
                            '"' -> { string(); continue }
                            '{', '[' -> depth++
                            '}', ']' -> depth--
                        }
                        i++
                    } while (depth > 0)
                }
                else -> while (i < text.length && text[i] != ',' && text[i] != '}') i++
            }
        }
        ws()
        require(i < text.length && text[i] == '{') { "Expected an object" }
        i++
        while (true) {
            ws()
            if (text[i] == '}') return out
            val k = string()
            ws()
            require(text[i] == ':') { "Expected ':' at $i" }
            i++
            ws()
            if (text[i] == '"') out[k] = string() else skipValue()
            ws()
            when (text[i]) {
                ',' -> i++
                '}' -> return out
                else -> throw IllegalArgumentException("Expected ',' or '}' at $i")
            }
        }
    }

    fun write(m: Map<String, String>): String =
        m.entries.joinToString(",\n", "{\n", "\n}\n") { "  ${quote(it.key)}: ${quote(it.value)}" }

    private fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c < ' ' -> sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }
}
