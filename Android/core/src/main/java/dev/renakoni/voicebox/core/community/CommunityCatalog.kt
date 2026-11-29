package dev.renakoni.voicebox.core.community

import org.json.JSONObject
import org.json.JSONArray
import java.net.URLEncoder

data class CommunityVoice(val repository: String, val path: String, val revision: String,
    val bytes: Long, val name: String, val category: String,
    val language: String, val architecture: String, val audioCount: Int,
    val weightType: String = "full", val preset: CommunityPreset? = null, val avatarUrl: String? = null,
    val alternateNames: List<String> = emptyList(), val englishName: String? = null, val chineseName: String? = null) {
    val id get() = "$repository/$path@$revision"
    fun displayName(uiLanguage: String) = when (uiLanguage) {
        "zh" -> chineseName ?: name
        "en" -> englishName ?: name
        else -> name
    }
    fun matchesName(term: String) = name.contains(term, ignoreCase = true) ||
        chineseName?.contains(term, ignoreCase = true) == true ||
        englishName?.contains(term, ignoreCase = true) == true ||
        alternateNames.any { it.contains(term, ignoreCase = true) }
    val family get() = when (architecture) {
        "v4" -> "V4"
        "v5turbo" -> "V5"
        else -> "V2"
    }
    val architectureLabel get() = when (architecture) {
        "v2Pro" -> "V2 Pro"
        "v2ProPlus" -> "V2 Pro Plus"
        "v4" -> "V4"
        else -> "V5 Turbo"
    }
    val modelLabel get() = if (weightType == "lora") "$architectureLabel LoRA" else architectureLabel
    val downloadUrl get() =
        "https://modelscope.cn/api/v1/models/$repository/repo?Revision=${encode(revision)}&FilePath=${encode(path)}"
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
}

data class CommunityFile(val path: String, val bytes: Long)
data class CommunitySharedModel(val id: String, val name: String, val gpt: CommunityFile,
    val sovits: CommunityFile, val references: CommunityFile)
data class CommunityPreset(val model: CommunitySharedModel, val transcript: String)

fun huggingFaceUrl(repository: String, revision: String, path: String): String =
    "https://huggingface.co/$repository/resolve/$revision/" +
        path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

/** Reviewed snapshot, regenerated with tools/build_community_catalog.py. */
class CommunityCatalog(json: String, characters: JSONObject = JSONObject()) {
    val checkedAt: String
    val categories: List<String>
    val voices: List<CommunityVoice>
    init {
        val root = JSONObject(json)
        require(root.getInt("schema") == 1)
        checkedAt = root.getString("checkedAt").substringBefore('T')
        val declaredCategories = root.optJSONArray("categories").strings()
        val categoryOrder = declaredCategories.withIndex().associate { it.value to it.index }
        val shared = root.optJSONArray("sharedModels")
        val models = buildMap {
            repeat(shared?.length() ?: 0) { index ->
                val model = shared!!.getJSONObject(index)
                fun file(key: String) = model.getJSONObject(key).let { CommunityFile(it.getString("path"), it.getLong("bytes")) }
                val id = model.getString("id")
                put(id, CommunitySharedModel(id, model.getString("name"), file("gpt"), file("sovits"), file("references")))
            }
        }
        val entries = root.getJSONArray("voices")
        voices = buildList {
            repeat(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val architecture = entry.getString("architecture")
                val weightType = entry.getString("weightType")
                if (architecture !in setOf("v2Pro", "v2ProPlus", "v4", "v5turbo") ||
                    !(weightType == "full" || architecture in setOf("v4", "v5turbo") && weightType == "lora")) return@repeat
                val repository = entry.getString("repository")
                require(repository in setOf("Kara251/kara-gsv-model", "aihobbyist/GPT-SoVITS_Model_Collection",
                    "Moear/AzurLane-GPT-SoVITS-v2ProPlus"))
                val revision = entry.getString("revision")
                require(revision.matches(Regex("[a-f0-9]{40}")))
                val bytes = entry.getLong("bytes")
                require(bytes > 0)
                val preset = entry.optJSONObject("preset")?.let {
                    require(repository == "Moear/AzurLane-GPT-SoVITS-v2ProPlus" && architecture == "v2ProPlus" && weightType == "full")
                    CommunityPreset(models.getValue(it.getString("model")), it.getString("transcript"))
                }
                require((preset != null) == repository.startsWith("Moear/"))
                val path = entry.getString("path")
                val name = entry.getString("name")
                val category = entry.getString("category")
                val repositoryCharacters = characters.optJSONObject(repository)
                val character = repositoryCharacters?.optJSONObject("$category/$name")
                    ?: repositoryCharacters?.optJSONObject(path.substringAfterLast('/'))
                val avatar = character?.optString("avatar")?.takeIf { it.isNotEmpty() }
                fun localizedName(key: String) = character?.optString(key)?.takeIf { it.isNotBlank() }
                    ?: entry.optString(key).takeIf { it.isNotBlank() }
                val names = entry.optJSONArray("names").strings() + character?.optJSONArray("names").strings()
                add(CommunityVoice(repository, path, revision, bytes, name, category, entry.getString("language"),
                    architecture, entry.getInt("audioCount"), weightType, preset, avatar, names,
                    englishName = localizedName("englishName"), chineseName = localizedName("chineseName")))
            }
        }.distinctBy { it.id }.sortedWith(compareBy({ categoryOrder[it.category] ?: Int.MAX_VALUE },
            { it.category }, { it.name }, { it.language }))
        categories = declaredCategories.ifEmpty { voices.map { it.category }.distinct() }
    }
}

private fun JSONArray?.strings() = this?.let { values -> List(values.length()) { values.getString(it) } }.orEmpty()
