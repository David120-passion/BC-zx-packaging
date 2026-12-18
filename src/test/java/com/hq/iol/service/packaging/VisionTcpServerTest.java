package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VisionTcpServerTest {

    @Test
    void 实际TCP客户端按相机号和条码上传() throws Exception {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.VISION_HOST)).thenReturn("127.0.0.1");
        when(config.getInt(ConfigKeys.VISION_PORT)).thenReturn(0);
        PackagingWorkflowService workflow = mock(PackagingWorkflowService.class);
        VisionTcpServer server = new VisionTcpServer(config, workflow);
        server.start();
        try (Socket socket = new Socket("127.0.0.1", server.actualPort())) {
            OutputStream output = socket.getOutputStream();
            output.write("1/2605283500\n".getBytes(StandardCharsets.UTF_8));
            output.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            assertThat(reader.readLine()).isEqualTo("OK 1/2605283500");
            verify(workflow).acceptBarcode("1", "2605283500");

            try (Socket secondCamera = new Socket("127.0.0.1", server.actualPort())) {
                secondCamera.setSoTimeout(2000);
                secondCamera.getOutputStream().write("2/2605283500/3/NG/8\n".getBytes(StandardCharsets.UTF_8));
                BufferedReader secondReader = new BufferedReader(
                        new InputStreamReader(secondCamera.getInputStream(), StandardCharsets.UTF_8));
                assertThat(secondReader.readLine()).isEqualTo("OK 2/2605283500/3/NG/8");
                verify(workflow).acceptVisionResult("2", "2605283500", new VisionResult(3, false, 8));
                secondCamera.getOutputStream().write("2/2605283500/3/OK/8\n".getBytes(StandardCharsets.UTF_8));
                assertThat(secondReader.readLine()).startsWith("ERROR ");
                secondCamera.getOutputStream().write("2//1/NG/5\n2/1/NG/5\n2//3/OK/0\n"
                        .getBytes(StandardCharsets.UTF_8));
                assertThat(secondReader.readLine()).isEqualTo("OK 2//1/NG/5");
                assertThat(secondReader.readLine()).isEqualTo("OK 2/1/NG/5");
                assertThat(secondReader.readLine()).startsWith("ERROR ");
                verify(workflow, org.mockito.Mockito.times(2))
                        .acceptVisionResult("2", "", new VisionResult(1, false, 5));
            }

            output.write("bad-message\n".getBytes(StandardCharsets.UTF_8));
            output.flush();
            assertThat(reader.readLine()).startsWith("ERROR ");
        } finally {
            server.stop();
        }
        assertThat(server.isRunning()).isFalse();
    }

    @Test
    void 不带换行的数据包也会及时返回() throws Exception {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.VISION_HOST)).thenReturn("127.0.0.1");
        when(config.getInt(ConfigKeys.VISION_PORT)).thenReturn(0);
        PackagingWorkflowService workflow = mock(PackagingWorkflowService.class);
        VisionTcpServer server = new VisionTcpServer(config, workflow);
        server.start();
        try (Socket socket = new Socket("127.0.0.1", server.actualPort())) {
            socket.setSoTimeout(2000);
            OutputStream output = socket.getOutputStream();
            output.write("1/2607301628".getBytes(StandardCharsets.UTF_8));
            output.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            assertThat(reader.readLine()).isEqualTo("OK 1/2607301628");
            verify(workflow).acceptBarcode("1", "2607301628");
        } finally {
            server.stop();
        }
    }
}

