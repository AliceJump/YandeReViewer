package com.alicejump.yandeviewer.utils

object VersionUtils {

    fun parseNumericSegments(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (cleaned.isEmpty()) return listOf(0)
        return cleaned.split('.').map { it.trim().toIntOrNull() ?: 0 }
    }

    /**
     * Returns true strictly when [candidate] is semantically newer than [current],
     * e.g. "1.0.100" > "1.0.57" == true, "1.0.57" > "1.0.100" == false.
     */
    fun isNewerVersion(candidate: String, current: String): Boolean {
        val vCandidate = parseNumericSegments(candidate)
        val vCurrent = parseNumericSegments(current)
        val maxLen = maxOf(vCandidate.size, vCurrent.size)
        for (i in 0 until maxLen) {
            val a = vCandidate.getOrElse(i) { 0 }
            val b = vCurrent.getOrElse(i) { 0 }
            if (a > b) return true
            if (a < b) return false
        }
        return false
    }
}
