package com.renovar.canteiro.io.employees.infrastructure.security;

import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner.Verdict;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;

import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ClamdAsoAttachmentScannerTest {
    @ParameterizedTest
    @CsvSource({
        "stream: OK, CLEAN",
        "stream: Synthetic.Test FOUND, DETECTED",
        "stream: Heuristics.Limits.Exceeded.Test FOUND, INCONCLUSIVE",
        "stream: Invalid response ERROR, INCONCLUSIVE"
    })
    void usesClamdStreamFramingAndRequiresAConclusiveReply(String reply, Verdict expected) throws Exception {
        byte[] sample = "synthetic bytes".getBytes(StandardCharsets.US_ASCII);
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setSoTimeout(4000);
            var completed = executor.submit(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    var input = new DataInputStream(socket.getInputStream());
                    assertThat(input.readNBytes(10)).isEqualTo("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
                    assertThat(input.readInt()).isEqualTo(sample.length);
                    assertThat(input.readNBytes(sample.length)).isEqualTo(sample);
                    assertThat(input.readInt()).isZero();
                    socket.getOutputStream().write((reply + "\0").getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            var scanner = new ClamdAsoAttachmentScanner(new MockEnvironment(), server.getLocalPort(), "");
            assertThat(scanner.scan(sample)).isEqualTo(expected);
            completed.get(5, TimeUnit.SECONDS);
        }
    }
}
