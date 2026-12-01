package com.oms.browser.proxy

import com.oms.core.proxy.PoisonFreeDnsResolver
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Keeps remotely requested downloads (e.g. `phone_browser_download_to_mac`) on the public
 * internet. Without this, a paired desktop or a public URL's redirect could make the phone fetch
 * `http://192.168.x.x`, `127.0.0.1:<port>` or other LAN-only services and hand the bytes back.
 *
 * Every hop is checked: the host name itself and, for hops that connect DIRECT from the phone,
 * every address the name resolves to (so a public name pointing at a private IP is refused too).
 * Hops sent through the strict remote proxy are resolved remotely and cannot reach the phone's
 * LAN; resolving them locally would also break under DNS poisoning or fake-IP VPNs.
 */
object PublicDownloadTargetGuard {

    fun interface HostResolver {
        fun resolve(host: String): List<InetAddress>
    }

    val systemResolver = HostResolver { host -> InetAddress.getAllByName(host).toList() }

    /** Throws [SecurityException] unless [host] and all its resolved addresses are public. */
    fun requirePublicHost(host: String, resolveAddresses: Boolean, resolver: HostResolver = systemResolver) {
        val norm = host.trim().trim('[', ']').trimEnd('.').lowercase()
        if (norm.isEmpty() || StrictHostRuleEngine.isPrivateOrLoopbackHost(norm)) {
            throw SecurityException("远程下载不允许访问局域网或本机地址: $host")
        }
        if (PoisonFreeDnsResolver.isIpLiteral(norm)) {
            if (isNonPublicAddress(InetAddress.getByName(norm))) {
                throw SecurityException("远程下载不允许访问局域网或本机地址: $host")
            }
            return
        }
        if (!resolveAddresses) return
        val addresses = runCatching { resolver.resolve(norm) }.getOrElse {
            throw SecurityException("无法解析远程下载目标: $host")
        }
        if (addresses.isEmpty() || addresses.any { isNonPublicAddress(it) }) {
            throw SecurityException("远程下载目标解析到局域网或本机地址: $host")
        }
    }

    fun isNonPublicAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress || addr.isMulticastAddress
        ) return true
        val b = addr.address
        if (b.size == 4) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return b0 == 0 || // 0.0.0.0/8
                (b0 == 100 && (b1 and 0xC0) == 64) || // 100.64.0.0/10 CGNAT / Tailscale
                (b0 == 169 && b1 == 254) // link-local (also cloud metadata)
        }
        if (addr is Inet6Address) {
            val b0 = b[0].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 unique local
            // IPv4-mapped (::ffff:a.b.c.d): judge the embedded IPv4 address.
            val mapped = (0 until 10).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF
            if (mapped) return isNonPublicAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))
        }
        return false
    }
}
