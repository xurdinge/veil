package app.veil.adblock

import android.net.Uri
import app.veil.core.PublicSuffix

/** Immutable after publication. Index by host or a mandatory literal 5-gram.
 * Unknown operators are skipped, never broadened to an unconditional deny. */
internal class FilterIndex {
    private val domains = HashSet<String>()
    private val badPages = HashSet<String>()
    private val buckets = HashMap<String,MutableList<Rule>>()
    private val disabled = HashSet<String>()
    private val unlimited = HashSet<String>()
    private val skipCosmetic = HashSet<String>()
    private val skipGeneric = HashSet<String>()
    private val cosmetic = HashMap<String,MutableList<Hide>>()
    private val generic = HashMap<String,MutableList<Hide>>()
    private val common = mutableListOf<Hide>()
    private data class Hide(val selector:String,val skip:List<String>,val exception:Boolean)
    private data class Rule(val pattern:String,val anchor:Boolean,val types:Set<String>,val exclude:Set<String>,
        val from:List<String>,val skip:List<String>,val third:Boolean?,val allow:Boolean,val important:Boolean,val raw:String,
        val to:List<String>,val except:List<String>,val exactParty:Boolean?,val caseSensitive:Boolean) {
        fun matches(url:String,hostOffset:Int,host:String,page:String,kind:String,other:Boolean):Boolean {
            if (kind in exclude || types.isNotEmpty() && kind !in types || types.isEmpty() && (kind == "document" || kind == "popup")) return false
            if (third != null && third != other || from.isNotEmpty() && from.none { within(page,it) } || skip.any { within(page,it) }) return false
            if (exactParty != null && exactParty != (host == page)) return false
            if (to.isNotEmpty() && to.none { within(host,it) } || except.any { within(host,it) }) return false
            if (!anchor) return glob(url,pattern,0,pattern.startsWith('|'))
            var start = 0
            do {
                if (glob(url,pattern,hostOffset+start,true)) return true
                start = host.indexOf('.',start)+1
            } while (start > 0 && start < host.length)
            return false
        }
    }
    /** Apply the mobile Chromium branch of conditional subscriptions. Unsupported
     * positive capabilities are false. Do not combine mutually exclusive branches. */
    fun compile(lines:Sequence<String>):Int {
        var active = true
        val stack = ArrayDeque<Pair<Boolean,Boolean>>()
        var count = 0
        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("!#if ") -> {
                    val match = line.drop(5).split("||").any { alternative ->
                        alternative.split("&&").all { clause ->
                            val term = clause.trim()
                            (term.removePrefix("!") in CAPABILITIES) != term.startsWith("!")
                        }
                    }
                    if (stack.size >= 32) break
                    stack.addLast(active to match)
                    active = active && match
                }
                line == "!#else" && stack.isNotEmpty() -> active = stack.last().let { it.first && !it.second }
                line == "!#endif" && stack.isNotEmpty() -> active = stack.removeLast().first
                !active || line.isEmpty() || line.startsWith('!') || line.startsWith('[') -> continue
                line.startsWith("#") && !line.startsWith("##") && !line.startsWith("#@#") -> continue
                add(line) -> count++
            }
        }
        return count
    }
    fun add(line:String): Boolean {
        if (line.isBlank() || line[0] == '!' || line[0] == '[') return true
        if (line.length > 4096) return false
        if (line.startsWith("0.0.0.0") || line.startsWith("127.0.0.1") || line.startsWith("::1")) {
            val host = line.substringBefore('#').trim().split(WHITESPACE)
            if (host.size == 2 && host[1] != "localhost" && validHost(host[1])) {
                domains += host[1].lowercase()
                return true
            }
        }
        if (line.endsWith("^$"+"document") && line.startsWith("||") && !line.contains('*') && line.indexOf('$') == line.length-9) {
            badPages += line.substring(2,line.length-10).lowercase()
            return true
        }
        if (line.length > 3 && line.startsWith("||") && line.endsWith('^') && line.indexOfAny(SPECIAL,2) == line.lastIndex) {
            domains += line.substring(2,line.lastIndex).lowercase()
            return true
        }
        if ("##" in line || "#@#" in line) return hide(line)
        if (line.startsWith("#")) return true
        if ("#$" in line || "#?#" in line || "#%#" in line) return false
        val allow = line.startsWith("@@")
        val body = line.removePrefix("@@")
        val mods = body.substringAfter('$',"").split(',').filter(String::isNotEmpty)
        val sensitive = "match-case" in mods
        val pattern = body.substringBefore('$').let { if (sensitive) it else it.lowercase() }
            .ifEmpty { if (mods.any { it.startsWith("from=") || it.startsWith("to=") || it.startsWith("domain=") }) "*" else "" }
        if (pattern.isBlank() || pattern.startsWith('/') && pattern.endsWith('/') && pattern.length > 2 || pattern.any { it.isWhitespace() }) return false
        if (allow && pattern.length >= 4 && pattern.startsWith("||") && pattern.endsWith('^') && mods.isNotEmpty() &&
            mods.all { it in COSMETIC_EXCEPTIONS }) {
            val domain = pattern.substring(2,pattern.lastIndex)
            if (!validHost(domain)) return false
            if ("document" in mods || "doc" in mods) unlimited += domain
            if ("elemhide" in mods || "ehide" in mods) skipCosmetic += domain
            if ("generichide" in mods || "ghide" in mods) skipGeneric += domain
            return true
        }
        if ("badfilter" in mods) {
            val other = mods.filterNot { it == "badfilter" }
            disabled += line.substringBefore('$')+if (other.isEmpty()) "" else "$"+other.joinToString(",")
            return true
        }
        val types = mutableSetOf<String>()
        val exclude = mutableSetOf<String>()
        val from = mutableListOf<String>()
        val skip = mutableListOf<String>()
        var third:Boolean? = null
        val to = mutableListOf<String>()
        val except = mutableListOf<String>()
        var exactParty:Boolean? = null
        var important = false
        for (mod in mods) {
            val neg = mod.startsWith('~')
            val key = mod.removePrefix("~")
            when {
                key in TYPES -> (if (neg) exclude else types) += ALIASES[key] ?: key
                key in listOf("third-party","3p") -> third = !neg
                key in listOf("first-party","1p") -> third = neg
                key == "strict1p" || key == "strict-first-party" -> exactParty = !neg
                key == "strict3p" || key == "strict-third-party" -> exactParty = neg
                mod == "match-case" -> Unit
                mod == "important" -> important = true
                mod == "all" -> types.addAll(TYPES)
                mod.substringBefore('=') in listOf("domain","from","to","denyallow") && '=' in mod -> {
                    val modifier = mod.substringBefore('=')
                    for (entry in mod.substringAfter('=').split('|')) {
                        val domain = entry.removePrefix("~").lowercase()
                        val excluded = entry.startsWith("~")
                        if (!validHost(domain.removeSuffix(".*"))) return false
                        when (modifier) {
                            "to" -> (if (excluded) except else to) += domain
                            "denyallow" -> {
                                if (excluded || allow) return false
                                except += domain
                            }
                            else -> (if (excluded) skip else from) += domain
                        }
                    }
                }
                else -> return false
            }
        }
        if (mods.any { it.startsWith("denyallow=") } && from.isEmpty()) return false
        val anchor = pattern.startsWith("||")
        val clean = pattern.removePrefix("||")
        if (clean.isEmpty() || clean.count { it == '*' } > 12) return false
        val literal = clean.split('*','^','|').maxByOrNull { it.length }.orEmpty()
        val token = if (literal.length >= 5) literal.takeLast(5).lowercase() else ""
        buckets.getOrPut(token) { mutableListOf() } += Rule(clean,anchor,types,exclude,from,skip,third,allow,important,line,to,except,exactParty,sensitive)
        return true
    }
    private fun hide(line:String):Boolean {
        val exception = "#@#" in line
        val marker = if (exception) "#@#" else "##"
        val selector = line.substringAfter(marker)
        if (selector.isBlank() || selector.length > 1024 || selector.startsWith("+js(") || selector.any { it in "{}@;\r\n" } ||
            "url(" in selector.lowercase() || selector.contains(":style(") || selector.contains(":has-text(")) return false
        val hosts = line.substringBefore(marker).split(',').filter(String::isNotEmpty)
        if (hosts.any { !validHost(it.removePrefix("~")) }) return false
        val deny = hosts.filter { it.startsWith("~") }.map { it.drop(1) }
        val rule = Hide(selector,deny,exception)
        val include = hosts.filterNot { it.startsWith("~") }
        if (include.isEmpty()) {
            val key = simple.find(selector)?.value
            if (key == null || exception) common += rule else generic.getOrPut(key) { mutableListOf() } += rule
        } else include.forEach { cosmetic.getOrPut(it) { mutableListOf() } += rule }
        return true
    }
    fun css(host:String,tokens:List<String>? = null): String {
        var genericEnabled = true
        suffixes(host) {
            if (it in unlimited || it in skipCosmetic) return ""
            if (it in skipGeneric) genericEnabled = false
        }
        val rules = mutableListOf<Hide>()
        if (genericEnabled) rules.addAll(common)
        if (tokens != null && !genericEnabled) return ""
        suffixes(host) { cosmetic[it]?.let(rules::addAll) }
        if (tokens != null) tokens.forEach { generic[it]?.let(rules::addAll) }
        val skip = rules.filter { it.exception }.mapTo(hashSetOf()) { it.selector }
        return buildString {
            for (rule in rules) {
                if (length >= 180000) break
                if (rule.exception || rule.selector in skip || rule.skip.any { within(host,it) }) continue
                if (tokens != null && simple.find(rule.selector)?.value !in tokens) continue
                append(rule.selector).append("{display:none!important}\n")
            }
        }
    }
    fun blocks(address:String,source:String,kind:String):Boolean {
        val url = address.lowercase()
        val uri = Uri.parse(url)
        val host = uri.host ?: return false
        val page = Uri.parse(source).host?.lowercase() ?: host
        if (kind != "document") suffixes(page) { if (it in unlimited) return false }
        val first = url.indexOf(host,url.indexOf("://")+3)
        if (first < 0) return false
        var blocked = false
        suffixes(host) { domain ->
            if (kind == "document") {
                val path = domain+uri.encodedPath.orEmpty()
                if ((domain in badPages || path in badPages || path+"?"+uri.encodedQuery in badPages) && "||$domain^$"+"document" !in disabled) blocked = true
            } else if (kind != "popup" && domain in domains && "||$domain^" !in disabled) blocked = true
        }
        val third = host != page && (PublicSuffix.site(host) ?: host) != (PublicSuffix.site(page) ?: page)
        var allow = false
        val tested = hashSetOf<String>()
        for (i in -1..(url.length-5).coerceAtLeast(-1)) {
            val key = if (i < 0) "" else url.substring(i,i+5)
            val group = buckets[key] ?: continue
            if (!tested.add(key)) continue
            for (rule in group) {
                if (rule.raw in disabled || !rule.matches(if (rule.caseSensitive) address else url,first,host,page,kind,third)) continue
                if (rule.important && !rule.allow) return true
                if (rule.allow) allow = true else blocked = true
            }
        }
        return blocked && !allow
    }
    companion object {
        private val WHITESPACE = Regex("\\s+")
        private val CAPABILITIES = setOf("env_mobile","env_chromium")
        private val COSMETIC_EXCEPTIONS = setOf("document","doc","elemhide","ehide","generichide","ghide")
        private val SPECIAL = charArrayOf('/','*','^','$','|','#',':','?',' ')
        private val ALIASES = mapOf("xhr" to "xmlhttprequest","css" to "stylesheet","frame" to "subdocument","doc" to "document","beacon" to "ping","object-subrequest" to "object")
        private val TYPES = setOf("document","script","stylesheet","subdocument","xmlhttprequest","font","image","media","ping","other","object","popup")+ALIASES.keys
        private val simple = Regex("""^[.#][A-Za-z0-9_-]+""")
        private fun validHost(name:String) = name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in ".-_" }
        private fun within(host:String,domain:String): Boolean {
            if (!domain.endsWith(".*")) return host == domain || host.endsWith(".$domain")
            val registered = PublicSuffix.site(host) ?: return false
            val suffix = registered.substringAfter('.', "")
            if (suffix.isEmpty()) return false
            val entity = host.removeSuffix(".$suffix")
            val expected = domain.dropLast(2)
            return entity == expected || entity.endsWith(".$expected")
        }
        private inline fun suffixes(host:String,f:(String)->Unit) {
            var part = host
            while (part.isNotEmpty()) { f(part); part = part.substringAfter('.',"") }
        }
        // Linear wildcard matching with ABP separator and URL anchors. No remote regex execution.
        private fun glob(url:String,pattern:String,offset:Int,anchored:Boolean): Boolean {
            var p = if (pattern.startsWith('|')) 1 else 0
            var i = offset
            var star = if (anchored) -1 else p
            var pos = i
            while (i < url.length) {
                if (p == pattern.length) return true
                val c = pattern[p]
                if (c == '*') { star = ++p; pos = i; continue }
                if ((c == '^' && !url[i].isLetterOrDigit() && url[i] !in "_-.%") || (c != '|' && c != '^' && c == url[i])) { p++; i++; continue }
                if (star < 0) return false
                i = ++pos; p = star
            }
            return pattern.substring(p).all { it in "^*|" }
        }
    }
}
