package net.meowx.tv.core

import java.math.BigInteger
import java.net.InetAddress

// 沿用 meowX-android 的 VpnRoutes.kt（GPL-3.0），去掉了对 VpnOptions 的依赖

internal data class CIDR(val address: InetAddress, val prefixLength: Int)

internal fun String.toCIDR(): CIDR {
    val parts = split("/")
    require(parts.size == 2) { "无效的网段：$this" }
    val address = InetAddress.getByName(parts[0])
    val prefix = parts[1].toInt()
    require(prefix in 0..address.address.size * 8) { "无效的网段：$this" }
    return CIDR(address, prefix)
}

/** include 减去 exclude，拆成普通网段：安卓 13 以前没有排除路由的接口。 */
internal fun routes(include: List<String>, exclude: List<String>, ipv6: Boolean): List<CIDR> {
    val bits = if (ipv6) 128 else 32
    fun read(values: List<String>): List<Pair<BigInteger, Int>> = values
        .filter { it.contains(':') == ipv6 }
        .map { raw ->
            val cidr = raw.toCIDR()
            val suffix = bits - cidr.prefixLength
            BigInteger(1, cidr.address.address).shiftRight(suffix).shiftLeft(suffix) to cidr.prefixLength
        }
    val excluded = read(exclude)
    val included = if (include.isEmpty()) listOf(BigInteger.ZERO to 0) else read(include)
    val result = linkedSetOf<CIDR>()
    fun append(base: BigInteger, prefix: Int, cuts: List<Pair<BigInteger, Int>>) {
        val end = base + BigInteger.ONE.shiftLeft(bits - prefix)
        val inside = cuts.filter { (net, length) ->
            net < end && net + BigInteger.ONE.shiftLeft(bits - length) > base
        }
        if (inside.any { it.second <= prefix }) return
        if (inside.isEmpty()) {
            val bytes = base.toByteArray()
            val output = ByteArray(bits / 8)
            val count = minOf(bytes.size, output.size)
            bytes.copyInto(output, output.size - count, bytes.size - count)
            result += CIDR(InetAddress.getByAddress(output), prefix)
            return
        }
        append(base, prefix + 1, inside)
        append(base + BigInteger.ONE.shiftLeft(bits - prefix - 1), prefix + 1, inside)
    }
    for ((base, prefix) in included) append(base, prefix, excluded)
    return result.toList()
}

/** 局域网与组播不进隧道：不然电视回给手机的包也被收走，投屏、手机遥控、网络 ADB 会断。 */
internal val LAN = listOf(
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255/32",
    "fc00::/7", "fe80::/10", "ff00::/8",
)
