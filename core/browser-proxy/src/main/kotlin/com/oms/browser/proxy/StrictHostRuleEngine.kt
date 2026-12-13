package com.oms.browser.proxy

import com.oms.core.proxy.PoisonFreeDnsResolver
import java.net.IDN
import java.net.InetAddress
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class RouteAction {
    DIRECT,
    STRICT_PROXY,
    BLOCK_CONFLICT
}

enum class RuleSource {
    PRIVATE_NETWORK,
    USER_EXACT,
    USER_SUFFIX,
    SUBSCRIPTION_RULE,
    YOUTUBE_MEDIA,
    DEFAULT_DIRECT
}

data class HostProxyRule(
    val pattern: String,
    val includeSubdomains: Boolean,
    val action: RouteAction,
    val note: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    init {
        require(action != RouteAction.BLOCK_CONFLICT) { "User rule action must be DIRECT or STRICT_PROXY" }
    }
}

data class RuleUpsertResult(
    val normalizedRule: HostProxyRule,
    val replacedPrevious: HostProxyRule?
)

data class RouteDecision(
    val rawHost: String,
    val normalizedHost: String,
    val action: RouteAction,
    val source: RuleSource,
    val matchedRule: String
)

/**
 * Browser-dedicated per-site routing policy engine (`STRICT_PER_HOST`).
 *
 * Key invariants required by `docs/浏览器内按站代理设计.md`:
 * 1. Ordinary public hosts default to [RouteAction.DIRECT];
 * 2. User-configured hosts/domains enforce [RouteAction.STRICT_PROXY] (Fail-Closed: never falls back to direct);
 * 3. Suffix matching strictly respects DNS label boundaries (`example.org` matches `example.org` and
 *    `docs.example.org`, never `badexample.org`);
 * 4. Importing subscription nodes does NOT activate subscription routing rules unless [subscriptionRulesEnabled] is true;
 * 5. IP literals are never reverse-mapped to domain rules.
 */
class StrictHostRuleEngine(
    initialUserRules: List<HostProxyRule> = emptyList(),
    initialSubscriptionRules: List<String> = emptyList(),
    @Volatile var subscriptionRulesEnabled: Boolean = false,
    @Volatile var allowLoopbackStrictProxyForLab: Boolean = false
) {
    private val rwLock = ReentrantReadWriteLock()
    private val exactRules = LinkedHashMap<String, HostProxyRule>()
    private val suffixRules = LinkedHashMap<String, HostProxyRule>()
    private var subDirectExact = HashSet<String>()
    private var subProxyExact = HashSet<String>()
    private var subDirectSuffixes = ArrayList<String>()
    private var subProxySuffixes = ArrayList<String>()

    init {
        initialUserRules.forEach { putRuleInternal(it) }
        updateSubscriptionRules(initialSubscriptionRules)
    }

    companion object {
        // These hosts are shared across tabs. Inherit only the domain-wide YouTube
        // policy, never a single page's route or all of Google's image domains.
        internal fun isYoutubeMediaHost(host: String): Boolean =
            host == "yt3.ggpht.com" || host == "yt3.googleusercontent.com" ||
                host == "youtubei.googleapis.com" ||
                host == "ytimg.com" || host.endsWith(".ytimg.com") ||
                host == "googlevideo.com" || host.endsWith(".googlevideo.com")

        fun normalizeHost(rawHost: String): String {
            val trimmed = rawHost.trim().removeSurrounding("[", "]").trimEnd('.')
            if (trimmed.isEmpty()) return ""
            if (PoisonFreeDnsResolver.isIpLiteral(trimmed)) {
                return runCatching { InetAddress.getByName(trimmed).hostAddress ?: trimmed.lowercase() }
                    .getOrDefault(trimmed.lowercase())
            }
            return runCatching {
                trimmed.split('.')
                    .filter { it.isNotEmpty() }
                    .joinToString(".") { label -> IDN.toASCII(label, IDN.ALLOW_UNASSIGNED).lowercase() }
            }.getOrDefault(trimmed.lowercase())
        }

        fun matchesDomainOrSubdomain(normalizedHost: String, normalizedDomainRoot: String): Boolean {
            if (normalizedHost.isEmpty() || normalizedDomainRoot.isEmpty()) return false
            if (PoisonFreeDnsResolver.isIpLiteral(normalizedHost)) {
                return normalizedHost == normalizedDomainRoot
            }
            if (normalizedHost == normalizedDomainRoot) return true
            return normalizedHost.length > normalizedDomainRoot.length + 1 &&
                normalizedHost.endsWith(".$normalizedDomainRoot")
        }

        fun isPrivateOrLoopbackHost(normalizedHost: String): Boolean {
            if (normalizedHost.isEmpty()) return false
            if (normalizedHost == "localhost" || normalizedHost == "ip6-localhost" ||
                normalizedHost.endsWith(".local") || normalizedHost.endsWith(".lan") ||
                normalizedHost.endsWith(".internal")
            ) {
                return true
            }
            if (!PoisonFreeDnsResolver.isIpLiteral(normalizedHost)) return false
            return runCatching {
                val addr = InetAddress.getByName(normalizedHost)
                if (addr.isLoopbackAddress || addr.isSiteLocalAddress ||
                    addr.isLinkLocalAddress || addr.isAnyLocalAddress
                ) {
                    return@runCatching true
                }
                val b = addr.address
                // RFC 6598 CGNAT / Tailscale 100.64.0.0/10
                b.size == 4 && (b[0].toInt() and 0xFF) == 100 && ((b[1].toInt() and 0xC0) == 64)
            }.getOrDefault(false)
        }
    }

    private fun putRuleInternal(rule: HostProxyRule): HostProxyRule? {
        val norm = normalizeHost(rule.pattern.removePrefix("*.").removePrefix("."))
        require(norm.isNotEmpty()) { "Invalid host pattern: ${rule.pattern}" }
        val effectiveIncludeSub = rule.includeSubdomains && !PoisonFreeDnsResolver.isIpLiteral(norm)
        val clean = rule.copy(pattern = norm, includeSubdomains = effectiveIncludeSub)
        return if (effectiveIncludeSub) {
            suffixRules.put(norm, clean)
        } else {
            exactRules.put(norm, clean)
        }
    }

    fun upsertUserRule(
        hostOrDomain: String,
        includeSubdomains: Boolean = true,
        action: RouteAction = RouteAction.STRICT_PROXY,
        note: String = ""
    ): RuleUpsertResult = rwLock.write {
        val norm = normalizeHost(hostOrDomain.removePrefix("*.").removePrefix("."))
        require(norm.isNotEmpty()) { "Host cannot be blank" }
        val effectiveSub = includeSubdomains && !PoisonFreeDnsResolver.isIpLiteral(norm)
        val candidate = HostProxyRule(
            pattern = norm,
            includeSubdomains = effectiveSub,
            action = action,
            note = note
        )
        val prev = putRuleInternal(candidate)
        RuleUpsertResult(candidate, prev)
    }

    fun removeUserRule(hostOrDomain: String, includeSubdomains: Boolean? = null): Boolean = rwLock.write {
        val norm = normalizeHost(hostOrDomain.removePrefix("*.").removePrefix("."))
        var removed = false
        if (includeSubdomains == null || !includeSubdomains) {
            removed = (exactRules.remove(norm) != null) || removed
        }
        if (includeSubdomains == null || includeSubdomains) {
            removed = (suffixRules.remove(norm) != null) || removed
        }
        removed
    }

    fun listUserRules(): List<HostProxyRule> = rwLock.read {
        (exactRules.values + suffixRules.values).sortedBy { it.pattern }
    }

    fun hasAnyStrictProxyRules(): Boolean = rwLock.read {
        exactRules.values.any { it.action == RouteAction.STRICT_PROXY } ||
            suffixRules.values.any { it.action == RouteAction.STRICT_PROXY } ||
            (subscriptionRulesEnabled && (subProxyExact.isNotEmpty() || subProxySuffixes.isNotEmpty()))
    }

    fun updateSubscriptionRules(rawRules: List<String>) = rwLock.write {
        val dExact = HashSet<String>()
        val pExact = HashSet<String>()
        val dSfx = ArrayList<String>()
        val pSfx = ArrayList<String>()
        for (line in rawRules) {
            val parts = line.split(',').map { it.trim() }
            if (parts.size < 3) continue
            val rType = parts[0].uppercase()
            val norm = normalizeHost(parts[1].removePrefix("."))
            if (norm.isEmpty()) continue
            val act = parts[2].uppercase()
            val isDirect = act == "DIRECT" || act.contains("直连")
            val isReject = act == "REJECT"
            if (isReject) continue
            when (rType) {
                "DOMAIN" -> if (isDirect) dExact.add(norm) else pExact.add(norm)
                "DOMAIN-SUFFIX" -> if (isDirect) dSfx.add(norm) else pSfx.add(norm)
            }
        }
        subDirectExact = dExact
        subProxyExact = pExact
        subDirectSuffixes = dSfx
        subProxySuffixes = pSfx
    }

    fun decide(rawHost: String): RouteDecision = rwLock.read {
        val norm = normalizeHost(rawHost)
        if (norm.isEmpty()) {
            return RouteDecision(rawHost, "", RouteAction.BLOCK_CONFLICT, RuleSource.PRIVATE_NETWORK, "EMPTY_HOST")
        }

        val isPrivate = isPrivateOrLoopbackHost(norm)

        // 1. User exact rule
        exactRules[norm]?.let { exact ->
            if (isPrivate && exact.action == RouteAction.STRICT_PROXY && !allowLoopbackStrictProxyForLab) {
                return RouteDecision(rawHost, norm, RouteAction.BLOCK_CONFLICT, RuleSource.PRIVATE_NETWORK, "PRIVATE_PROXY_CONFLICT:$norm")
            }
            return RouteDecision(rawHost, norm, exact.action, RuleSource.USER_EXACT, exact.pattern)
        }

        // 2. Private / Loopback / LAN protection before suffix or external rules
        if (isPrivate) {
            if (!PoisonFreeDnsResolver.isIpLiteral(norm)) {
                val matchedLabSuffix = findLongestMatchingSuffix(norm)
                if (matchedLabSuffix != null && matchedLabSuffix.action == RouteAction.STRICT_PROXY && allowLoopbackStrictProxyForLab) {
                    return RouteDecision(rawHost, norm, RouteAction.STRICT_PROXY, RuleSource.USER_SUFFIX, "*.${matchedLabSuffix.pattern}")
                }
            }
            return RouteDecision(rawHost, norm, RouteAction.DIRECT, RuleSource.PRIVATE_NETWORK, "PRIVATE_OR_LOOPBACK")
        }

        // 3. IP literals do NOT match domain suffix rules
        if (PoisonFreeDnsResolver.isIpLiteral(norm)) {
            return RouteDecision(rawHost, norm, RouteAction.DIRECT, RuleSource.DEFAULT_DIRECT, "IP_LITERAL_DEFAULT_DIRECT")
        }

        // 4. User longest-matching suffix rule (matches both root domain and subdomains)
        findLongestMatchingSuffix(norm)?.let { sfx ->
            return RouteDecision(rawHost, norm, sfx.action, RuleSource.USER_SUFFIX, "*.${sfx.pattern}")
        }

        // 5. Explicitly enabled subscription rules (only when user opted in)
        if (subscriptionRulesEnabled) {
            if (norm in subDirectExact) {
                return RouteDecision(rawHost, norm, RouteAction.DIRECT, RuleSource.SUBSCRIPTION_RULE, "SUB_DOMAIN:$norm")
            }
            if (norm in subProxyExact) {
                return RouteDecision(rawHost, norm, RouteAction.STRICT_PROXY, RuleSource.SUBSCRIPTION_RULE, "SUB_DOMAIN:$norm")
            }
            val matchedSubProxy = subProxySuffixes
                .filter { matchesDomainOrSubdomain(norm, it) }
                .maxByOrNull { it.length }
            val matchedSubDirect = subDirectSuffixes
                .filter { matchesDomainOrSubdomain(norm, it) }
                .maxByOrNull { it.length }
            if (matchedSubProxy != null || matchedSubDirect != null) {
                val pickProxy = when {
                    matchedSubProxy != null && matchedSubDirect == null -> true
                    matchedSubProxy == null -> false
                    else -> matchedSubProxy.length >= matchedSubDirect!!.length
                }
                return if (pickProxy) {
                    RouteDecision(rawHost, norm, RouteAction.STRICT_PROXY, RuleSource.SUBSCRIPTION_RULE, "SUB_SUFFIX:$matchedSubProxy")
                } else {
                    RouteDecision(rawHost, norm, RouteAction.DIRECT, RuleSource.SUBSCRIPTION_RULE, "SUB_SUFFIX:$matchedSubDirect")
                }
            }
        }

        // Existing installs already have a youtube.com suffix preset. Resolve it
        // dynamically so explicit CDN rules win and removing the preset takes effect.
        if (isYoutubeMediaHost(norm) && suffixRules["youtube.com"]?.action == RouteAction.STRICT_PROXY) {
            return RouteDecision(rawHost, norm, RouteAction.STRICT_PROXY, RuleSource.YOUTUBE_MEDIA, "*.youtube.com → $norm")
        }

        // 6. Browser default: ordinary public targets connect directly
        RouteDecision(rawHost, norm, RouteAction.DIRECT, RuleSource.DEFAULT_DIRECT, "DEFAULT_DIRECT")
    }

    private fun findLongestMatchingSuffix(normHost: String): HostProxyRule? {
        var best: HostProxyRule? = null
        for (rule in suffixRules.values) {
            if (matchesDomainOrSubdomain(normHost, rule.pattern)) {
                if (best == null || rule.pattern.length > best.pattern.length) {
                    best = rule
                }
            }
        }
        return best
    }

    fun serializeRules(): String = rwLock.read {
        listUserRules().joinToString("\n") { r ->
            val scope = if (r.includeSubdomains) "SUFFIX" else "EXACT"
            "$scope|${r.pattern}|${r.action.name}|${r.updatedAtMs}|${r.note.replace('\n', ' ')}"
        }
    }

    fun loadSerializedRules(serialized: String) = rwLock.write {
        exactRules.clear()
        suffixRules.clear()
        serialized.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                val parts = line.split('|', limit = 5)
                if (parts.size >= 3) {
                    val includeSub = parts[0].equals("SUFFIX", ignoreCase = true)
                    val pat = parts[1]
                    val act = runCatching { RouteAction.valueOf(parts[2].uppercase()) }.getOrNull()
                    val ts = parts.getOrNull(3)?.toLongOrNull() ?: System.currentTimeMillis()
                    val note = parts.getOrNull(4).orEmpty()
                    if (act == RouteAction.DIRECT || act == RouteAction.STRICT_PROXY) {
                        runCatching {
                            putRuleInternal(HostProxyRule(pat, includeSub, act, note, ts))
                        }
                    }
                }
            }
    }
}
