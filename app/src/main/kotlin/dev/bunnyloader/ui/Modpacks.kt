package dev.bunnyloader.ui

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import dev.bunnyloader.mods.Catalog
import dev.bunnyloader.mods.PackType
import dev.bunnyloader.mods.compareVersions

/** Um item do manifesto: mod ou resource pack, identificado pelo uid. */
data class ModpackItem(val uid: String, val name: String, val version: String, val kind: String)

/** Conjunto nomeado de mods + resource packs, salvo localmente em JSON. */
data class Modpack(
    val name: String, val items: List<ModpackItem>,
    /** Embutidos do .blpack importado: uid -> .bl extraído / versão; recusados à parte. */
    val embeddedFiles: Map<String, String> = emptyMap(),
    val embeddedVersions: Map<String, String> = emptyMap(),
    val badEmbedded: List<String> = emptyList(),
    /** Embutidos só-DLL (sem fonte): podem não carregar neste loader. */
    val dllOnlyEmbedded: List<String> = emptyList(),
) {
    val uids: Set<String> get() = items.map { it.uid }.toSet()
}

/** Guarda os modpacks e o conjunto anterior (para "voltar") em filesDir. */
class ModpackStore internal constructor(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "modpacks.json"))

    private fun read(): JsonObject = try {
        if (file.exists()) Json.parseToJsonElement(file.readText()).jsonObject else JsonObject(emptyMap())
    } catch (e: Exception) {
        JsonObject(emptyMap())
    }

    private fun write(root: JsonObject): Boolean =
        try { file.writeText(PrettyJson.encodeToString(JsonObject.serializer(), root)); true }
        catch (e: Exception) { false }

    private fun packJson(pack: Modpack) = buildJsonObject {
        put("name", pack.name)
        putJsonArray("items") {
            for (item in pack.items) add(buildJsonObject {
                put("uid", item.uid); put("name", item.name)
                put("version", item.version); put("kind", item.kind)
            })
        }
        if (pack.embeddedFiles.isNotEmpty()) {
            putJsonObject("embeddedFiles") { for ((k, v) in pack.embeddedFiles) put(k, v) }
            putJsonObject("embeddedVersions") { for ((k, v) in pack.embeddedVersions) put(k, v) }
            putJsonArray("badEmbedded") { for (n in pack.badEmbedded) add(JsonPrimitive(n)) }
            putJsonArray("dllOnlyEmbedded") { for (n in pack.dllOnlyEmbedded) add(JsonPrimitive(n)) }
        }
    }

    private fun parsePack(obj: JsonObject): Modpack {
        val items = obj["items"] as? JsonArray ?: JsonArray(emptyList())
        fun strMap(key: String) = (obj[key] as? JsonObject)?.mapValues {
            it.value.jsonPrimitive.contentOrNull.orEmpty() }?.filterValues { it.isNotBlank() }
            ?: emptyMap()
        fun strList(key: String) = (obj[key] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        return Modpack(obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(), items.mapNotNull { element ->
                val i = element as? JsonObject ?: return@mapNotNull null
                fun field(key: String) = i[key]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (field("uid").isBlank()) null else ModpackItem(field("uid"),
                    field("name"), field("version"), field("kind").ifBlank { "mod" })
            }, strMap("embeddedFiles"), strMap("embeddedVersions"),
            strList("badEmbedded"), strList("dllOnlyEmbedded"))
    }

    fun list(): List<Modpack> = try {
        (read()["packs"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.let(::parsePack) }
    } catch (e: Exception) { emptyList() }

    fun save(pack: Modpack) {
        val packs = list().filter { it.name != pack.name } + pack
        write(buildJsonObject {
            for ((key, value) in read()) if (key != "packs") put(key, value)
            putJsonArray("packs") { for (p in packs) add(packJson(p)) }
        })
    }

    /** Exclui os packs nomeados; devolve quantos saíram, ou -1 se não gravou. */
    fun delete(names: Set<String>): Int {
        val packs = list()
        val kept = packs.filter { it.name !in names }
        val removed = packs.size - kept.size
        if (removed == 0) return 0
        val previous = previous()
        val ok = write(buildJsonObject {
            for ((key, value) in read()) {
                if (key != "packs" && !(key == "previous" && previous?.name in names)) put(key, value)
            }
            putJsonArray("packs") { for (p in kept) add(packJson(p)) }
        })
        return if (ok) removed else -1
    }

    fun previous(): Modpack? = try {
        (read()["previous"] as? JsonObject)?.let(::parsePack)
    } catch (e: Exception) { null }

    fun savePrevious(pack: Modpack?) {
        write(buildJsonObject {
            for ((key, value) in read()) if (key != "previous") put(key, value)
            if (pack != null) put("previous", packJson(pack))
        })
    }
}


/** JSON legível (indentado) para arquivo exportado e store; leitura aceita os dois. */
private val PrettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

/** Erro de importação com chave de localização, para aviso nomeado na UI. */
class BlpackException(val key: String) : Exception(key)

/** Teto do manifesto .blpack puro; o contêiner com mods tem teto próprio. */
const val BLPACK_MAX_BYTES = 256 * 1024
const val BLPACK_CONTAINER_MAX_BYTES = 1L shl 30
private const val BLPACK_MAX_ITEMS = 500

/**
 * Mime do export: nunca "application/zip" — com esse mime o seletor do
 * Android acrescenta ".zip" ao nome e o arquivo sai ".blpack.zip".
 * Octet-stream mantém o nome terminado em ".blpack" como sugerido.
 */
const val BLPACK_MIME = "application/octet-stream"

/** Nome de arquivo seguro/ASCII para exportar: "Meu Pack!" vira "Meu-Pack.blpack". */
fun blpackFileName(name: String): String {
    val clean = name.normalize().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
    return (clean.ifBlank { "modpack" }.take(60)) + ".blpack"
}

private fun String.normalize(): String =
    java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

/** Manifesto do .blpack: a lista organizada, igual no arquivo puro e no contêiner. */
fun blpackText(pack: Modpack): String = buildJsonObject {
    put("format", "blpack")
    put("formatVersion", 2)
    put("name", pack.name)
    putJsonArray("items") {
        for (item in pack.items) add(buildJsonObject {
            put("uid", item.uid); put("name", item.name)
            put("version", item.version); put("kind", item.kind)
        })
    }
}.let { PrettyJson.encodeToString(JsonObject.serializer(), it) }

/**
 * Lê um .blpack validando tudo: formato, versão, limites e cada item.
 * Qualquer problema vira [BlpackException] nomeada; nunca aplica direto.
 */
fun parseBlpack(text: String): Modpack {
    val root = try {
        Json.parseToJsonElement(text).jsonObject
    } catch (e: Exception) {
        throw BlpackException("ModpackInvalid")
    }
    if (root["format"]?.jsonPrimitive?.contentOrNull != "blpack") {
        throw BlpackException("ModpackInvalid")
    }
    if (root["formatVersion"]?.jsonPrimitive?.intOrNull !in listOf(1, 2)) {
        throw BlpackException("ModpackUnknownFormat")
    }
    val name = root["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val rawItems = root["items"] as? JsonArray ?: throw BlpackException("ModpackInvalid")
    if (name.isBlank() || rawItems.size > BLPACK_MAX_ITEMS) {
        throw BlpackException("ModpackInvalid")
    }
    val seen = mutableSetOf<String>()
    val items = rawItems.map { element ->
        val obj = element as? JsonObject ?: throw BlpackException("ModpackBadItem")
        fun field(key: String, max: Int): String {
            val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (value.length > max) throw BlpackException("ModpackBadItem")
            return value
        }
        val uid = field("uid", 128)
        if (!uid.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) || !seen.add(uid))
            throw BlpackException("ModpackBadItem")
        ModpackItem(uid, field("name", 120).ifBlank { uid },
            field("version", 32), field("kind", 32).ifBlank { "mod" })
    }
    return Modpack(name.take(80), items)
}


/**
 * Contêiner .blpack (formatVersion 2): zip com `manifest.json` na raiz e
 * `packages/<uid>.bl` por mod/pack embutido. Item sem arquivo embutido
 * continua valendo pelo catálogo, como no manifesto puro antigo.

 */
fun writeBlpack(pack: Modpack, embedded: Map<String, (java.io.OutputStream) -> Unit>,
    out: java.io.OutputStream) {
    java.util.zip.ZipOutputStream(out).use { zip ->
        zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
        zip.write(blpackText(pack).toByteArray(Charsets.UTF_8)); zip.closeEntry()
        for (item in pack.items) {
            val write = embedded[item.uid] ?: continue
            zip.putNextEntry(java.util.zip.ZipEntry("packages/${item.uid}.bl"))
            write(zip); zip.closeEntry()
        }
    }
}

/**
 * Lê o contêiner validando manifesto e cada embutido antes de instalar:
 * só entradas esperadas pelo nome (sem zip-slip), teto de tamanho e uid
 * do manifest interno conferido. Corrompido/divergente vira aviso nomeado.
 */
/** Reescreve o zip sem uma entrada (a DLL compilada quando há fonte). */
private fun stripEntry(file: File, entryName: String) {
    val tmp = File(file.path + ".tmp")
    java.util.zip.ZipFile(file).use { pkg ->
        java.util.zip.ZipOutputStream(tmp.outputStream()).use { out ->
            for (entry in pkg.entries()) {
                if (entry.name == entryName || entry.name.startsWith("bin/")) continue
                out.putNextEntry(java.util.zip.ZipEntry(entry.name))
                if (!entry.isDirectory) pkg.getInputStream(entry).use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
    tmp.copyTo(file, overwrite = true); tmp.delete()
}

fun parseBlpackContainer(file: File, destDir: File): Modpack {
    val zip = try { java.util.zip.ZipFile(file) }
        catch (e: Exception) { throw BlpackException("ModpackInvalid") }
    zip.use {
        val manifestEntry = zip.getEntry("manifest.json") ?: throw BlpackException("ModpackInvalid")
        if (manifestEntry.size > BLPACK_MAX_BYTES) throw BlpackException("ModpackTooLarge")
        val pack = parseBlpack(zip.getInputStream(manifestEntry).readBytes().toString(Charsets.UTF_8))
        destDir.mkdirs()
        val files = mutableMapOf<String, String>(); val versions = mutableMapOf<String, String>()
        val bad = mutableListOf<String>(); val dllOnly = mutableListOf<String>(); var total = 0L
        for (item in pack.items) {
            val entry = zip.getEntry("packages/${item.uid}.bl") ?: continue
            val dest = File(destDir, "${item.uid}.bl")
            val ok = runCatching {
                zip.getInputStream(entry).use { input -> dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        total += n; require(total <= BLPACK_CONTAINER_MAX_BYTES) { "grande demais" }
                        output.write(buffer, 0, n)
                    }
                } }
                var entryNames = emptySet<String>()
                val inner = java.util.zip.ZipFile(dest).use { pkg ->
                    val m = pkg.getEntry("manifest.json") ?: error("sem manifest")
                    require(m.size in 1..BLPACK_MAX_BYTES) { "manifest grande" }
                    entryNames = pkg.entries().toList().map { it.name }.toSet()
                    Json.parseToJsonElement(pkg.getInputStream(m).readBytes()
                        .toString(Charsets.UTF_8)).jsonObject
                }
                require(inner["uid"]?.jsonPrimitive?.contentOrNull == item.uid) { "uid divergente" }
                versions[item.uid] = inner["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
                // DLL compilada ganha da fonte no loader e pode referenciar o
                // loader público (não carrega neste loader): com fonte, tira a DLL
                // pra compilar no aparelho; só-DLL vira aviso na prévia.
                val id = inner["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (id.isNotEmpty() && "$id.cs" in entryNames && "$id.dll" in entryNames) {
                    stripEntry(dest, "$id.dll")
                } else if (id.isNotEmpty() && "$id.dll" in entryNames) {
                    dllOnly += item.name
                }
            }.isSuccess
            if (ok) files[item.uid] = dest.path else { bad += item.name; dest.delete() }
        }
        return pack.copy(embeddedFiles = files, embeddedVersions = versions,
            badEmbedded = bad, dllOnlyEmbedded = dllOnly)
    }
}

/** Fotografa o conjunto ativo atual (mods + resource packs) como modpack. */

fun snapshotModpack(name: String, packages: List<Catalog.Entry>, enabled: Set<String>): Modpack =
    Modpack(name, packages.filter { it.uid in enabled }.map { e ->
        val kind = e.manifest.packType.name.lowercase()
        ModpackItem(e.uid, e.manifest.name, e.manifest.version, kind)
    })

/** O que aplicar um modpack faria, para mostrar antes de confirmar. */
enum class ModpackWarningKind { MISSING, OLDER }
data class ModpackWarning(val text: String, val kind: ModpackWarningKind)
data class ModpackPreview(
    val turnOn: List<String>, val turnOff: List<String>,
    val download: List<String>, val warnings: List<ModpackWarning>,
    val install: List<String> = emptyList(), val update: List<String> = emptyList(),
)

fun previewModpack(
    pack: Modpack, packages: List<Catalog.Entry>, enabled: Set<String>,
    remote: List<Catalog.Entry> = emptyList(),
): ModpackPreview {
    val byUid = packages.associateBy { it.uid }
    val remoteByUid = remote.filter { it.remote != null && !it.manifest.isOutdated }
        .associateBy { it.uid }
    val warnings = mutableListOf<ModpackWarning>()
    val download = mutableListOf<String>()
    val install = mutableListOf<String>()
    val update = mutableListOf<String>()
    for (name in pack.badEmbedded)
        warnings += ModpackWarning(tr("ModpackEmbeddedBad", name), ModpackWarningKind.MISSING)
    for (name in pack.dllOnlyEmbedded)
        warnings += ModpackWarning(tr("ModpackDllOnly", name), ModpackWarningKind.OLDER)
    for (item in pack.items) {
        val installed = byUid[item.uid]
        val inCatalog = remoteByUid[item.uid]
        val embeddedVersion = pack.embeddedVersions[item.uid]
        when {
            embeddedVersion != null && installed == null -> install += item.name
            embeddedVersion != null && installed != null &&
                compareVersions(embeddedVersion, installed.manifest.version) > 0 ->
                update += item.name
            installed == null && inCatalog != null -> {
                download += item.name
                if (compareVersions(inCatalog.manifest.version, item.version) < 0) {
                    warnings += ModpackWarning(tr("ModpackCatalogOlder", item.name,
                        inCatalog.manifest.version, item.version), ModpackWarningKind.OLDER)
                }
            }
            installed == null -> warnings += ModpackWarning(tr("ModpackMissing", item.name), ModpackWarningKind.MISSING)
            installed.manifest.isOutdated -> warnings += ModpackWarning(tr("ModpackLegacy", item.name), ModpackWarningKind.OLDER)
            compareVersions(installed.manifest.version, item.version) < 0 ->
                warnings += ModpackWarning(tr("ModpackOlder", item.name,
                    installed.manifest.version, item.version), ModpackWarningKind.OLDER)
        }
    }
    val nameOf = { uid: String -> byUid[uid]?.manifest?.name ?: uid }
    return ModpackPreview(
        turnOn = pack.uids.filter {
            it in byUid && it !in enabled && !byUid.getValue(it).manifest.isOutdated
        }.map(nameOf).filter { it !in update },
        turnOff = enabled.filter { it !in pack.uids }.map(nameOf),
        download = download,
        warnings = warnings,
        install = install,
        update = update,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ModpacksDialog(shell: Shell, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var previewOf by remember { mutableStateOf<Modpack?>(null) }
    var aviso by remember { mutableStateOf<String?>(null) }
    var avisoErro by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val preview = previewOf?.let { previewModpack(it, shell.packages, shell.enabled, shell.remote) }
    var exporting by remember { mutableStateOf<Modpack?>(null) }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BLPACK_MIME)
    ) { uri ->
        val pack = exporting; exporting = null
        if (uri != null && pack != null) {
            val resultado = shell.exportModpack(pack, uri); avisoErro = resultado.isFailure
            aviso = resultado.fold(
                onSuccess = { tr("ModpackExported", pack.name) },
                onFailure = { tr("Failed", it.message) },
            )
        }
    }
    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            shell.importModpack(uri).fold(
                onSuccess = { pack ->
                    avisoErro = false; aviso = tr("ModpackImported", pack.name)
                    previewOf = pack
                },
                onFailure = { avisoErro = true
                    aviso = tr((it as? BlpackException)?.key ?: "ModpackInvalid") },
            )
        }
    }
    remember { shell.refreshRemote(); true }
    PixelDialog(tr("Modpacks"), { if (!shell.modpackBusy) onDismiss() }) {
        Column(
            Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            aviso?.let { PixelText(it, size = Ts.Small, color = if (avisoErro) Bl.Bad else Bl.DragBorder) }
            if (previewOf == null) {
                PixelText(tr("ModpackSaveHint"), size = Ts.Small, color = Bl.TextDim)
                Box(Modifier.fillMaxWidth().pixelPanel(fill = Bl.Select, raised = false)
                    .padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (name.isEmpty()) {
                        PixelText(tr("ModpackName"), size = Ts.Body, color = Bl.TextMuted)
                    }
                    BasicTextField(
                        value = name, onValueChange = { name = it }, singleLine = true,
                        textStyle = TextStyle(fontFamily = PixelFont, fontSize = Ts.Body.sp, color = Bl.Text),
                        cursorBrush = SolidColor(Bl.PressedText), modifier = Modifier.fillMaxWidth(),
                    )
                }
                PixelButton(tr("ModpackImport"), {
                    importer.launch(arrayOf("*/*"))
                }, Modifier.fillMaxWidth(), icon = dev.bunnyloader.R.drawable.ic_folder,
                    fontSize = Ts.Body)
                PixelButton(tr("ModpackSave"), {
                    if (name.isNotBlank()) {
                        shell.saveModpack(name.trim())
                        aviso = tr("ModpackSaved", name.trim()); avisoErro = false
                        name = ""
                    }
                }, Modifier.fillMaxWidth(),
                    fill = if (name.isBlank()) Bl.Panel else Bl.TitleFill,
                    textColor = if (name.isBlank()) Bl.TextMuted else androidx.compose.ui.graphics.Color.White,
                    fontSize = Ts.Body)
                if (shell.modpacks.isEmpty()) {
                    Box(Modifier.fillMaxWidth().pixelPanel(fill = Bl.Panel, raised = false)
                        .padding(12.dp)) {
                        PixelText(tr("ModpackEmpty"), size = Ts.Small, color = Bl.TextFaint)
                    }
                }
                if (!selecting && shell.modpacks.isNotEmpty()) {
                    PixelButton(tr("SelectModpacks"), { selecting = true },
                        Modifier.fillMaxWidth(), fontSize = Ts.Body)
                }
                if (selecting) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PixelText(tr("ModpackSelectedCount", selected.size), size = Ts.Body,
                            color = Bl.TextFaint, modifier = Modifier.weight(1f))
                        PixelButton(tr("Cancel"), { selecting = false; selected = emptySet() },
                            fontSize = Ts.Body)
                        if (selected.isNotEmpty()) {
                            PixelButton(tr("Remove"), { confirmDelete = true }, fontSize = Ts.Body)
                        }
                    }
                }
                for (pack in shell.modpacks) {
                    val checked = pack.name in selected
                    Column(
                        Modifier.fillMaxWidth()
                            .then(if (selecting && checked) Modifier.tremble(pack.name) else Modifier)
                            .pixelPanel(fill = if (selecting && checked) Bl.Select else Bl.Panel, raised = false)
                            .combinedClickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    if (selecting) selected =
                                        if (checked) selected - pack.name else selected + pack.name
                                },
                                onLongClick = {
                                    if (!selecting) { selecting = true; selected = setOf(pack.name) }
                                },
                            )
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (selecting) SelectCheckbox(checked)
                            else PixelIcon(dev.bunnyloader.R.drawable.ic_folder, 20.dp,
                                Modifier.padding(end = 8.dp))
                            PixelText("${pack.name} (${pack.items.size})", size = Ts.Body,
                                modifier = Modifier.weight(1f))
                        }
                        if (!selecting) {
                            Row(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PixelButton(tr("ModpackExport"), {
                                    exporting = pack
                                    exporter.launch(blpackFileName(pack.name))
                                }, Modifier.weight(1f), fontSize = Ts.Body)
                                PixelButton(tr("ModpackApply"), { previewOf = pack },
                                    Modifier.weight(1f), fontSize = Ts.Body)
                            }
                        }
                    }
                }
                if (confirmDelete) {
                    PixelDialog(tr("Remove"), onDismiss = { confirmDelete = false }) {
                        PixelText(tr("DeleteModpacksConfirm", selected.size),
                            size = Ts.Body, color = Bl.TextDim)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PixelButton(tr("Cancel"), { confirmDelete = false },
                                Modifier.weight(1f), fontSize = Ts.Body)
                            PixelButton(tr("Remove"), {
                                val removed = shell.deleteModpacks(selected)
                                avisoErro = removed < 0
                                aviso = if (removed >= 0) tr("ModpacksDeleted", removed)
                                    else tr("ModpackDeleteFailed")
                                selected = emptySet(); selecting = false
                                confirmDelete = false
                            }, Modifier.weight(1f), fill = Bl.TitleFill, fontSize = Ts.Body)
                        }
                    }
                }
                shell.previousModpack?.let { previous ->
                    PixelButton(tr("ModpackUndo", previous.items.size), {
                        shell.undoModpack(); aviso = tr("ModpackUndone"); avisoErro = false
                    }, Modifier.fillMaxWidth(), fontSize = Ts.Body)
                }
            } else if (preview != null) {
                PixelText(tr("ModpackPreview", previewOf!!.name), size = Ts.Body, color = Bl.PressedText)
                for (name in preview.turnOn) {
                    PixelText(tr("ModpackTurnOn", name), size = Ts.Small, color = Bl.DragBorder)
                }
                for (name in preview.install) PixelText(tr("ModpackInstall", name),
                    size = Ts.Small, color = Bl.DragBorder)
                for (name in preview.update) PixelText(tr("ModpackUpdate", name),
                    size = Ts.Small, color = Bl.DragBorder)
                for (name in preview.download) {
                    PixelText(tr("ModpackDownload", name), size = Ts.Small, color = Bl.DragBorder)
                }
                for (name in preview.turnOff) {
                    PixelText(tr("ModpackTurnOff", name), size = Ts.Small, color = Bl.TurnOffText)
                }
                for (warning in preview.warnings) {
                    PixelText(warning.text, size = Ts.Small, color = when (warning.kind) {
                        ModpackWarningKind.MISSING -> Bl.Bad
                        ModpackWarningKind.OLDER -> Bl.PressedText
                    })
                }
                shell.modpackStatus?.let {
                    PixelText(it, size = Ts.Small, color = Bl.PressedText)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PixelButton(tr("Cancel"), { if (!shell.modpackBusy) previewOf = null },
                        Modifier.weight(1f), fontSize = Ts.Body)
                    PixelButton(tr("ModpackConfirm"), {
                        if (!shell.modpackBusy) {
                            val pack = previewOf!!
                            shell.applyModpack(pack) { failures ->
                                avisoErro = failures.isNotEmpty()
                                aviso = if (failures.isEmpty()) tr("ModpackApplied", pack.name)
                                    else tr("ModpackFailedItems", failures.joinToString(", "))
                                previewOf = null
                            }
                        }
                    }, Modifier.weight(1f),
                        fill = if (shell.modpackBusy) Bl.Panel else Bl.TitleFill,
                        fontSize = Ts.Body)
                }
            }
        }
    }
}

