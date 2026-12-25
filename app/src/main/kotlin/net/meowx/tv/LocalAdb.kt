package net.meowx.tv

import android.util.Base64
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec

/**
 * 「一键授权」：连电视自己的 adbd（开发者选项里的「网络调试」，5555 端口）执行一条命令，不用另找电脑。
 * 第一次系统会弹「允许 USB 调试吗」，由用户点；密钥存在应用私有目录，勾了「一律允许」以后就不再问。
 * 协议照 AOSP `packages/modules/adb/protocol.txt`，用最老的版本号：安卓 6 只认它，新系统也还支持。
 */
internal class LocalAdb(private val home: File) {
    companion object {
        private const val PORT = 5555
        private const val VERSION = 0x01000000
        private const val PAYLOAD = 4096
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRTE = 0x45545257
        private const val CLSE = 0x45534c43
        private const val STLS = 0x534c5453
        private const val TOKEN = 1
        private const val SIGNATURE = 2
        private const val PUBLIC_KEY = 3
        private const val STREAM = 1
        private val EXPONENT = RSAKeyGenParameterSpec.F4
        /** PKCS#1 里「下面是 SHA-1 摘要」的固定前缀：adbd 把 20 字节的随机数当成摘要来验 */
        private val SHA1 = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        fun available(): Boolean = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", PORT), 500) } }.isSuccess

        /** adbd 收的公钥是预先算好 Montgomery 参数的小端结构，不是通用的 DER */
        fun encode(modulus: BigInteger): ByteArray {
            val word = BigInteger.ONE.shiftLeft(32)
            fun little(value: BigInteger) = ByteArray(256).also { out ->
                val big = value.toByteArray()
                for (i in 0 until minOf(256, big.size)) out[i] = big[big.size - 1 - i]
            }
            return ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(64).putInt(word.subtract(modulus.modInverse(word)).toInt())
                .put(little(modulus)).put(little(BigInteger.ONE.shiftLeft(4096).mod(modulus)))
                .putInt(EXPONENT.toInt()).array()
        }
    }

    private class Packet(val command: Int, val arg0: Int, val data: ByteArray)

    private val socket = Socket()
    private lateinit var input: DataInputStream

    /** 用户又按了一次，或不等了 */
    fun close() { runCatching { socket.close() } }

    /** 阻塞，只在后台线程用。[asking]：公钥发过去了，系统这时会弹窗，等用户点（最多一分钟） */
    fun run(command: String, asking: () -> Unit): String = try {
        socket.connect(InetSocketAddress("127.0.0.1", PORT), 2000)
        socket.soTimeout = 10_000
        input = DataInputStream(socket.getInputStream().buffered())
        login(asking)
        shell(command)
    } catch (e: ConnectException) {
        throw IOException("网络调试没有打开")
    } catch (e: SocketTimeoutException) {
        throw IOException(if (socket.soTimeout > 10_000) "等了一分钟没有收到允许。系统没有弹窗的话，请用电脑授权" else "电视的 ADB 没有应答")
    } catch (e: EOFException) {
        throw IOException("电视的 ADB 断开了连接")
    } finally {
        close()
    }

    private fun login(asking: () -> Unit) {
        send(CNXN, VERSION, PAYLOAD, "host::\u0000".toByteArray())
        var signed = false
        while (true) {
            val packet = receive()
            when {
                packet.command == CNXN -> { socket.soTimeout = 10_000; return }
                packet.command == STLS -> throw IOException("这台电视的无线调试要配对码，请用电脑授权")
                packet.command != AUTH || packet.arg0 != TOKEN -> continue
                !signed -> {
                    signed = true
                    val signature = Signature.getInstance("NONEwithRSA").run { initSign(key); update(SHA1); update(packet.data); sign() }
                    send(AUTH, SIGNATURE, 0, signature)
                }
                else -> {   // 这把钥匙电视还不认识
                    val public = Base64.encodeToString(encode(key.modulus), Base64.NO_WRAP)
                    socket.soTimeout = 60_000
                    send(AUTH, PUBLIC_KEY, 0, "$public MeowX-TV\u0000".toByteArray())
                    asking()
                }
            }
        }
    }

    private fun shell(command: String): String {
        send(OPEN, STREAM, 0, "shell:$command\u0000".toByteArray())
        val output = StringBuilder()
        var remote = 0
        while (true) {
            val packet = receive()
            when (packet.command) {
                OKAY -> remote = packet.arg0
                WRTE -> { output.append(String(packet.data)); send(OKAY, STREAM, packet.arg0, ByteArray(0)) }
                CLSE -> { send(CLSE, STREAM, remote, ByteArray(0)); return output.toString().trim() }
            }
        }
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val header = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data)
        socket.getOutputStream().write(header.array())
    }

    private fun receive(): Packet {
        val header = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val command = header.getInt(0)
        val length = header.getInt(12)
        if (header.getInt(20) != command.inv() || length !in 0..(1 shl 20)) throw IOException("5555 端口上不是 ADB")
        return Packet(command, header.getInt(4), ByteArray(length).also(input::readFully))
    }

    /** 只当 RSAPrivateKey 用：安卓 6 从文件读回来的不是 RSAPrivateCrtKey，取不到公钥指数 */
    private val key: RSAPrivateKey by lazy {
        val file = File(home, "adbkey")
        runCatching { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(file.readBytes())) as RSAPrivateKey }.getOrElse {
            val fresh = KeyPairGenerator.getInstance("RSA").apply { initialize(RSAKeyGenParameterSpec(2048, EXPONENT)) }.generateKeyPair().private
            file.writeBytes(fresh.encoded)
            fresh as RSAPrivateKey
        }
    }
}
