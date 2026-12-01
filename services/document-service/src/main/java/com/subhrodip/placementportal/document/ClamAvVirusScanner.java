package com.subhrodip.placementportal.document;

import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

@Singleton
public final class ClamAvVirusScanner implements VirusScanner {
    private final String host;
    private final int port;
    private final int timeoutMillis;

    public ClamAvVirusScanner(
            @Value("${CLAMAV_HOST:localhost}") String host,
            @Value("${CLAMAV_PORT:3310}") int port,
            @Value("${CLAMAV_TIMEOUT_MILLIS:3000}") int timeoutMillis) {
        this.host = host;
        this.port = port;
        this.timeoutMillis = timeoutMillis;
    }

    @Override
    public ScanResult scan(byte[] content) {
        try (Socket socket = new Socket(host, port)) {
            socket.setSoTimeout(timeoutMillis);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            int offset = 0;
            while (offset < content.length) {
                int size = Math.min(8192, content.length - offset);
                output.writeInt(size);
                output.write(content, offset, size);
                offset += size;
            }
            output.writeInt(0);
            output.flush();
            String result = readResponse(socket.getInputStream());
            if (result.endsWith("OK")) {
                return ScanResult.CLEAN;
            }
            if (result.endsWith("FOUND")) {
                return ScanResult.INFECTED;
            }
            return ScanResult.UNAVAILABLE;
        } catch (IOException exception) {
            return ScanResult.UNAVAILABLE;
        }
    }

    private static String readResponse(InputStream input) throws IOException {
        StringBuilder response = new StringBuilder();
        int value;
        while ((value = input.read()) != -1 && value != 0 && value != '\n') {
            response.append((char) value);
        }
        return response.toString().trim();
    }
}
