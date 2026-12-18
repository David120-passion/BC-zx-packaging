package com.hq.iol.device.scale;

import com.fazecast.jSerialComm.SerialPort;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ContinuousScaleReaderTest {

    @Test
    void 连续两帧相同重量才返回稳定值() throws Exception {
        SerialPort port = portReturning("WT:12.40g\r\n", "WT:12.41g\r\n", "WT:12.40g\r\n", "WT:12.40g\r\n");
        try (ContinuousScaleReader reader = ContinuousScaleReader.fromPort(port, 1)) {
            assertThat(reader.readStableWeight(Duration.ofSeconds(1))).isEqualByComparingTo("12.41");
        }
    }

    @Test
    void 简单WT帧支持负重量() throws Exception {
        SerialPort port = portReturning("WT:-2.56g\r\n", "WT:-2.56g\r\n");
        try (ContinuousScaleReader reader = ContinuousScaleReader.fromPort(port, 1)) {
            assertThat(reader.readStableWeight(Duration.ofSeconds(1))).isEqualByComparingTo("-2.56");
        }
    }

    @Test
    void 非克单位被拒绝() {
        SerialPort port = portReturning("WT:1.25kg\r\n");
        try (ContinuousScaleReader reader = ContinuousScaleReader.fromPort(port, 1)) {
            assertThatThrownBy(() -> reader.readStableWeight(Duration.ofSeconds(1)))
                    .isInstanceOf(java.io.IOException.class).hasMessageContaining("单位");
        }
    }

    private static SerialPort portReturning(String... frames) {
        SerialPort port = mock(SerialPort.class);
        when(port.writeBytes(any(byte[].class), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        Iterator<byte[]> responses = List.of(frames).stream()
                .map(frame -> frame.getBytes(StandardCharsets.US_ASCII)).iterator();
        when(port.readBytes(any(byte[].class), anyInt())).thenAnswer(invocation -> {
            if (!responses.hasNext()) {
                return 0;
            }
            byte[] bytes = responses.next();
            System.arraycopy(bytes, 0, invocation.getArgument(0), 0, bytes.length);
            return bytes.length;
        });
        return port;
    }
}
