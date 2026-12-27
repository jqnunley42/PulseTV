package com.pulsetv.core.adb

/** Default TCP port for ADB over Wi-Fi / TCP. */
const val DEFAULT_ADB_PORT: Int = 5555

/** Maximum permitted Android application package name length. */
const val MAX_PACKAGE_NAME_LENGTH: Int = 255

/** Minimum permitted Android keycode value. */
const val MIN_KEYCODE: Int = 0

/** Maximum permitted Android keycode value. */
const val MAX_KEYCODE: Int = 999

/** Strict allowlist regex for multi-segment Android package names. */
val PACKAGE_NAME_REGEX: Regex = Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$")

private const val PACKAGE_LINE_PREFIX = "package:"
private val CURRENT_FOCUS_REGEX = Regex("""mCurrentFocus=Window\{[^}\r\n]*\s([^\s/}]+)/[^\s}\r\n]+""")
private val FOCUSED_APP_REGEX = Regex("""mFocusedApp=[^\r\n]*\s([^\s/}]+)/[^\s}\r\n]+""")

/**
 * Validates that [packageName] is a safe, well-formed Android package name matching [PACKAGE_NAME_REGEX]
 * and not exceeding [MAX_PACKAGE_NAME_LENGTH] characters.
 *
 * @throws IllegalArgumentException if [packageName] is empty, too long, or contains disallowed characters.
 */
fun requireValidPackageName(packageName: String): String {
    require(packageName.isNotEmpty()) { "Package name must not be empty" }
    require(packageName.length <= MAX_PACKAGE_NAME_LENGTH) {
        "Package name length exceeds $MAX_PACKAGE_NAME_LENGTH characters"
    }
    require(PACKAGE_NAME_REGEX.matches(packageName)) {
        "Package name does not match strict allowlist pattern"
    }
    return packageName
}

/**
 * Validates that [keyCode] is within the inclusive range [MIN_KEYCODE]..[MAX_KEYCODE].
 *
 * @throws IllegalArgumentException if [keyCode] is outside the allowed range.
 */
fun requireValidKeyCode(keyCode: Int): Int {
    require(keyCode in MIN_KEYCODE..MAX_KEYCODE) {
        "Keycode $keyCode must be within $MIN_KEYCODE..$MAX_KEYCODE"
    }
    return keyCode
}

/**
 * Parses output from `pm list packages -3`, keeping only lines beginning with `package:` whose trimmed value
 * passes strict package-name validation. Returns a deduplicated, lexicographically sorted list.
 */
fun parsePmListPackages(output: String): List<String> =
    output
        .lineSequence()
        .map { line -> line.trim() }
        .filter { line -> line.startsWith(PACKAGE_LINE_PREFIX) }
        .map { line -> line.removePrefix(PACKAGE_LINE_PREFIX).trim() }
        .filter(::isValidPackageName)
        .distinct()
        .sorted()
        .toList()

/**
 * Extracts and validates the foreground Android package name from `dumpsys window` output.
 * Prefers `mCurrentFocus=` lines and falls back to `mFocusedApp=` lines when focus is null or non-app.
 */
fun parseForegroundPackage(dumpsysOutput: String): String? {
    val focused = findFirstValidPackage(dumpsysOutput, CURRENT_FOCUS_REGEX)
    if (focused != null) {
        return focused
    }
    return findFirstValidPackage(dumpsysOutput, FOCUSED_APP_REGEX)
}

private fun findFirstValidPackage(
    output: String,
    pattern: Regex
): String? {
    for (line in output.lineSequence()) {
        val candidate = pattern.find(line)?.groupValues?.getOrNull(1)
        if (candidate != null && isValidPackageName(candidate)) {
            return candidate
        }
    }
    return null
}

private fun isValidPackageName(candidate: String): Boolean =
    candidate.length in 1..MAX_PACKAGE_NAME_LENGTH && PACKAGE_NAME_REGEX.matches(candidate)
