package com.renovar.canteiro.io.employees.infrastructure.security;

import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@Profile({"aso-synthetic & !aso-local", "aso-local & !aso-synthetic"})
public class ClamdAsoAttachmentScanner implements AsoAttachmentScanner {
    private final SocketAddress address;

    public ClamdAsoAttachmentScanner(Environment environment,
                                    @Value("${security.aso.clamd-loopback-port:0}") int port,
                                    @Value("${security.aso.clamd-socket:}") String socket) {
        if (environment.matchesProfiles("aso-local")) {
            if (socket.isBlank() || !java.nio.file.Path.of(socket).isAbsolute()) {
                throw new IllegalStateException("An absolute private ClamD socket path is required");
            }
            address = UnixDomainSocketAddress.of(socket);
        } else {
            address = port == 0 ? null : new InetSocketAddress("127.0.0.1", port);
        }
    }

    @Override
    public Verdict scan(byte[] content) {
        if (address == null) {
            return Verdict.INCONCLUSIVE;
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> scanLocal(content));
            try {
                return result.get(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                result.cancel(true);
                Thread.currentThread().interrupt();
                return Verdict.INCONCLUSIVE;
            } catch (ExecutionException | TimeoutException exception) {
                result.cancel(true);
                return Verdict.INCONCLUSIVE;
            }
        }
    }

    private Verdict scanLocal(byte[] content) throws IOException {
        try (var channel = SocketChannel.open(address)) {
            var output = new DataOutputStream(Channels.newOutputStream(channel));
            output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int offset = 0; offset < content.length; offset += 8192) {
                int length = Math.min(8192, content.length - offset);
                output.writeInt(length);
                output.write(content, offset, length);
            }
            output.writeInt(0);
            var input = Channels.newInputStream(channel);
            var response = new ByteArrayOutputStream();
            while (response.size() < 256) {
                int current = input.read();
                if (current == 0) {
                    String reply = response.toString(StandardCharsets.US_ASCII);
                    if ("stream: OK".equals(reply)) {
                        return Verdict.CLEAN;
                    }
                    return reply.startsWith("stream: ") && reply.endsWith(" FOUND")
                            && !reply.startsWith("stream: Heuristics.Limits.Exceeded")
                            ? Verdict.DETECTED : Verdict.INCONCLUSIVE;
                }
                if (current < 0) {
                    break;
                }
                response.write(current);
            }
            return Verdict.INCONCLUSIVE;
        }
    }
}
