package tachiyomi.domain.release.interactor

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService
import java.time.Instant
import java.time.temporal.ChronoUnit

class GetApplicationRelease(
    private val service: ReleaseService,
    private val preferenceStore: PreferenceStore,
) {

    private val lastChecked: Preference<Long> by lazy {
        preferenceStore.getLong(Preference.appStateKey("last_app_check"), 0)
    }

    suspend fun await(arguments: Arguments): Result {
        val now = Instant.now()

        // Limit automatic background checks to once every 6 hours to respect GitHub API rate limits
        val nextCheckTime = Instant.ofEpochMilli(lastChecked.get()).plus(CHECK_INTERVAL_HOURS, ChronoUnit.HOURS)
        if (!arguments.forceCheck && now.isBefore(nextCheckTime)) {
            return Result.NoNewUpdate
        }

        val release = service.latest(arguments) ?: return Result.NoNewUpdate

        lastChecked.set(now.toEpochMilli())

        // Check if latest version is strictly newer than current version
        val isNewVersion = isNewVersion(
            arguments.isPreview,
            arguments.commitCount,
            arguments.versionName,
            release.version,
        )
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    private fun isNewVersion(
        isPreview: Boolean,
        commitCount: Int,
        versionName: String,
        versionTag: String,
    ): Boolean {
        return if (isPreview) {
            val newVersion = versionTag.replace("[^\\d]".toRegex(), "").toIntOrNull() ?: return false
            newVersion > commitCount
        } else {
            compareVersions(versionTag, versionName) > 0
        }
    }

    data class Arguments(
        val isFoss: Boolean,
        val isPreview: Boolean,
        val commitCount: Int,
        val versionName: String,
        val repository: String,
        val forceCheck: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }

    companion object {
        const val CHECK_INTERVAL_HOURS = 6L

        private val SEMVER_REGEX = Regex(
            "^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?(?:\\+.*)?$",
        )

        fun isPrereleaseVersion(version: String): Boolean {
            return parseSemVer(version)?.prerelease != null
        }

        /**
         * Compares two SemVer-style version strings (with optional `v` prefix and prerelease tag).
         * Returns `> 0` when [candidate] is newer than [current], `0` if equal, `< 0` if older.
         */
        fun compareVersions(candidate: String, current: String): Int {
            val a = parseSemVer(candidate)
            val b = parseSemVer(current)
            if (a != null && b != null) {
                if (a.major != b.major) return a.major.compareTo(b.major)
                if (a.minor != b.minor) return a.minor.compareTo(b.minor)
                if (a.patch != b.patch) return a.patch.compareTo(b.patch)
                return comparePrerelease(a.prerelease, b.prerelease)
            }
            // Fallback for non-standard tags
            return candidate.trimStart('v', 'V').compareTo(current.trimStart('v', 'V'))
        }

        private fun comparePrerelease(a: String?, b: String?): Int {
            if (a == b) return 0
            // Stable release (no prerelease label) is always newer than a prerelease of the same core version.
            if (a == null) return 1
            if (b == null) return -1

            val partsA = a.split('.')
            val partsB = b.split('.')
            val maxLen = maxOf(partsA.size, partsB.size)
            for (i in 0 until maxLen) {
                val pa = partsA.getOrNull(i) ?: return -1
                val pb = partsB.getOrNull(i) ?: return 1
                val na = pa.toIntOrNull()
                val nb = pb.toIntOrNull()
                val cmp = when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1 // numeric identifiers have lower precedence than non-numeric
                    nb != null -> 1
                    else -> pa.compareTo(pb)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }

        private fun parseSemVer(raw: String): ParsedSemVer? {
            val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val prerelease = match.groupValues[4].takeIf { it.isNotEmpty() }
            return ParsedSemVer(major, minor, patch, prerelease)
        }

        private data class ParsedSemVer(
            val major: Int,
            val minor: Int,
            val patch: Int,
            val prerelease: String?,
        )
    }
}
