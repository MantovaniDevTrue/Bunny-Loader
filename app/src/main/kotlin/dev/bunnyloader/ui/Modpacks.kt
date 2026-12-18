package dev.bunnyloader.ui

import android.content.Context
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
    }

    private fun parsePack(obj: JsonObject): Modpack {
        val items = obj["items"] as? JsonArray ?: JsonArray(emptyList())
        return Modpack(obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(), items.mapNotNull { element ->
                val i = element as? JsonObject ?: return@mapNotNull null
                fun field(key: String) = i[key]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (field("uid").isBlank()) null else ModpackItem(field("uid"),
                    field("name"), field("version"), field("kind").ifBlank { "mod" })
            })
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
        if (uid.isBlank() || !seen.add(uid)) throw BlpackException("ModpackBadItem")
        ModpackItem(uid, field("name", 120).ifBlank { uid },
            field("version", 32), field("kind", 32).ifBlank { "mod" })
    }
    return Modpack(name.take(80), items)
}


/**
 * Contêiner .blpack (formatVersion 2): zip com `manifest.json` na raiz e
 * `packages/<uid>.bl` por mod/pack embutido. Item sem arquivo embutido
 * continua valendo pelo catálogo, como no manifesto puro antigo.
