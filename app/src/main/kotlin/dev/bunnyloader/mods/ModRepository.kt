package dev.bunnyloader.mods

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModRepository(private val context: Context) {
    val modsDir: File = packsDir(context).also { migrateFrom(File(context.filesDir, "mods"), it) }
    private val prefs = context.getSharedPreferences("mods", Context.MODE_PRIVATE)
    private val orderPrefs = context.getSharedPreferences("mod_order", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun list(): List<ModManifest> {
        val found = modsDir.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith('.') }
        .mapNotNull { dir -> readManifest(dir)?.let { dir to it } }
        .filter { (_, m) -> m.hasValidUid }
        .mapNotNull { (dir, m) -> reclassify(dir, m).takeIf { settle(dir, it) } }
        .distinctBy { it.uid }
        val saved = savedOrder()
        val byUid = found.associateBy { it.uid }
        val enabled = enabledUids(found)
        return ModOrder.resolve(found.map { it.uid }, saved, enabled).map { byUid.getValue(it) }
    }

    fun savedOrder(): List<String> = runCatching {
        json.decodeFromString<List<String>>(orderPrefs.getString("uids", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    fun saveOrder(order: List<String>) {
        orderPrefs.edit().putString("uids", json.encodeToString(order)).apply()
    }

    fun move(uid: String, direction: Int) {
        val packages = list()
        val current = packages.map { it.uid }
        val changed = ModOrder.move(current, uid, direction, enabledUids(packages))
        if (changed != current) {
            orderPrefs.edit().putString("uids", json.encodeToString(changed)).apply()
        }
    }

    fun moveTo(uid: String, targetUid: String) {
        val packages = list()
        val current = packages.map { it.uid }
        val changed = ModOrder.moveTo(current, uid, targetUid, enabledUids(packages))
        if (changed != current) {
            orderPrefs.edit().putString("uids", json.encodeToString(changed)).apply()
        }
    }

    private fun enabledUids(packages: List<ModManifest>): Set<String> =
        packages.filter { !it.isOutdated && isEnabled(it.uid) }.map { it.uid }.toSet()

    private fun settle(dir: File, manifest: ModManifest): Boolean {
        if (dir.name == manifest.uid) return true
        val target = File(modsDir, manifest.uid)
        if (target.exists()) return false
        return dir.renameTo(target)
    }

    /**
     * Pack antigo importado como textura mas com som/música dentro (a capa
     * icon.png contava como textura) é reclassificado pelas pastas reais,
     * sem precisar reimportar. Só resource pack; mod com código não mexe.
     */
    private fun reclassify(dir: File, manifest: ModManifest): ModManifest {
        if (manifest.packType == PackType.MOD) return manifest
        val kinds = buildList {
            if (TexturePackFiles.hasSounds(dir)) add("sound")
            if (TexturePackFiles.hasImages(dir)) add("texture")
            if (TexturePackFiles.hasFonts(dir)) add("font")
        }
        if (kinds.isEmpty()) return manifest
        val type = kinds.joinToString("+")
        val category = when (kinds.first()) {
            "sound" -> "Sons"
            "texture" -> "Texturas"
            else -> "Fontes"
        }
        if (manifest.type == type && manifest.category == category) return manifest
        val fixed = manifest.copy(type = type, category = category)
        runCatching {
            val target = Catalog.MANIFESTS.map { File(dir, it) }.firstOrNull { it.isFile }
                ?: File(dir, Catalog.MANIFESTS.first())
            val part = File(dir, ".manifest.json.part")
            part.writeText(json.encodeToString(fixed))
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true); part.delete()
            }
        }
        return fixed
    }

    class StagedPackage internal constructor(
        val manifest: ModManifest,
        val installed: ModManifest?,
        internal val root: File,
        internal val temp: File,
    )

    fun import(uri: Uri): Result<ModManifest> = stage(uri).mapCatching { commit(it).getOrThrow() }

    fun import(file: File, validate: (ModManifest) -> Unit = {}): Result<ModManifest> =
        stage(file, validate).mapCatching { commit(it).getOrThrow() }

    fun stage(uri: Uri, onProgress: (Float) -> Unit = {}): Result<StagedPackage> =
        stageFrom(sizeOf(uri), onProgress = onProgress) { context.contentResolver.openInputStream(uri) }

    fun stage(file: File, validate: (ModManifest) -> Unit = {}, onProgress: (Float) -> Unit = {}): Result<StagedPackage> =
        stageFrom(file.length(), validate, onProgress) { file.inputStream() }

    private fun sizeOf(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    private fun stageFrom(
        size: Long,
        validate: (ModManifest) -> Unit = {},
        onProgress: (Float) -> Unit = {},
        open: () -> InputStream?,
    ): Result<StagedPackage> = runCatching {
        require(size <= PackageZip.MAX_COMPRESSED_BYTES) {
            "o pacote passa de ${PackageZip.MAX_COMPRESSED_BYTES / (1024 * 1024)} MB"
        }
        val temp = stagingDir().apply { deleteRecursively(); mkdirs() }
        try {
            onProgress(0f)
            val entries = open()
                ?.let { raw -> CountingInputStream(raw) { read -> if (size > 0) onProgress(UNZIP_SHARE * read / size) } }
                ?.use { PackageZip.extract(it, temp) }
                ?: error("não consegui abrir o arquivo")
            require(entries > 0) {
                "isto não é um pacote: o arquivo precisa ser um zip (.bl, .bmod ou .zip) com " +
                    "manifest.json e o mod na raiz"
            }
            onProgress(UNZIP_SHARE)

            val root = TexturePackFiles.importRoot(temp)
            TexturePackFiles.convertPcPack(root)

            val manifest = readManifest(root)
                ?: error("pacote sem ${Catalog.MANIFESTS.first()}")
            require(manifest.hasValidUid) {
                if (manifest.uid.isBlank()) {
                    "pacote sem uid. Todo mod precisa de um uid emitido pelo site " +
                        "do Bunny Loader — sem ele não dá para saber se isto é uma " +
                        "atualização do seu mod ou o mod de outra pessoa."
                } else {
                    "uid inválido: \"${manifest.uid}\". O formato é um UUID " +
                        "minúsculo, como dfac5a5e-dd9a-4e57-a306-4147d34693cd."
                }
            }
            require(manifest.id.isNotBlank()) { "manifesto sem id" }
            require(manifest.blVersion <= BL_VERSION) {
                "o pacote pede o Bunny Loader ${manifest.blVersion}; este é o $BL_VERSION"
            }
            require(!manifest.isOutdated) {
                "pacote do formato antigo (blVersion ${manifest.blVersion}). O Bunny Loader $BL_VERSION " +
                    "pede a classe Mod em <id>.cs (ou <id>.dll) e Assets/, Common/, Content/ na raiz: " +
                    "peça ao autor uma versão nova."
            }
            if (manifest.packType == PackType.TEXTURE) {
                require(TexturePackFiles.hasImages(root)) { "pacote de textura sem PNGs em Images/" }
            } else if (manifest.packType == PackType.FONT) {
                require(TexturePackFiles.hasFonts(root)) { "pacote de fonte sem .json em Fonts/" }
            } else {
                require(ModSources.ID.matches(manifest.id)) { "o id do mod deve ser um nome de classe C# (${manifest.id})" }
                require(entryOf(root) != null) { "pacote sem ${manifest.id}.cs ou ${manifest.id}.dll na raiz" }
            }

            validate(manifest)
            val installed = dirOf(manifest.uid)?.let { readManifest(it) }
            StagedPackage(manifest, installed, root, temp)
        } catch (e: Throwable) {
            temp.deleteRecursively()
            throw e
        }
    }

    fun commit(staged: StagedPackage): Result<ModManifest> = runCatching {
        try {
            val manifest = staged.manifest
            val target = File(modsDir, manifest.uid)
            val isNew = !target.exists()
            val old = File(modsDir, ".old-${manifest.uid}")
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) target.deleteRecursively()
            target.parentFile?.mkdirs()
            if (!staged.root.renameTo(target)) staged.root.copyRecursively(target, overwrite = true)
            old.deleteRecursively()
            if (isNew) saveOrder(listOf(manifest.uid) + savedOrder().filter { it != manifest.uid })
            manifest
        } finally {
            staged.temp.deleteRecursively()
        }
    }

    fun discard(staged: StagedPackage) {
        staged.temp.deleteRecursively()
    }

    private fun stagingDir(): File {
        val inside = File(modsDir, ".import")
        return if (modsDir.isDirectory && modsDir.canWrite()) inside else File(context.cacheDir, "import")
    }

    private class CountingInputStream(input: InputStream, private val onRead: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) advance(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) advance(it.toLong()) }

        private fun advance(n: Long) {
            count += n
            if (count - reported >= 64 * 1024) {
                reported = count
                onRead(count)
            }
        }
    }

    fun export(uid: String, uri: Uri): Result<Unit> = runCatching {
        val dir = requireNotNull(dirOf(uid)) { "mod $uid não encontrado" }
        require(readManifest(dir)?.uid == uid) { "manifesto inválido de $uid" }
        val base = dir.canonicalFile
        val files = dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
        require(files.isNotEmpty()) { "pasta do mod vazia" }
        files.forEach { file ->
            require(file.canonicalPath.startsWith(base.path + File.separator)) {
                "arquivo fora da pasta do mod: ${file.name}"
            }
        }
        val stream = requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) {
            "não consegui criar o arquivo"
        }
        stream.use { output ->
            ZipOutputStream(output).use { zip ->
                files.forEach { file ->
                    val name = dir.toPath().relativize(file.toPath()).toString()
                        .replace(File.separatorChar, '/')
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean(id, enabled).apply()
    }
    fun isEnabled(id: String): Boolean = prefs.getBoolean(id, defaultEnabled)

    private val defaultEnabled: Boolean
        get() = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean("enableOnInstall", true)
    fun enabledSpecs(): List<String> =
        list().filter { !it.isOutdated && isEnabled(it.uid) }.mapNotNull { m -> nativeEntry(m)?.let { "${m.uid}=$it" } }

    fun enabledSourceBuilds(): List<SourceBuild> {
        val mods = list().filter { !it.isOutdated && isEnabled(it.uid) && it.packType == PackType.MOD }
        val byUid = mods.associateBy { it.uid }
        val order = ModOrder.dependenciesFirst(
            mods.map { it.uid },
            mods.associate { it.uid to it.id },
            mods.associate { it.uid to it.dependencies },
        )
        val outputs = mutableListOf<Pair<ModManifest, String>>()
        val builds = mutableListOf<SourceBuild>()
        for (m in order.map(byUid::getValue)) {
            val dir = dirOf(m.uid) ?: continue
            val entry = entryOf(dir) ?: continue
            val source = entry.extension.equals("cs", ignoreCase = true)
            if (source) {
                val references = outputs.filter { (other, _) -> other.uid in m.dependencies || other.id in m.dependencies }
                    .map { it.second }
                builds += SourceBuild(m.id, entry.path, references)
            }
            outputs += m to if (source) File(dir, "bin/${m.id}.dll").path else entry.path
        }
        return builds
    }

    fun modAssemblies(): List<File> = list()
        .filter { !it.isOutdated && it.packType == PackType.MOD }
        .mapNotNull { m ->
            val dir = dirOf(m.uid) ?: return@mapNotNull null
            val entry = entryOf(dir) ?: return@mapNotNull null
            val dll = if (entry.extension.equals("cs", ignoreCase = true)) File(dir, "bin/${m.id}.dll") else entry
            dll.takeIf { it.isFile && it.extension.equals("dll", ignoreCase = true) }
        }

    fun nativeEntry(m: ModManifest): String? {
        if (m.packType == PackType.MOD) return entryName(m.uid)
        val dir = dirOf(m.uid)
        val kinds = buildList {
            if (dir != null && TexturePackFiles.hasSounds(dir)) add("sound")
            if (dir != null && TexturePackFiles.hasImages(dir)) add("texture")
            if (dir != null && TexturePackFiles.hasFonts(dir)) add("font")
        }.ifEmpty {
            listOf(when (m.packType) {
                PackType.SOUND -> "sound"
                PackType.FONT -> "font"
                else -> "texture"
            })
        }
        return "@" + kinds.joinToString("+")
    }

    fun entryName(uid: String): String? = dirOf(uid)?.let { entryOf(it)?.name }

    fun hasEntry(uid: String): Boolean = dirOf(uid)?.let { entryOf(it) != null } ?: false

    private fun entryOf(dir: File): File? {
        val m = readManifest(dir) ?: return null
        if (m.packType == PackType.TEXTURE) return TexturePackFiles.images(dir)?.takeIf { TexturePackFiles.hasImages(dir) }
        if (m.packType == PackType.FONT) return TexturePackFiles.fonts(dir)?.takeIf { TexturePackFiles.hasFonts(dir) }
        if (m.packType == PackType.SOUND) {
            return (TexturePackFiles.sounds(dir) ?: TexturePackFiles.music(dir))
                ?.takeIf { TexturePackFiles.hasSounds(dir) }
        }
        return m.entryNames.firstNotNullOfOrNull { name ->
            resolvePackagePath(dir.path, true, name)?.let(::File)?.takeIf { it.isFile }
        }
    }

    private fun readManifest(dir: File): ModManifest? = Catalog.MANIFESTS
        .map { File(dir, it) }
        .firstOrNull { it.isFile }
        ?.let { f -> runCatching { json.decodeFromString<ModManifest>(f.readText()) }.getOrNull() }

    fun dirOf(uid: String): File? = File(modsDir, uid).takeIf { it.isDirectory }

    fun nameOf(uid: String): String? = dirOf(uid)?.let(::readManifest)?.let { it.name.ifBlank { it.id } }

    companion object {
        const val BL_VERSION = 3
        private const val UNZIP_SHARE = 0.95f
        const val MIN_BL_VERSION = 3
        const val PACKS_DIR = "bunny_packs"

        fun packsDir(context: Context): File {
            val base = context.getExternalFilesDir(null)?.parentFile ?: context.filesDir
            return File(base, PACKS_DIR).apply { mkdirs() }
        }

        private fun migrateFrom(old: File, target: File) {
            val children = old.listFiles() ?: return
            for (dir in children) {
                val dest = File(target, dir.name)
                if (!dest.exists() && !dir.renameTo(dest)) {
                    dir.copyRecursively(dest, overwrite = true)
                }
            }
            old.deleteRecursively()
        }
    }
}
