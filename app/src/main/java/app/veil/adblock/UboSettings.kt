package app.veil.adblock

import org.json.JSONArray
import org.json.JSONObject

data class FilterList(val key: String,val title: String,val group: String,val enabled: Boolean,val count: Long,val updated: Long,val custom: Boolean)
data class BlockedElement(val line: Int,val rule: String)
data class FilterRules(val content: String,val revision: String,val enabled: Boolean,val elements: List<BlockedElement>)
data class FilterUpdate(val updating: Boolean = false,val done: Int = 0,val total: Int = 0,val failed: Int = 0) {
    val fraction get() = if (total == 0) 0f else (done.toFloat()/total).coerceIn(0f,1f)
    companion object { fun read(o: JSONObject) = FilterUpdate(o.optBoolean("updating"),o.optInt("done"),o.optInt("total"),o.optInt("failed")) }
}
data class UboSettings(val lists: List<FilterList>,val rules: FilterRules,val trusted: List<String>,val blocked: Long,
    val lastUpdate: Long,val autoUpdate: Boolean,val interval: Int,val intervalLocked: Boolean,val progress: FilterUpdate,val defaults: List<String>) {
    companion object {
        fun read(o: JSONObject): UboSettings {
            val rules = o.getJSONObject("user")
            val defaults = strings(o.getJSONArray("whitelistDefault")).toSet()
            return UboSettings(objects(o.getJSONArray("lists")).map { FilterList(it.getString("key"),it.getString("title"),it.getString("group"),
                it.getBoolean("enabled"),it.getLong("count"),it.getLong("updated"),it.getBoolean("custom")) },
                FilterRules(rules.getString("content"),rules.getString("revision"),rules.getBoolean("enabled"),
                    objects(rules.getJSONArray("elements")).map { BlockedElement(it.getInt("line"),it.getString("rule")) }),
                strings(o.getJSONArray("whitelist")).filter { it.isNotBlank() && !it.startsWith('#') && it !in defaults },
                o.getLong("blocked"),o.getLong("lastUpdate"),o.getBoolean("autoUpdate"),o.getInt("interval"),o.getBoolean("intervalLocked"),
                FilterUpdate.read(o.getJSONObject("progress")),strings(o.getJSONArray("defaults")))
        }
        private fun strings(a: JSONArray) = (0 until a.length()).map(a::getString)
        private fun objects(a: JSONArray) = (0 until a.length()).map(a::getJSONObject)
    }
}
