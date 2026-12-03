package dev.renakoni.voicebox.core

import android.os.SystemClock
import android.util.Log
import org.json.JSONObject

internal class BridgeReleases(private val packages: List<BridgePackage>,
    private val listPublished: () -> List<JSONObject> = GitHubReleases::published,
    private val readCatalog: (String) -> String = GitHubReleases::indexText,
    private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var lastCheck: Long? = null
    private val catalogs = mutableMapOf<Long, BridgePackageSpec>()

    @Synchronized fun refresh(): Boolean {
        val now = clock()
        if (lastCheck?.let { now - it < 5 * 60_000 } == true) return false
        val releases = try {
            listPublished()
        } catch (error: Exception) {
            Log.w("BridgeReleases", "Could not read published releases", error)
            return false
        }
        lastCheck = now
        val sizes = buildMap {
            for (release in releases) {
                val tag = release.optString("tag_name")
                if ("-runtime-v" !in tag) continue
                val assets = release.optJSONArray("assets") ?: continue
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".zip")) put("$tag/$name", asset.optLong("size"))
                }
            }
        }
        val inventoryChanged = packages.any { it.publishedArchiveBytes != sizes }
        for (archive in packages) {
            archive.publishedArchiveBytes = sizes
            archive.spec = latestCompatibleBridge(archive.bundled, releases, archive::accepts) { assetId, url ->
                // Replacing a GitHub release asset assigns it a new ID.
                catalogs.getOrPut(assetId) { BridgePackageSpec(JSONObject(readCatalog(url))) }
            } ?: archive.bundled
        }
        return inventoryChanged
    }
}

internal fun latestCompatibleBridge(base: BridgePackageSpec, releases: List<JSONObject>,
    accepts: (BridgePackageSpec) -> Boolean, readCatalog: (Long, String) -> BridgePackageSpec): BridgePackageSpec? {
    val prefix = "${base.id}-runtime-v"
    val candidates = releases.mapNotNull { release ->
        val tag = release.optString("tag_name")
        val version = tag.removePrefix(prefix).toIntOrNull() ?: return@mapNotNull null
        if (tag == "$prefix$version" && version > base.version) version to release else null
    }.sortedByDescending { it.first }

    for ((version, release) in candidates) {
        val items = release.optJSONArray("assets") ?: continue
        val assets = (0 until items.length()).mapNotNull(items::optJSONObject).associateBy { it.optString("name") }
        val catalog = assets["${base.id}-runtime.json"] ?: assets["${base.id}.json"] ?: continue
        val directory = "${GitHubReleases.releasesUrl}/download/$prefix$version"
        val catalogName = catalog.getString("name")
        val mirror = "${DownloadSources.cnbReleases}/download/$prefix$version/$catalogName"
        val url = if (catalog.optString("browser_download_url") == mirror) mirror else "$directory/$catalogName"
        val assetId = catalog.optString("id").toLongOrNull() ?: continue
        val spec = DownloadSources.candidates(listOf(url)).firstNotNullOfOrNull { source ->
            try { readCatalog(assetId, source) } catch (_: Exception) { null }
        } ?: continue
        if (spec.version != version || !accepts(spec)) continue
        if (spec.parts.all { part ->
            val name = part.url.substringAfterLast('/')
            DownloadSources.githubUrl(part.url) == "$directory/$name" && BridgePackageSpec.safeSegment(name) &&
                assets[name]?.optLong("size") == part.bytes
        }) return spec
    }
    return null
}
