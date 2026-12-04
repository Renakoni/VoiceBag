package dev.renakoni.voicebox.core

import android.content.Context
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.zip.ZipFile

class BridgePackageSpec(internal val json: JSONObject) {
    val id = json.getString("id")
    val displayName = json.optString("displayName", id)
    val minAppVersionCode = json.optLong("minAppVersionCode", 1)
    val minSdk = json.optInt("minSdk")
    val version = json.optInt("version", 1)
    val revision = json.optString("revision", "v$version")
    val abi = json.getString("abi")
    val entry = json.getString("entry")
    val code = json.getString("code")
    val contract = json.getInt("contract")
    internal val probeAcceleration = json.optBoolean("probeAcceleration", true)
    internal val parts = json.getJSONArray("parts").let { items -> List(items.length()) { i ->
        val part = items.getJSONObject(i)
        BridgePart(part.getString("url"), part.getLong("bytes"))
    } }
    val files = json.getJSONObject("files").let { entries ->
        entries.keys().asSequence().associateWith { entries.getLong(it) }
    }
    val initialResourcePacks by lazy {
        json.optJSONArray("initialResourcePacks")?.let { entries ->
            List(entries.length()) { index ->
                val pack = entries.getJSONObject(index)
                val extraBytes = pack.optJSONObject("hexagonBytes")?.optLong(DeviceFacts.hexagonArch.toString()) ?: 0L
                val bytes = pack.getLong("bytes") + extraBytes
                ResourcePack(pack.getString("id"), pack.getString("titleKey"), bytes, bytes, false, emptySet())
            }
        }.orEmpty()
    }
    val downloadBytes get() = parts.sumOf { it.bytes }
    internal fun matchesHost(base: BridgePackageSpec, hostAbi: String, sdk: Int, appVersion: Long) =
        id == base.id && contract == base.contract && abi == hostAbi && minSdk <= sdk && minAppVersionCode <= appVersion

    init {
        require(json.getInt("format") == 2 && contract > 0 && version > 0 && minAppVersionCode > 0)
        require(id.matches(Regex("[a-z][a-z0-9-]{0,63}")) && safeSegment(revision))
        require(abi in setOf("arm64-v8a", "x86_64"))
        require(entry.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")))
        require(parts.size in 1..64 && parts.all {
            it.url.startsWith("https://") &&
                it.bytes in 1..2_000_000_000L
        })
        require(files.size in 2..4096 && files.all { (name, size) ->
            safePath(name) && size in 0..1_900_000_000L
        })
        require(code in files && (code.endsWith(".jar") || code.endsWith(".apk")) && "bridge.json" in files)
    }

    fun verifyManifest(manifest: JSONObject) {
        requireUi(manifest.optString("id") == id && manifest.optInt("contract") == contract &&
            (!manifest.has("version") || manifest.optString("version") == version.toString()) &&
            manifest.optString("entry") == entry && manifest.optString("abi") == abi &&
            manifest.optString("code") == code && manifest.optBoolean("probeAcceleration", true) == probeAcceleration &&
            (contract < 2 || manifest.optLong("minAppVersionCode") == minAppVersionCode)) {
            UiText("model_incomplete")
        }
    }

    internal fun verifyManifest(file: File) {
        requireUi(file.length() <= 16_384) { UiText("model_incomplete") }
        val manifest = try { JSONObject(file.readText()) } catch (_: JSONException) { null }
        requireUi(manifest != null) { UiText("model_incomplete") }
        verifyManifest(manifest)
    }

    companion object {
        internal fun safeSegment(name: String) = '/' !in name && safePath(name)
        internal fun safePath(name: String) = name.length in 1..512 && name.split('/').all {
            it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9.+_-]*"))
        }
    }
}

class BridgePackages(private val context: Context) {
    private val processAbi = DeviceFacts.read(context).abi
    private val appVersion = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    val packages = context.assets.list("bridges").orEmpty().filter { it.endsWith(".json") }.map { name ->
        val spec = context.assets.open("bridges/$name").bufferedReader().use { BridgePackageSpec(JSONObject(it.readText())) }
        require(name == "${spec.id}.json")
        BridgePackage(File(context.noBackupFilesDir, "model-runtimes/${spec.id}"), spec, processAbi, appVersion,
            modelImportDirectory(context))
    }
    fun get(id: String) = packages.single { it.spec.id == id }
    private val releases by lazy { BridgeReleases(packages) }
    fun refreshOffers() = releases.refresh()
}

data class InstalledBridge(val id: String, val entry: String, val code: String, val directory: File,
    val probeAcceleration: Boolean = true) {
    val revision: String get() = directory.parentFile!!.name
}

enum class BridgeInstallState { MISSING, UPDATE_REQUIRED, UPDATE_AVAILABLE, CURRENT, INCOMPATIBLE;
    val usable get() = this == CURRENT || this == UPDATE_AVAILABLE
}

class BridgePackage(
    private val root: File, internal val bundled: BridgePackageSpec, private val abi: String, private val appVersion: Long,
    private val imports: File? = null,
) {
    @Volatile var spec = bundled
        internal set
    @Volatile internal var publishedArchiveBytes: Map<String, Long> = emptyMap()
    val compatiblePlatform get() = spec.abi == abi && android.os.Build.VERSION.SDK_INT >= spec.minSdk
    val supported get() = compatiblePlatform
    val installable get() = accepts(spec)

    internal fun accepts(candidate: BridgePackageSpec) =
        candidate.matchesHost(bundled, abi, android.os.Build.VERSION.SDK_INT, appVersion)
    private val lockFile = File(root, ".lock")
    private val receipt = File(root, "active.json")
    private data class Slot(val directory: File, val version: Int, val minSdk: Int) {
        val revision get() = directory.parentFile!!.name
    }
    val active get() = installedSlot()?.asActive(spec)
    val installedDownloadBytes get() = installedSlot()?.catalog(spec)?.downloadBytes

    private fun Slot.catalog(target: BridgePackageSpec) = when (revision) {
        target.revision -> target
        bundled.revision -> bundled
        else -> null
    }

    private fun Slot.asActive(target: BridgePackageSpec): InstalledBridge? {
        val known = catalog(target)
        return runCatching {
            val meta = known?.json ?: JSONObject(File(directory, "bridge.json").readText())
            val code = meta.getString("code")
            if (meta.getString("id") != bundled.id || meta.getInt("contract") != bundled.contract ||
                meta.getString("abi") != abi || meta.optLong("minAppVersionCode", 1) > appVersion ||
                android.os.Build.VERSION.SDK_INT < (known?.minSdk ?: minSdk) ||
                !BridgePackageSpec.safePath(code) || !File(directory, code).isFile) return null
            InstalledBridge(bundled.id, meta.getString("entry"), code, directory, meta.optBoolean("probeAcceleration", true))
        }.getOrNull()
    }
    private fun Slot.state(target: BridgePackageSpec): BridgeInstallState {
        val usable = asActive(target) != null
        if (usable && (revision == target.revision || version >= target.version)) return BridgeInstallState.CURRENT
        return when {
            !accepts(target) -> if (usable) BridgeInstallState.CURRENT else BridgeInstallState.INCOMPATIBLE
            usable -> BridgeInstallState.UPDATE_AVAILABLE
            else -> BridgeInstallState.UPDATE_REQUIRED
        }
    }
    fun installStateFor(offer: BridgePackageSpec) = installedSlot()?.state(offer) ?: BridgeInstallState.MISSING
    val installState get() = installStateFor(spec)
    val installed get() = installState.usable

    private fun installedSlot(): Slot? {
        if (!receipt.isFile) return null
        return runCatching {
            val json = JSONObject(receipt.readText())
            val revision = json.getString("revision")
            require(BridgePackageSpec.safeSegment(revision))
            val slot = json.getString("directory")
            require(BridgePackageSpec.safeSegment(slot))
            val directory = File(File(root, revision), slot)
            if (!directory.isDirectory) return null
            Slot(directory, json.optInt("version"), json.optInt("minSdk", bundled.minSdk))
        }.getOrNull()
    }

    fun install(checkCancelled: () -> Unit, progress: (Int) -> Unit): Boolean {
        checkCancelled()
        return withInstallLock {
            checkCancelled()
            val spec = this.spec
            val previous = installedSlot()
            when (previous?.state(spec)) {
                BridgeInstallState.CURRENT -> return@withInstallLock false
                BridgeInstallState.INCOMPATIBLE -> error("Bridge package is incompatible with this app")
                null -> require(accepts(spec)) { "Bridge package is incompatible with this app" }
                else -> Unit
            }
            clearInstallations(previous?.directory)
            val revisions = File(root, spec.revision)
            val id = UUID.randomUUID().toString()
            val staging = File(root, ".stage-$id").also { check(it.mkdir()) }
            val archive = File(root, ".download")
            try {
                val seen = mutableSetOf<String>()
                var received = 0L
                spec.parts.forEachIndexed { index, part ->
                    val remainingBytes = spec.files.entries.sumOf { if (it.key in seen) 0L else it.value }
                    val local = importPaths(spec, part).firstOrNull { it.isFile && it.length() == part.bytes }
                    useArchive(part, local, archive, remainingBytes, checkCancelled, { percent ->
                        progress(((received + part.bytes * percent / 100) * 99 / spec.downloadBytes).toInt())
                    }) { source ->
                        extractArchive(spec.files, source, staging, seen, index == spec.parts.lastIndex, checkCancelled) { names ->
                            if ("bridge.json" in names) spec.verifyManifest(File(staging, "bridge.json"))
                        }
                    }
                    received += part.bytes
                    Files.deleteIfExists(archive.toPath())
                }
                check(File(staging, spec.code).setReadOnly()) { "Cannot protect bridge DEX" }
                revisions.mkdirs()
                checkCancelled()
                val active = File(revisions, id)
                Files.move(staging.toPath(), active.toPath(), StandardCopyOption.ATOMIC_MOVE)
                activate(active, spec)
                clearInstallations(active)
            } finally {
                Files.deleteIfExists(archive.toPath())
                if (staging.exists()) deleteFileTree(staging)
            }
            progress(100)
            true
        }
    }

    data class OfflineVersion(val number: Int?, val replacement: File?)

    fun offlineArchives(candidates: Map<File, Long>): Map<OfflineVersion, List<File>> {
        val root = imports?.canonicalFile ?: return emptyMap()
        val target = spec
        val published = publishedArchiveBytes
        val offers = listOf(target, bundled).distinctBy { it.version }
        val catalogued = mutableMapOf<File, BridgePackageSpec>()
        for (offer in offers) {
            for (part in offer.parts) for (file in importPaths(offer, part)) {
                if (candidates[file] == part.bytes) catalogued.putIfAbsent(file, offer)
            }
        }
        val id = Regex.escape(target.id)
        val abi = Regex.escape(target.abi)
        val layout = Regex("""(?:$id-runtime-v([1-9][0-9]*)/)?$id(?:-backend-v([1-9][0-9]*))?-$abi\.zip""")
        val versions = mutableMapOf<File, Int?>()
        val confirmed = mutableSetOf<File>()
        var newest: File? = null
        var newestVersion = 0
        for ((file, bytes) in candidates) {
            val known = catalogued[file]
            val match = layout.matchEntire(file.relativeTo(root).invariantSeparatorsPath)
            if (known == null && match == null) continue
            val folder = match?.groupValues?.get(1).orEmpty()
            val filename = match?.groupValues?.get(2).orEmpty()
            if (folder.isNotEmpty() && filename.isNotEmpty() && folder != filename) continue
            val named = filename.ifEmpty { folder }
            val manifest = if (match != null && (known == null || known.parts.size == 1)) {
                offlineManifest(file, bytes, offers, published)
            } else null
            if (manifest == null) {
                if (known != null) versions[file] = known.version
                continue
            }
            val version = manifest.version
            if (version == null) {
                versions[file] = known?.version ?: named.toIntOrNull()
                continue
            }
            if ((named.isNotEmpty() && named != version.toString()) || (known != null && known.version != version)) continue
            versions[file] = version
            confirmed += file
            if (manifest.canReplace && version > newestVersion) {
                newest = file
                newestVersion = version
            }
        }
        return versions.entries.groupBy({ (file, version) ->
            val older = version != null && version < newestVersion && file in confirmed
            OfflineVersion(version, if (older) newest else null)
        }, { it.key })
    }

    private data class OfflineManifest(val version: Int?, val canReplace: Boolean)

    private fun offlineManifest(file: File, archiveBytes: Long, offers: List<BridgePackageSpec>,
        published: Map<String, Long>): OfflineManifest? = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("bridge.json") ?: return null
            if (entry.size !in 1..16_384) return null
            val bytes = ByteArray(entry.size.toInt())
            DataInputStream(zip.getInputStream(entry)).use { it.readFully(bytes) }
            val manifest = JSONObject(bytes.decodeToString())
            val version = manifest.optString("version").toIntOrNull()?.takeIf { it > 0 }
            val offer = offers.firstOrNull { it.version == version }
            val engine = offer ?: bundled
            if (manifest.optString("id") != engine.id || manifest.optString("abi") != engine.abi ||
                manifest.optString("entry") != engine.entry || manifest.optString("code") != engine.code ||
                (zip.getEntry(engine.code)?.size ?: 0) <= 0) return null
            if (offer != null && (offer.parts.singleOrNull()?.bytes != archiveBytes || zip.size() != offer.files.size ||
                    offer.files.any { (path, bytes) -> zip.getEntry(path)?.size != bytes })) return null
            // Historical release listings give the ZIP size even when their full catalog is unavailable.
            val releasedBytes = version?.let { published["${engine.id}-runtime-v$it/${file.name}"] }
            if (releasedBytes != null && releasedBytes != archiveBytes) return null
            val compatible = engine.abi == abi && manifest.optInt("contract") == bundled.contract &&
                manifest.optLong("minAppVersionCode", 1) <= appVersion &&
                manifest.optInt("minSdk", engine.minSdk) <= android.os.Build.VERSION.SDK_INT
            OfflineManifest(version, compatible && if (offer != null) accepts(offer) else releasedBytes != null)
        }
    } catch (_: IOException) { null } catch (_: JSONException) { null }

    private fun importPaths(spec: BridgePackageSpec, part: BridgePart): List<File> {
        val root = imports ?: return emptyList()
        val name = part.url.substringAfterLast('/')
        val versioned = File(root, "${spec.id}-runtime-v${spec.version}/$name")
        // Some releases reuse the same ZIP filename across versions.
        val flat = File(root, name).takeIf { spec.version == bundled.version || "-v${spec.version}-" in name }
        return listOfNotNull(versioned, flat)
    }

    fun uninstall() {
        withInstallLock {
            Files.deleteIfExists(receipt.toPath())
            clearInstallations()
        }
    }

    private fun clearInstallations(keep: File? = null) {
        requireNotNull(root.listFiles()).forEach { file ->
            when {
                file == lockFile || (keep != null && file == receipt) -> Unit
                file == keep?.parentFile -> file.listFiles().orEmpty().filter { it != keep }.forEach(::deleteFileTree)
                else -> deleteFileTree(file)
            }
        }
    }

    private inline fun <T> withInstallLock(action: () -> T): T = synchronized(installLock) {
        root.mkdirs()
        FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { action() }
        }
    }

    private fun activate(directory: File, spec: BridgePackageSpec) {
        val pending = File(root, ".active")
        try {
            pending.writeText(JSONObject().put("revision", spec.revision).put("directory", directory.name)
                .put("version", spec.version).put("minSdk", spec.minSdk).toString())
            Files.move(pending.toPath(), receipt.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private companion object { val installLock = Any() }
}

/** Install a catalogued resource archive independently of the replaceable bridge code. */
fun installSizedModelArchive(context: Context, url: String, bytes: Long, files: Map<String, Long>, target: File,
    checkCancelled: () -> Unit, progress: (Int) -> Unit) {
    require(files.isNotEmpty() && files.all { (path, size) -> BridgePackageSpec.safePath(path) && size >= 0 })
    val root = requireNotNull(target.parentFile)
    check(root.mkdirs() || root.isDirectory)
    val local = modelImportDirectory(context)?.resolve(url.substringAfterLast('/'))?.takeIf { it.isFile && it.length() == bytes }
    val unpackedBytes = files.values.sum()
    var downloadBytes = if (local == null) bytes else 0L
    var lastPercent = -1
    fun report(completed: Long) {
        val percent = (completed * 99 / (downloadBytes + unpackedBytes).coerceAtLeast(1)).toInt()
        if (percent != lastPercent) { lastPercent = percent; progress(percent) }
    }
    val temporary = Files.createTempDirectory(root.toPath(), ".resource-${target.name}-").toFile()
    try {
        report(0)
        val staging = File(temporary, "data").also { check(it.mkdir()) }
        useArchive(BridgePart(url, bytes), local, File(temporary, "download.zip"), unpackedBytes, checkCancelled, { percent ->
            downloadBytes = bytes
            report(bytes * percent / 100)
        }) { source ->
            var completed = downloadBytes
            extractArchive(files, source, staging, mutableSetOf(), true, checkCancelled, onWrite = { count ->
                completed += count
                report(completed)
            })
        }
        checkCancelled()
        deleteFileTree(target)
        Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        progress(100)
    } finally {
        deleteFileTree(temporary)
    }
}

private fun useArchive(part: BridgePart, local: File?, download: File, unpackedBytes: Long,
    checkCancelled: () -> Unit, progress: (Int) -> Unit, extract: (File) -> Unit) {
    checkCancelled()
    if (local != null) {
        requireUi(download.parentFile!!.usableSpace >= unpackedBytes) { UiText("download_storage_full") }
        if (downloadSourceFailure { extract(local) } == null) return
        checkCancelled()
    }
    downloadPart(part, download, checkCancelled, progress, unpackedBytes) { extract(download) }
}

private fun extractArchive(files: Map<String, Long>, archive: File, staging: File, seen: MutableSet<String>,
    lastPart: Boolean, checkCancelled: () -> Unit, onWrite: ((Int) -> Unit)? = null, validate: (Set<String>) -> Unit = {}) {
    val added = mutableSetOf<String>()
    var accepted = false
    try {
        readDownloadSource { ZipFile(archive) }.use { zip ->
            val buffer = ByteArray(128 * 1024)
            for (entry in zip.entries()) {
                checkCancelled()
                val expected = files[entry.name]
                requireUi(expected != null && entry.size == expected && entry.name !in seen && added.add(entry.name)) {
                    UiText("model_incomplete")
                }
                val target = File(staging, entry.name)
                target.parentFile!!.mkdirs()
                var copied = 0L
                readDownloadSource { zip.getInputStream(entry) }.use { input -> target.outputStream().use { output ->
                    while (true) {
                        checkCancelled()
                        val count = readDownloadSource { input.read(buffer) }
                        if (count < 0) break
                        copied += count
                        requireUi(copied <= expected) { UiText("download_size_mismatch") }
                        output.write(buffer, 0, count)
                        onWrite?.invoke(count)
                    }
                    output.fd.sync()
                } }
                requireUi(copied == expected) { UiText("download_size_mismatch") }
            }
        }
        requireUi(!lastPart || seen.size + added.size == files.size) { UiText("model_incomplete") }
        validate(added)
        seen.addAll(added)
        accepted = true
    } finally {
        // A failed source must not leave files in the next attempt or remove an earlier part.
        if (!accepted) added.forEach { Files.deleteIfExists(File(staging, it).toPath()) }
    }
}
