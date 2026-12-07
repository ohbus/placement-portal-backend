package com.subhrodip.placementportal.document

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

@Singleton
class ClamAvVirusScanner(
    @Value("${'$'}{CLAMAV_HOST:localhost}") private val host: String,
    @Value("${'$'}{CLAMAV_PORT:3310}") private val port: Int,
    @Value("${'$'}{CLAMAV_TIMEOUT_MILLIS:3000}") private val timeoutMillis: Int,
) : VirusScanner {
    override fun scan(content: ByteArray): ScanResult = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMillis)
            socket.soTimeout = timeoutMillis
            DataOutputStream(socket.getOutputStream()).also { output ->
                output.write("zINSTREAM\u0000".toByteArray(StandardCharsets.US_ASCII))
                var offset = 0
                while (offset < content.size) {
                    val size = minOf(8192, content.size - offset)
                    output.writeInt(size)
                    output.write(content, offset, size)
                    offset += size
                }
                output.writeInt(0)
                output.flush()
            }
            val response = readResponse(socket.getInputStream())
            when {
                response.endsWith("OK") -> ScanResult.CLEAN
                response.endsWith("FOUND") -> ScanResult.INFECTED
                else -> ScanResult.UNAVAILABLE
            }
        }
    } catch (_: IOException) {
        ScanResult.UNAVAILABLE
    }

    private fun readResponse(input: InputStream): String {
        val response = StringBuilder()
        while (true) {
            val value = input.read()
            if (value == -1 || value == 0 || value == '\n'.code) break
            response.append(value.toChar())
        }
        return response.toString().trim()
    }
}
