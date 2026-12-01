package code.name.monkey.retromusic.helper

object AlbumManifestCodec {

    const val MIN_REPEAT = 0
    const val MAX_REPEAT = 99

    sealed class ManifestNode {
        data class Track(val token: String, val repeatCount: Int) : ManifestNode()
        data class Group(
            val name: String,
            val repeatCount: Int,
            val tracks: List<Track>,
        ) : ManifestNode()
    }

    sealed class ParseResult {
        data class Success(val nodes: List<ManifestNode>) : ParseResult()
        data class SyntaxError(val lineNumber: Int, val message: String) : ParseResult()
    }

    fun parse(text: String, knownTokens: Set<String> = emptySet()): ParseResult {
        val normalizedKnown = knownTokens.map { it.lowercase() }.toSet()
        val nodes = mutableListOf<ManifestNode>()
        var activeGroupName: String? = null
        var activeGroupStartLine = 0
        var activeGroupTracks = mutableListOf<ManifestNode.Track>()
        var autoGroupCounter = 1

        val lines = text.lines()
        for ((index, rawLine) in lines.withIndex()) {
            val lineNumber = index + 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            if (line.startsWith("[")) {
                if (activeGroupName != null) {
                    return ParseResult.SyntaxError(
                        lineNumber,
                        "Nested '[' is not allowed inside a group (line $lineNumber)"
                    )
                }
                val rawGroupName = line.substring(1).trim()
                activeGroupName = if (rawGroupName.isEmpty()) {
                    "Group ${autoGroupCounter++}"
                } else {
                    rawGroupName
                }
                activeGroupStartLine = lineNumber
                activeGroupTracks = mutableListOf()
                continue
            }

            if (line == "]" || line.startsWith("],") || line.startsWith("]")) {
                if (activeGroupName == null) {
                    return ParseResult.SyntaxError(
                        lineNumber,
                        "Unexpected ']' without matching '[' (line $lineNumber)"
                    )
                }
                val repeat = if (line == "]") {
                    1
                } else if (line.startsWith("],")) {
                    val countPart = line.substring(2).trim()
                    val parsed = countPart.toIntOrNull()
                        ?: return ParseResult.SyntaxError(
                            lineNumber,
                            "Invalid group repeat count '$countPart' (line $lineNumber)"
                        )
                    if (parsed < MIN_REPEAT) {
                        return ParseResult.SyntaxError(
                            lineNumber,
                            "Negative group repeat count '$countPart' (line $lineNumber)"
                        )
                    }
                    parsed.coerceIn(MIN_REPEAT, MAX_REPEAT)
                } else {
                    return ParseResult.SyntaxError(
                        lineNumber,
                        "Expected ']' or '],<count>' to close group (line $lineNumber)"
                    )
                }

                nodes.add(
                    ManifestNode.Group(
                        name = activeGroupName,
                        repeatCount = repeat,
                        tracks = activeGroupTracks.toList()
                    )
                )
                activeGroupName = null
                activeGroupTracks = mutableListOf()
                continue
            }

            val parsedTrack = parseTrackLine(line, lineNumber, normalizedKnown)
            when (parsedTrack) {
                is TrackLineResult.Error -> return parsedTrack.error
                is TrackLineResult.Ok -> {
                    if (activeGroupName != null) {
                        activeGroupTracks.add(parsedTrack.track)
                    } else {
                        nodes.add(parsedTrack.track)
                    }
                }
            }
        }

        if (activeGroupName != null) {
            return ParseResult.SyntaxError(
                activeGroupStartLine,
                "Unclosed '[' group starting on line $activeGroupStartLine"
            )
        }

        return ParseResult.Success(nodes)
    }

    private sealed class TrackLineResult {
        data class Ok(val track: ManifestNode.Track) : TrackLineResult()
        data class Error(val error: ParseResult.SyntaxError) : TrackLineResult()
    }

    private fun parseTrackLine(
        line: String,
        lineNumber: Int,
        normalizedKnown: Set<String>,
    ): TrackLineResult {
        val lastComma = line.lastIndexOf(',')
        if (lastComma < 0) {
            return TrackLineResult.Ok(ManifestNode.Track(normalizeToken(line), 1))
        }

        val left = line.substring(0, lastComma).trim()
        val right = line.substring(lastComma + 1).trim()
        if (left.isEmpty()) {
            return TrackLineResult.Error(
                ParseResult.SyntaxError(lineNumber, "Missing song name on line $lineNumber")
            )
        }

        val parsedRepeat = right.toIntOrNull()
        if (parsedRepeat != null) {
            if (parsedRepeat < MIN_REPEAT) {
                return TrackLineResult.Error(
                    ParseResult.SyntaxError(
                        lineNumber,
                        "Negative repeat count '$right' on line $lineNumber"
                    )
                )
            }
            return TrackLineResult.Ok(
                ManifestNode.Track(
                    token = normalizeToken(left),
                    repeatCount = parsedRepeat.coerceIn(MIN_REPEAT, MAX_REPEAT)
                )
            )
        }

        // Handle commas inside song titles when ",N" was omitted (e.g. "Hello, World")
        val normalizedFull = normalizeToken(line).lowercase()
        if (normalizedFull in normalizedKnown || right.contains(' ')) {
            return TrackLineResult.Ok(ManifestNode.Track(normalizeToken(line), 1))
        }

        return TrackLineResult.Error(
            ParseResult.SyntaxError(
                lineNumber,
                "Invalid repeat count '$right' on line $lineNumber"
            )
        )
    }

    fun serialize(
        nodes: List<ManifestNode>,
        collidingStemsLower: Set<String> = emptySet(),
    ): String {
        val sb = StringBuilder()
        nodes.forEachIndexed { idx, node ->
            when (node) {
                is ManifestNode.Track -> {
                    sb.append(formatToken(node.token, collidingStemsLower))
                        .append(',')
                        .append(node.repeatCount.coerceIn(MIN_REPEAT, MAX_REPEAT))
                    if (idx < nodes.lastIndex) sb.append('\n')
                }
                is ManifestNode.Group -> {
                    sb.append('[')
                    val trimmedName = node.name.trim()
                    if (trimmedName.isNotEmpty()) {
                        sb.append(trimmedName)
                    }
                    sb.append('\n')
                    for (track in node.tracks) {
                        sb.append(formatToken(track.token, collidingStemsLower))
                            .append(',')
                            .append(track.repeatCount.coerceIn(MIN_REPEAT, MAX_REPEAT))
                            .append('\n')
                    }
                    sb.append("],")
                        .append(node.repeatCount.coerceIn(MIN_REPEAT, MAX_REPEAT))
                    if (idx < nodes.lastIndex) sb.append('\n')
                }
            }
        }
        return sb.toString()
    }

    fun normalizeToken(raw: String): String {
        return raw.replace('\\', '/')
            .trim()
            .removePrefix("./")
            .removePrefix("/")
    }

    fun stripAudioExtension(relativePath: String): String {
        val normalized = normalizeToken(relativePath)
        val slashIdx = normalized.lastIndexOf('/')
        val dir = if (slashIdx >= 0) normalized.substring(0, slashIdx + 1) else ""
        val fileName = if (slashIdx >= 0) normalized.substring(slashIdx + 1) else normalized
        val dotIdx = fileName.lastIndexOf('.')
        return if (dotIdx > 0) dir + fileName.substring(0, dotIdx) else normalized
    }

    private fun formatToken(token: String, collidingStemsLower: Set<String>): String {
        val normalized = normalizeToken(token)
        val stem = stripAudioExtension(normalized)
        return if (stem.lowercase() in collidingStemsLower) normalized else stem
    }
}
