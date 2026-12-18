package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.plc.PlcProfile;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.PlcService;
import com.hq.iol.service.PrintService;
import com.hq.iol.service.IndexedScaleService;
import com.hq.iol.service.VariableService;
import com.hq.iol.ui.UiLogService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PackagingWorkflowServiceTest {

    @Test
    void PLC测试按实时配方使用上传编号且其他模板参数固定并不入库() throws Exception {
        ConfigService config = mock(ConfigService.class);
        ProductionRepository production = mock(ProductionRepository.class);
        VisionExceptionRepository exceptions = mock(VisionExceptionRepository.class);
        PlcService plc = mock(PlcService.class);
        LaserService laser = mock(LaserService.class);
        PrintService print = mock(PrintService.class);
        IndexedScaleService scale = mock(IndexedScaleService.class);
        var workflow = new PackagingWorkflowService(config, production, laser, print, scale, plc,
                mock(VariableService.class), mock(UiLogService.class), exceptions, Runnable::run);
        // Select the mode with the PLC offline, then drive polls synchronously.
        when(plc.profile()).thenReturn(new PlcProfile("127.0.0.1", 502, 1, 2000, false));
        workflow.start();
        assertThat(workflow.isPlcTestMode()).isTrue();
        workflow.stop();
        initializeIdle(workflow, plc);
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{1});
        workflow.acceptBarcode("2", "camera-code");
        refreshFromPlc(workflow, plc, "0");
        assertThat(workflow.currentProduct()).hasValueSatisfying(product ->
                assertThat(product.serialNo()).isEqualTo("0"));
        requestAndConfirm(workflow, plc, 104, 1);
        refreshFromPlc(workflow, plc, "0");
        refreshFromPlc(workflow, plc, "987654");
        requestAndConfirm(workflow, plc, 104, 1);
        requestVisualResult(workflow, plc, "9999", 100);
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{1});
        when(plc.readHoldingRegisters(218, 1)).thenReturn(new int[]{0});
        poll(workflow);
        poll(workflow);
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{0});

        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        requestAndConfirm(workflow, plc, 105, 1);
        String nextSerial = "18446744073709551615";
        refreshFromPlc(workflow, plc, nextSerial);
        requestAndConfirm(workflow, plc, 104, 1);
        requestAndConfirm(workflow, plc, 105, 1);
        when(scale.readStableWeight(1)).thenReturn(new BigDecimal("1.25"));
        requestAndConfirm(workflow, plc, 101, 2);

        var inputs = ArgumentCaptor.<java.util.Map<String, String>>captor();
        var fixedTime = LocalDate.of(2026, 1, 1).atStartOfDay();
        verify(laser, times(2)).markEzd(eq("R1-正面"), inputs.capture());
        assertThat(inputs.getAllValues().get(0)).containsEntry("lotNo", "0").containsEntry("serialNo", "0");
        assertThat(inputs.getValue()).containsEntry("lotNo", "987654").containsEntry("serialNo", "987654");
        var printInputs = ArgumentCaptor.<java.util.Map<String, String>>captor();
        verify(print, times(2)).printForPackaging(eq(2), printInputs.capture(), eq(fixedTime));
        var fixed = java.util.Map.of("diNo", "06912345678902", "productionDate", "2026-01-01",
                "expiryDate", "2030-12-31", "power", "+20.0D");
        assertThat(printInputs.getAllValues().get(0)).containsAllEntriesOf(fixed).containsEntry("serialNo", "987654");
        assertThat(printInputs.getValue()).containsAllEntriesOf(fixed).containsEntry("serialNo", nextSerial)
                .doesNotContainKey("lotNo");
        verify(laser).markEzd("R2-正面", printInputs.getValue());
        verify(plc, times(4)).writeSingleRegister(210, 1);
        verify(plc).writeSingleRegister(205, 1);
        verify(plc).writeSingleRegister(218, 1);
        verify(plc).writeReal(212, new BigDecimal("1.25"));
        assertThat(workflow.pendingBarcodes()).isEmpty();
        verifyNoInteractions(production, exceptions);
    }

    @Test
    void 晶体等三步视觉结果齐全后按实际检测结果和三台秤重量保存() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        LaserService laser = mock(LaserService.class);
        PrintService print = mock(PrintService.class);
        IndexedScaleService scale = mock(IndexedScaleService.class);
        when(scale.readStableWeight(1)).thenReturn(new BigDecimal("1.1"));
        when(scale.readStableWeight(2)).thenReturn(new BigDecimal("2.2"));
        when(scale.readStableWeight(3)).thenReturn(new BigDecimal("3.3"));
        PlcService plc = mock(PlcService.class);
        ConfigService config = mock(ConfigService.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(config, production, laser, print, scale,
                plc, mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);

        workflow.acceptBarcode("1", product.serialNo());
        ProductContext next = lens("2605283501");
        workflow.acceptBarcode("1", next.serialNo());
        var originalQueue = workflow.pendingBarcodes();
        assertThat(originalQueue).containsExactly(
                new PackagingWorkflowService.PendingBarcode("1", product.serialNo()),
                new PackagingWorkflowService.PendingBarcode("1", next.serialNo()));
        workflow.acceptVisionResult("vision", product.serialNo(), new VisionResult(2, false, 4));
        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.pendingBarcodes())
                .containsExactly(new PackagingWorkflowService.PendingBarcode("1", next.serialNo()));
        assertThat(originalQueue).hasSize(2);
        requestAndConfirm(workflow, plc, 104, 1);
        requestAndConfirm(workflow, plc, 104, 2);
        verify(laser).markEzd(eq("R2-正面"), anyMap());
        verify(laser).markEzd(eq("R2-侧面"), anyMap());
        verify(laser, org.mockito.Mockito.times(2)).markEzd(anyString(), anyMap());
        requestAndConfirm(workflow, plc, 105, 1);

        requestAndConfirm(workflow, plc, 101, 2);
        requestAndConfirm(workflow, plc, 102, 2);
        requestAndConfirm(workflow, plc, 103, 2);
        when(production.findLens("1", next.serialNo())).thenReturn(next);
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.pendingBarcodes()).isEmpty();
        assertThat(workflow.currentProduct()).contains(next);
        assertThat(workflow.weights()).isEmpty();
        assertThat(workflow.isCompleted()).isFalse();

        workflow.acceptVisionResult("vision", "", new VisionResult(1, true, 0));
        ProductContext third = lens("2605283502");
        when(production.findLens("1", third.serialNo())).thenReturn(third);
        scanAndRefresh(workflow, plc, third.serialNo());
        workflow.acceptVisionResult("vision", product.serialNo(), new VisionResult(3, false, 8));
        workflow.acceptVisionResult("vision", product.serialNo(), new VisionResult(3, false, 8));

        verify(production).saveLensResults(product, new BigDecimal("1.1"), new BigDecimal("2.2"),
                new BigDecimal("3.3"), false, true, false, 4);
        verify(scale).readStableWeight(1);
        verify(scale).readStableWeight(2);
        verify(scale).readStableWeight(3);
        var weightWrites = inOrder(plc);
        weightWrites.verify(plc).writeReal(212, new BigDecimal("1.1"));
        weightWrites.verify(plc).writeSingleRegister(202, 2);
        weightWrites.verify(plc).writeReal(214, new BigDecimal("2.2"));
        weightWrites.verify(plc).writeSingleRegister(203, 2);
        weightWrites.verify(plc).writeReal(216, new BigDecimal("3.3"));
        weightWrites.verify(plc).writeSingleRegister(204, 2);
        verify(plc).writeSingleRegister(208, 1);
        verify(plc).writeSingleRegister(208, 2);
        verify(plc).writeSingleRegister(209, 1);
        assertThat(workflow.currentProduct()).contains(third);
        assertThat(workflow.isCompleted()).isFalse();
        assertThat(workflow.stage()).isEqualTo("晶体已载入，等待打标");
        workflow.stop();
    }

    @Test
    void 三台秤分别按编号执行置零() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        IndexedScaleService scale = mock(IndexedScaleService.class);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), mock(PrintService.class), scale, plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 101, 1);
        requestAndConfirm(workflow, plc, 102, 1);
        requestAndConfirm(workflow, plc, 103, 1);

        verify(scale).zero(1);
        verify(scale).zero(2);
        verify(scale).zero(3);
        verify(plc).writeSingleRegister(202, 1);
        verify(plc).writeSingleRegister(203, 1);
        verify(plc).writeSingleRegister(204, 1);
        workflow.stop();
    }

    @Test
    void 刷新后无条码推入前NG只写上一件的视觉结果() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        scanAndRefresh(workflow, plc, product.serialNo());

        assertThatThrownBy(() ->
                workflow.acceptVisionResult("vision", "", new VisionResult(1, false, 5)))
                .hasMessageContaining("没有可关联的刷新前晶体");
        ProductContext next = lens("2605283501");
        when(production.findLens("2", next.serialNo())).thenReturn(next);
        workflow.acceptBarcode("2", next.serialNo());
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.currentProduct()).contains(next);
        assertThatThrownBy(() ->
                workflow.acceptVisionResult("vision", "", new VisionResult(2, true, 0)))
                .hasMessageContaining("只有推入前");
        assertThatThrownBy(() ->
                workflow.acceptVisionResult("vision", "unrelated", new VisionResult(1, true, 0)))
                .hasMessageContaining("请先上传");

        clearInvocations(plc);
        workflow.acceptVisionResult("vision", product.serialNo(), new VisionResult(2, true, 0));
        workflow.acceptVisionResult("vision", "", new VisionResult(1, false, 5));
        workflow.acceptVisionResult("vision", "", new VisionResult(1, false, 5));

        verify(production).saveVisionResult(product, true, false, null, 5);
        verifyNoInteractions(plc);
        assertThat(workflow.currentProduct()).contains(next);
        assertThat(workflow.isCompleted()).isFalse();
        assertThat(workflow.weights()).isEmpty();
    }

    @Test
    void 刷新前收到推入前NG时正常应答PLC后只保存视觉() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        workflow.acceptBarcode("1", product.serialNo());
        workflow.acceptVisionResult("vision", product.serialNo(), new VisionResult(1, false, 6));

        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 106, 1);

        var order = inOrder(plc, production);
        order.verify(plc).writeSingleRegister(210, 1);
        order.verify(production).saveVisionResult(product, null, false, null, 6);
        order.verify(plc).writeSingleRegister(106, 0);
        verify(plc, never()).writeSingleRegister(210, 3);
        assertThat(workflow.currentProduct()).contains(product);
        assertThat(workflow.isCompleted()).isTrue();
    }

    @Test
    void 视觉入库失败不影响刷新通信且可用重复视觉报文重试() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        doThrow(new IllegalStateException("保存暂时失败")).doNothing()
                .when(production).saveVisionResult(product, null, false, null, 5);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        workflow.acceptBarcode("1", product.serialNo());
        VisionResult ng = new VisionResult(1, false, 5);
        workflow.acceptVisionResult("vision", product.serialNo(), ng);
        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 106, 1);

        verify(plc).writeSingleRegister(210, 1);
        verify(plc, never()).writeSingleRegister(210, 3);
        assertThat(workflow.lastError()).contains("保存暂时失败");
        assertThat(workflow.isCompleted()).isFalse();

        clearInvocations(plc);
        workflow.acceptVisionResult("vision", product.serialNo(), ng);
        verify(production, times(2)).saveVisionResult(product, null, false, null, 5);
        verifyNoInteractions(plc);
        assertThat(workflow.isCompleted()).isTrue();
    }

    @Test
    void 植入器按批号累计视觉结果并在PLC完工时写库一次() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = new ProductContext(ProductContext.Kind.INJECTOR, "1", "2408121", "GT20 BO", "",
                "0697589761602", LocalDate.of(2024, 8, 14), LocalDate.of(2027, 8, 13), null, 100);
        when(production.findInjector("1", "2408121")).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), mock(PrintService.class), mock(IndexedScaleService.class), plc, mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);

        initializeIdle(workflow, plc);
        workflow.acceptBarcode("2", "queued-lens");
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{1});
        refreshFromPlc(workflow, plc, "2408121");
        requestAndConfirm(workflow, plc, 104, 1);
        verify(production, never()).saveInjectorResult(any(), anyInt(), anyInt());
        assertThat(workflow.isCompleted()).isFalse();
        assertThat(workflow.pendingBarcodes()).hasSize(1);

        requestVisualResult(workflow, plc, "2408121", 100);
        refreshFromPlc(workflow, plc, "2408121");
        requestVisualResult(workflow, plc, "2408121", 100);
        requestVisualResult(workflow, plc, "2408122", 100);
        verify(plc).writeSingleRegister(205, 2);
        refreshFromPlc(workflow, plc, "2408122");
        assertThat(workflow.currentProduct()).contains(product);
        verify(production, never()).findInjector("1", "2408122");
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        refreshFromPlc(workflow, plc, "2408122");
        assertThat(workflow.currentProduct()).contains(product);
        assertThat(workflow.pendingBarcodes()).hasSize(1);
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{1});

        when(plc.readSerialNo(112)).thenReturn("2408121");
        when(plc.readHoldingRegisters(107, 1)).thenReturn(new int[]{42});
        when(plc.readHoldingRegisters(205, 1)).thenReturn(new int[]{0});
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{1});
        when(plc.readHoldingRegisters(218, 1)).thenReturn(new int[]{0}, new int[]{1}, new int[]{0});
        poll(workflow);
        verify(production, never()).saveInjectorResult(any(), anyInt(), anyInt());
        poll(workflow);
        when(plc.readHoldingRegisters(107, 1)).thenReturn(new int[]{0});
        poll(workflow);
        poll(workflow);
        poll(workflow);
        var order = inOrder(production, plc);
        order.verify(production).saveInjectorResult(product, 2, 1);
        order.verify(plc).writeSingleRegister(218, 1);
        order.verify(plc).writeSingleRegister(116, 0);
        verify(production).saveInjectorResult(product, 2, 1);
        assertThat(workflow.isCompleted()).isTrue();
        workflow.stop();
    }

    @Test
    void 植入器完工写库失败后再试三次并保留订单供重发() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = new ProductContext(ProductContext.Kind.INJECTOR, "1", "2408121", "GT20 BO", "",
                "0697589761602", LocalDate.of(2024, 8, 14), LocalDate.of(2027, 8, 13), null, 100);
        when(production.findInjector("1", "2408121")).thenReturn(product);
        var error = new IllegalStateException("数据库不可用");
        doThrow(error, error, error, error).doNothing().when(production).saveInjectorResult(product, 1, 0);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        initializeIdle(workflow, plc);
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{1});
        refreshFromPlc(workflow, plc, "2408121");
        requestVisualResult(workflow, plc, "2408121", 100);
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{1});
        when(plc.readHoldingRegisters(218, 1)).thenReturn(new int[]{0});
        poll(workflow);
        poll(workflow);
        verify(production, times(4)).saveInjectorResult(product, 1, 0);
        verify(plc).writeSingleRegister(218, 2);
        assertThat(workflow.isCompleted()).isFalse();
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{0});
        poll(workflow);
        when(plc.readHoldingRegisters(116, 1)).thenReturn(new int[]{1});
        poll(workflow);
        verify(production, times(5)).saveInjectorResult(product, 1, 0);
        verify(plc).writeSingleRegister(218, 1);
        assertThat(workflow.isCompleted()).isTrue();
    }

    @Test
    void 上游历史视觉字段不参与PLC刷新应答或代替新视觉报文() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = new ProductContext(ProductContext.Kind.LENS, "1", "2605283500", "PCA81", "+22.0D",
                "06975897610400", LocalDate.of(2026, 6, 27), LocalDate.of(2031, 6, 26),
                BigDecimal.ONE, 0, false, true);
        when(production.findLens("1", "2605283500")).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), mock(PrintService.class), mock(IndexedScaleService.class), plc, mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);

        scanAndRefresh(workflow, plc, "2605283500");
        verify(production, never()).saveVisionResult(product, false, true, false, 6);
        verify(plc).writeSingleRegister(210, 1);
        assertThat(workflow.currentProduct()).contains(product);
        assertThat(workflow.isCompleted()).isFalse();
        workflow.stop();
    }

    @Test
    void 激光结果位清零前只打标一次且不清命令位() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        LaserService laser = mock(LaserService.class);
        PlcService plc = mock(PlcService.class);
        when(plc.profile()).thenReturn(new PlcProfile("127.0.0.1", 502, 1, 2000, true));
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                laser, mock(PrintService.class), mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        scanAndRefresh(workflow, plc, product.serialNo());
        command(plc, 104, 1);
        org.mockito.Mockito.clearInvocations(plc);

        poll(workflow);
        when(plc.readHoldingRegisters(208, 1)).thenReturn(new int[]{1});
        poll(workflow);
        poll(workflow);
        verify(plc, never()).writeSingleRegister(104, 0);
        when(plc.readHoldingRegisters(208, 1)).thenReturn(new int[]{0});
        poll(workflow);

        var order = inOrder(plc, laser);
        order.verify(plc).readHoldingRegisters(100, 1);
        order.verify(plc).readHoldingRegisters(101, 6);
        order.verify(laser).markEzd(anyString(), anyMap());
        order.verify(plc).writeSingleRegister(208, 1);
        order.verify(plc).writeSingleRegister(104, 0);
        verify(plc, never()).writeSingleRegister(100, 0);
        verify(laser).markEzd(anyString(), anyMap());
        workflow.stop();
    }

    @Test
    void 激光等待时仍可处理称重和标签打印的PLC握手() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        LaserService laser = mock(LaserService.class);
        PrintService print = mock(PrintService.class);
        IndexedScaleService scale = mock(IndexedScaleService.class);
        CountDownLatch laserStarted = new CountDownLatch(1);
        CountDownLatch finishLaser = new CountDownLatch(1);
        doAnswer(call -> {
            laserStarted.countDown();
            assertThat(finishLaser.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(laser).markEzd(anyString(), anyMap());
        BigDecimal weight = new BigDecimal("3.12");
        when(scale.readStableWeight(1)).thenReturn(weight);

        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                laser, print, scale, plc, mock(VariableService.class), mock(UiLogService.class), null);
        try {
            scanAndRefresh(workflow, plc, product.serialNo());
            command(plc, 104, 1);
            poll(workflow);
            assertThat(laserStarted.await(2, TimeUnit.SECONDS)).isTrue();

            int[] commands = {2, 0, 0, 1, 1, 0};
            when(plc.readHoldingRegisters(101, 6)).thenAnswer(call -> commands.clone());
            when(plc.readHoldingRegisters(202, 1)).thenReturn(new int[]{0});
            when(plc.readHoldingRegisters(209, 1)).thenReturn(new int[]{0});
            doAnswer(call -> {
                int address = call.getArgument(0);
                if (address == 101 || address == 105) {
                    commands[address - 101] = 0;
                }
                return null;
            }).when(plc).writeSingleRegister(anyInt(), eq(0));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while ((commands[0] != 0 || commands[4] != 0) && System.nanoTime() < deadline) {
                poll(workflow);
                Thread.sleep(10);
            }

            verify(plc).writeReal(212, weight);
            verify(plc).writeSingleRegister(202, 2);
            verify(plc).writeSingleRegister(209, 1);
            verify(plc).writeSingleRegister(101, 0);
            verify(plc).writeSingleRegister(105, 0);
            verify(plc, never()).writeSingleRegister(208, 1);
            verify(laser).markEzd(anyString(), anyMap());
            verify(scale).readStableWeight(1);
            verify(print).printForPackaging(eq(2), anyMap());
        } finally {
            finishLaser.countDown();
            workflow.close();
        }
    }

    @Test
    void 标签打印结果位清零前只打印一次且不清命令位() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PrintService print = mock(PrintService.class);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), print, mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        scanAndRefresh(workflow, plc, product.serialNo());
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{5});
        command(plc, 105, 1);
        org.mockito.Mockito.clearInvocations(plc);

        poll(workflow);
        when(plc.readHoldingRegisters(209, 1)).thenReturn(new int[]{1});
        poll(workflow);
        poll(workflow);
        verify(plc, never()).writeSingleRegister(105, 0);
        when(plc.readHoldingRegisters(209, 1)).thenReturn(new int[]{0});
        poll(workflow);

        var order = inOrder(plc, print);
        order.verify(plc).readHoldingRegisters(100, 1);
        order.verify(plc).readHoldingRegisters(101, 6);
        order.verify(print).printForPackaging(eq(5), anyMap());
        order.verify(plc).writeSingleRegister(209, 1);
        order.verify(plc).writeSingleRegister(105, 0);
        verify(plc, never()).writeSingleRegister(100, 0);
        verify(print).printForPackaging(eq(5), anyMap());
        workflow.stop();
    }

    @Test
    void 配方为空或打标失败时不执行或保留待处理点位() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        LaserService laser = mock(LaserService.class);
        PlcService plc = mock(PlcService.class);
        when(plc.profile()).thenReturn(new PlcProfile("127.0.0.1", 502, 1, 2000, true));
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{0});
        when(plc.readHoldingRegisters(101, 6)).thenReturn(new int[]{0, 0, 0, 1, 0, 0});
        PackagingWorkflowService waiting = new PackagingWorkflowService(mock(ConfigService.class), production,
                laser, mock(PrintService.class), mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        scanAndRefresh(waiting, plc, product.serialNo());
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{0});
        when(plc.readHoldingRegisters(101, 6)).thenReturn(new int[]{0, 0, 0, 1, 0, 0});

        poll(waiting);

        verify(laser, never()).markEzd(anyString(), anyMap());
        verify(plc, never()).writeSingleRegister(104, 0);
        verify(plc, never()).writeSingleRegister(100, 0);
        waiting.stop();

        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        doThrow(new java.io.IOException("mark failed")).when(laser).markEzd(anyString(), anyMap());
        PackagingWorkflowService failing = new PackagingWorkflowService(mock(ConfigService.class), production,
                laser, mock(PrintService.class), mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        scanAndRefresh(failing, plc, product.serialNo());
        command(plc, 104, 1);
        poll(failing);
        poll(failing);
        verify(laser).markEzd(anyString(), anyMap());
        verify(plc, never()).writeSingleRegister(104, 0);
        verify(plc, never()).writeSingleRegister(100, 0);
        assertThat(failing.lastError()).contains("mark failed");
        failing.stop();
    }

    @Test
    void 刷新按扫码顺序查库并回写实际结果() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext first = lens();
        ProductContext second = lens("2605283501");
        when(production.findLens("1", first.serialNo())).thenReturn(first);
        when(production.findLens("2", second.serialNo())).thenReturn(second);
        when(production.findLens("2", "db-error")).thenThrow(new IllegalStateException("数据库不可用"));
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);

        workflow.acceptBarcode("1", first.serialNo());
        workflow.acceptBarcode("1", "unknown");
        workflow.acceptBarcode("2", second.serialNo());
        workflow.acceptBarcode("2", "db-error");
        verifyNoInteractions(production);
        assertThat(workflow.currentProduct()).isEmpty();

        initializeIdle(workflow, plc);
        command(plc, 106, 2);
        poll(workflow);
        verifyNoInteractions(production);
        verify(plc, never()).writeSingleRegister(eq(210), org.mockito.ArgumentMatchers.anyInt());

        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.currentProduct()).contains(first);
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.currentProduct()).contains(first);
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.currentProduct()).contains(second);
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.lastError()).contains("数据库不可用");
        requestAndConfirm(workflow, plc, 106, 1);
        assertThat(workflow.lastError()).contains("PLC 未提供待刷新的产品序列号");

        var order = inOrder(production, plc);
        order.verify(production).findLens("1", first.serialNo());
        order.verify(plc).writeSingleRegister(210, 1);
        order.verify(plc).writeSingleRegister(106, 0);
        order.verify(production).findLens("1", "unknown");
        order.verify(plc).writeSingleRegister(210, 2);
        order.verify(plc).writeSingleRegister(106, 0);
        order.verify(production).findLens("2", second.serialNo());
        order.verify(plc).writeSingleRegister(210, 1);
        order.verify(plc).writeSingleRegister(106, 0);
        order.verify(production).findLens("2", "db-error");
        order.verify(plc, times(2)).writeSingleRegister(210, 3);
        verify(plc, times(5)).writeSingleRegister(106, 0);
    }

    @Test
    void 刷新应答失败重试时不取下一条条码() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        doThrow(new java.io.IOException("write failed")).doNothing().when(plc).writeSingleRegister(106, 0);
        PackagingWorkflowService workflow = workflow(production, plc);
        workflow.acceptBarcode("1", product.serialNo());
        workflow.acceptBarcode("1", "next");
        initializeIdle(workflow, plc);
        command(plc, 106, 1);
        poll(workflow);
        when(plc.readHoldingRegisters(210, 1)).thenReturn(new int[]{1});
        poll(workflow);
        verify(plc, never()).writeSingleRegister(106, 0);
        when(plc.readHoldingRegisters(210, 1)).thenReturn(new int[]{0});
        poll(workflow);
        poll(workflow);

        verify(production).findLens("1", product.serialNo());
        verify(production, never()).findLens("1", "next");
        verify(plc, times(2)).writeSingleRegister(106, 0);
        assertThat(workflow.currentProduct()).contains(product);
        command(plc, 106, 1);
        poll(workflow);
        verify(production).findLens("1", "next");
        verify(plc).writeSingleRegister(210, 2);
    }

    @Test
    void 打印故障只执行一次且打印机空闲状态不能确认该故障() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PrintService print = mock(PrintService.class);
        doThrow(new java.io.IOException("print failed")).when(print).printForPackaging(anyInt(), anyMap());
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), print, mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        scanAndRefresh(workflow, plc, product.serialNo());
        command(plc, 105, 1);
        when(plc.readHoldingRegisters(209, 1)).thenReturn(new int[]{5}, new int[]{2}, new int[]{5}, new int[]{0});

        poll(workflow);
        poll(workflow);
        poll(workflow);
        verify(plc, never()).writeSingleRegister(105, 0);
        poll(workflow);

        verify(print).printForPackaging(anyInt(), anyMap());
        var order = inOrder(plc);
        order.verify(plc).writeSingleRegister(209, 2);
        order.verify(plc).writeSingleRegister(105, 0);
    }

    @Test
    void 启动时已有非零命令须先读到归零() throws Exception {
        PlcService plc = mock(PlcService.class);
        ProductionRepository production = mock(ProductionRepository.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        workflow.acceptBarcode("1", product.serialNo());
        when(plc.profile()).thenReturn(new PlcProfile("127.0.0.1", 502, 1, 2000, true));
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        command(plc, 106, 1);
        poll(workflow);
        poll(workflow);
        verifyNoInteractions(production);

        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 106, 1);
        verify(production).findLens("1", product.serialNo());
    }

    @Test
    void 称重结果写入失败只重试状态不会重读或重写重量() throws Exception {
        PlcService plc = mock(PlcService.class);
        IndexedScaleService scale = mock(IndexedScaleService.class);
        BigDecimal weight = new BigDecimal("3.12");
        when(scale.readStableWeight(1)).thenReturn(weight);
        doThrow(new java.io.IOException("write failed")).doNothing().when(plc).writeSingleRegister(202, 2);
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class),
                mock(ProductionRepository.class), mock(LaserService.class), mock(PrintService.class), scale,
                plc, mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
        initializeIdle(workflow, plc);
        command(plc, 101, 2);
        poll(workflow);
        poll(workflow);
        verify(plc, never()).writeSingleRegister(101, 0);
        poll(workflow);
        verify(scale).readStableWeight(1);
        verify(plc).writeReal(212, weight);
        verify(plc, times(2)).writeSingleRegister(202, 2);
        verify(plc).writeSingleRegister(101, 0);
    }

    @Test
    void PLC刷新只查库且100保存全部合格并按双方点位清零() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        initializeIdle(workflow, plc);
        refreshFromPlc(workflow, plc, product.serialNo());

        verify(production).findLens("1", product.serialNo());
        verifyNoMoreInteractions(production);
        verify(plc).writeSingleRegister(210, 1);

        requestVisualResult(workflow, plc, product.serialNo(), 100);

        verify(production).saveVisionResult(product, true, true, true, 0);
        verify(plc).writeSingleRegister(205, 1);
        verify(plc).writeSingleRegister(107, 0);
        verify(plc).writeMultipleRegisters(112, new int[4]);
        verify(plc).writeSingleRegister(106, 0);
        verify(plc).writeMultipleRegisters(108, new int[4]);
    }

    @Test
    void 多个在制序列号按结果码保存视觉步骤且未检测为Null() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext secondary = lens("2605283501");
        ProductContext beforePush = lens("2605283502");
        ProductContext finished = lens("2605283503");
        for (ProductContext product : new ProductContext[]{secondary, beforePush, finished}) {
            when(production.findLens("1", product.serialNo())).thenReturn(product);
        }
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        initializeIdle(workflow, plc);
        refreshFromPlc(workflow, plc, secondary.serialNo());
        refreshFromPlc(workflow, plc, beforePush.serialNo());
        refreshFromPlc(workflow, plc, finished.serialNo());

        requestVisualResult(workflow, plc, finished.serialNo(), 8);
        requestVisualResult(workflow, plc, secondary.serialNo(), 4);
        requestVisualResult(workflow, plc, beforePush.serialNo(), 6);

        verify(production).saveVisionResult(secondary, false, null, null, 4);
        verify(production).saveVisionResult(beforePush, true, false, null, 6);
        verify(production).saveVisionResult(finished, true, true, false, 8);
    }

    @Test
    void 视觉超时写入异常列表且迟到结果返回失败不写MES() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        ConfigService config = mock(ConfigService.class);
        when(config.getInt(ConfigKeys.VISION_NG_TIMEOUT_SECONDS)).thenReturn(1);
        VisionExceptionRepository exceptions = mock(VisionExceptionRepository.class);
        PackagingWorkflowService workflow = new PackagingWorkflowService(config, production, mock(LaserService.class),
                mock(PrintService.class), mock(IndexedScaleService.class), plc, mock(VariableService.class),
                mock(UiLogService.class), exceptions, Runnable::run);
        initializeIdle(workflow, plc);
        refreshFromPlc(workflow, plc, product.serialNo());

        workflow.expireVisualTimeouts(System.currentTimeMillis() + 1500);
        requestVisualResult(workflow, plc, product.serialNo(), 100);

        verify(exceptions).recordTimeout(eq(product.serialNo()), anyLong(), anyLong(), eq(1));
        verify(production, never()).saveVisionResult(any(), any(), any(), any(), anyInt());
        verify(production, never()).saveLensResults(any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(plc).writeSingleRegister(205, 2);
    }

    @Test
    void 重启后从SQLite恢复等待中的序列号() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        PlcService plc = mock(PlcService.class);
        VisionExceptionRepository exceptions = mock(VisionExceptionRepository.class);
        long now = System.currentTimeMillis();
        when(exceptions.findPending()).thenReturn(java.util.List.of(
                new PendingVision(product.serialNo(), now, now + 60000, 60)));
        PackagingWorkflowService workflow = new PackagingWorkflowService(mock(ConfigService.class), production,
                mock(LaserService.class), mock(PrintService.class), mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), exceptions, Runnable::run);

        workflow.restorePendingVisualResults();
        initializeIdle(workflow, plc);
        requestVisualResult(workflow, plc, product.serialNo(), 100);

        assertThat(workflow.currentProduct()).contains(product);
        verify(production).saveVisionResult(product, true, true, true, 0);
        verify(exceptions).removePending(product.serialNo());
    }

    @Test
    void MES写入失败返回失败结果() throws Exception {
        ProductionRepository production = mock(ProductionRepository.class);
        ProductContext product = lens();
        when(production.findLens("1", product.serialNo())).thenReturn(product);
        doThrow(new IllegalStateException("MES 不可用")).when(production)
                .saveVisionResult(product, true, true, true, 0);
        PlcService plc = mock(PlcService.class);
        PackagingWorkflowService workflow = workflow(production, plc);
        initializeIdle(workflow, plc);
        refreshFromPlc(workflow, plc, product.serialNo());

        requestVisualResult(workflow, plc, product.serialNo(), 100);

        verify(plc).writeSingleRegister(205, 2);
        assertThat(workflow.lastError()).contains("MES 不可用");
    }

    private static void refreshFromPlc(PackagingWorkflowService workflow, PlcService plc, String serialNo)
            throws Exception {
        when(plc.readSerialNo(108)).thenReturn(serialNo);
        requestAndConfirm(workflow, plc, 106, 1);
    }

    private static void requestVisualResult(PackagingWorkflowService workflow, PlcService plc, String serialNo,
                                            int result) throws Exception {
        when(plc.readSerialNo(112)).thenReturn(serialNo);
        when(plc.readHoldingRegisters(107, 1)).thenReturn(new int[]{result});
        when(plc.readHoldingRegisters(205, 1)).thenReturn(new int[]{0});
        poll(workflow);
        poll(workflow);
        when(plc.readHoldingRegisters(107, 1)).thenReturn(new int[]{0});
    }

    private static PackagingWorkflowService workflow(ProductionRepository production, PlcService plc) {
        return new PackagingWorkflowService(mock(ConfigService.class), production, mock(LaserService.class),
                mock(PrintService.class), mock(IndexedScaleService.class), plc,
                mock(VariableService.class), mock(UiLogService.class), null, Runnable::run);
    }

    private static void scanAndRefresh(PackagingWorkflowService workflow, PlcService plc, String code) throws Exception {
        workflow.acceptBarcode("1", code);
        initializeIdle(workflow, plc);
        requestAndConfirm(workflow, plc, 106, 1);
    }

    private static void initializeIdle(PackagingWorkflowService workflow, PlcService plc) throws Exception {
        when(plc.profile()).thenReturn(new PlcProfile("127.0.0.1", 502, 1, 2000, true));
        when(plc.readHoldingRegisters(100, 1)).thenReturn(new int[]{2});
        when(plc.readHoldingRegisters(101, 6)).thenReturn(new int[6]);
        poll(workflow);
    }

    private static void command(PlcService plc, int address, int value) throws Exception {
        int[] commands = new int[6];
        commands[address - 101] = value;
        when(plc.readHoldingRegisters(101, 6)).thenReturn(commands);
        int resultAddress = new int[]{202, 203, 204, 208, 209, 210}[address - 101];
        when(plc.readHoldingRegisters(resultAddress, 1)).thenReturn(new int[]{0});
    }

    private static void requestAndConfirm(PackagingWorkflowService workflow, PlcService plc, int address, int value)
            throws Exception {
        command(plc, address, value);
        poll(workflow);
        poll(workflow);
        command(plc, address, 0);
    }

    private static void poll(PackagingWorkflowService workflow) throws Exception {
        var method = PackagingWorkflowService.class.getDeclaredMethod("pollSafely");
        method.setAccessible(true);
        method.invoke(workflow);
    }

    private static ProductContext lens() {
        return lens("2605283500");
    }

    private static ProductContext lens(String serialNo) {
        return new ProductContext(ProductContext.Kind.LENS, "1", serialNo, "PCA81", "+22.0D",
                "06975897610400", LocalDate.of(2026, 6, 27), LocalDate.of(2031, 6, 26),
                new BigDecimal("1.25"), 0);
    }
}
