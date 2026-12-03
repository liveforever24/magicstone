package com.ylowstone.magicstone.core.engine

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class XtreamCandidate(
    val id: String,
    val url: String,
    val username: String,
    val password: String,
    val suggestedSlotName: String
)

object XtreamInputParser {

    private val URL_EXTRACT_REGEX = Regex("https?://[^\\s\"'<>|]+", RegexOption.IGNORE_CASE)
    private val BASE_HOST_REGEX = Regex("^(https?://[^/?#]+)", RegexOption.IGNORE_CASE)
    private val USER_PARAM_REGEX = Regex("[?&]username=([^&\\s#]+)", RegexOption.IGNORE_CASE)
    private val PASS_PARAM_REGEX = Regex("[?&]password=([^&\\s#]+)", RegexOption.IGNORE_CASE)
    private val STREAM_PATH_REGEX = Regex(
        "^(https?://[^/?#]+)/(?:(?:live|movie|series)/)?([^/\\s]+)/([^/\\s]+)/\\d+",
        RegexOption.IGNORE_CASE
    )
    private val SPACE_TRIPLE_REGEX = Regex("^(https?://[^\\s]+)\\s+([^\\s]+)\\s+([^\\s]+)$", RegexOption.IGNORE_CASE)
    private val HOST_LABEL_REGEX = Regex("^(?:host|server|url|portal)\\s*[:=]\\s*(https?://[^\\s]+)", RegexOption.IGNORE_CASE)
    private val USER_LABEL_REGEX = Regex("^(?:user|username|usr)\\s*[:=]\\s*([^\\s]+)", RegexOption.IGNORE_CASE)
    private val PASS_LABEL_REGEX = Regex("^(?:pass|password|pwd)\\s*[:=]\\s*([^\\s]+)", RegexOption.IGNORE_CASE)
    private val NON_SLOT_CHARS = Regex("[^A-Z0-9_]+")

    fun parseAll(rawInput: String): List<XtreamCandidate> {
        if (rawInput.isBlank()) return emptyList()

        val results = mutableListOf<XtreamCandidate>()
        val seen = LinkedHashSet<String>()

        fun addIfValid(rawHost: String, rawUser: String, rawPass: String) {
            var host = rawHost.trim().trimEnd('/', '.', ',', ';', ')')
            if (!host.startsWith("http://", ignoreCase = true) &&
                !host.startsWith("https://", ignoreCase = true)
            ) {
                host = "http://$host"
            }
            val parsedUrl = host.toHttpUrlOrNull() ?: return
            val normalizedBase = buildString {
                append(parsedUrl.scheme.lowercase())
                append("://")
                append(parsedUrl.host.lowercase())
                val defaultPort = if (parsedUrl.scheme.equals("https", ignoreCase = true)) 443 else 80
                if (parsedUrl.port != defaultPort) {
                    append(":")
                    append(parsedUrl.port)
                }
            }

            val user = rawUser.trim().trimEnd(',', ';', ')')
            val pass = rawPass.trim().trimEnd(',', ';', ')')
            if (user.isBlank() || pass.isBlank()) return

            val dedupKey = "$normalizedBase|$user|$pass"
            if (dedupKey in seen) return
            seen.add(dedupKey)

            results.add(
                XtreamCandidate(
                    id = dedupKey,
                    url = normalizedBase,
                    username = user,
                    password = pass,
                    suggestedSlotName = buildSlotName(parsedUrl.host, user)
                )
            )
        }

        // 1. Scan semua URL (get.php, player_api.php, /live/user/pass/id)
        for (match in URL_EXTRACT_REGEX.findAll(rawInput)) {
            val full = match.value.trimEnd('.', ',', ';', ')')
            val lower = full.lowercase()
            if (lower.contains("username=") && lower.contains("password=")) {
                val base = BASE_HOST_REGEX.find(full)?.groupValues?.getOrNull(1)
                val u = USER_PARAM_REGEX.find(full)?.groupValues?.getOrNull(1)
                val p = PASS_PARAM_REGEX.find(full)?.groupValues?.getOrNull(1)
                if (base != null && u != null && p != null) {
                    addIfValid(base, u, p)
                }
                continue
            }

            val streamMatch = STREAM_PATH_REGEX.find(full)
            if (streamMatch != null) {
                addIfValid(
                    streamMatch.groupValues[1],
                    streamMatch.groupValues[2],
                    streamMatch.groupValues[3]
                )
            }
        }

        // 2. Scan baris terpisah delimiter (|, ;, spasi)
        val lines = rawInput.lines()
        for (line in lines) {
            val s = line.trim()
            if (s.isEmpty() || s.startsWith("#")) continue

            if ('|' in s) {
                val parts = s.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 3 && ('.' in parts[0] || "://" in parts[0])) {
                    addIfValid(parts[0], parts[1], parts[2])
                    continue
                }
            }

            if (';' in s) {
                val parts = s.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 3 && ('.' in parts[0] || "://" in parts[0])) {
                    addIfValid(parts[0], parts[1], parts[2])
                    continue
                }
            }

            val sp = SPACE_TRIPLE_REGEX.find(s)
            if (sp != null) {
                addIfValid(sp.groupValues[1], sp.groupValues[2], sp.groupValues[3])
            }
        }

        // 3. Scan blok berlabel multi-baris (Server/Host + Username + Password)
        var curHost = ""
        var curUser = ""
        for (line in lines) {
            val s = line.trim()
            if (s.isEmpty()) continue

            val hm = HOST_LABEL_REGEX.find(s)
            if (hm != null) {
                curHost = hm.groupValues[1]
                curUser = ""
                continue
            }
            val um = USER_LABEL_REGEX.find(s)
            if (um != null) {
                curUser = um.groupValues[1]
                continue
            }
            val pm = PASS_LABEL_REGEX.find(s)
            if (pm != null) {
                val curPass = pm.groupValues[1]
                if (curHost.isNotBlank() && curUser.isNotBlank() && curPass.isNotBlank()) {
                    addIfValid(curHost, curUser, curPass)
                    curHost = ""
                    curUser = ""
                }
            }
        }

        return results
    }

    private fun buildSlotName(host: String, user: String): String {
        val primaryLabel = host.split('.')
            .firstOrNull { it.length >= 3 && it.lowercase() !in setOf("www", "tv", "iptv", "live", "line", "cdn", "stream") }
            ?: host.substringBefore('.')
        val cleanHost = primaryLabel.uppercase().replace(NON_SLOT_CHARS, "").take(10)
        val cleanUser = user.uppercase().replace(NON_SLOT_CHARS, "").take(4)
        return buildString {
            append(cleanHost.ifBlank { "SLOT" })
            if (cleanUser.isNotBlank()) {
                append("_")
                append(cleanUser)
            }
        }
    }
}
