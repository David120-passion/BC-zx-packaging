package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.plc.PlcProfile;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlcServiceTest {

    @Test
    void 读取汇川连接配置并限制未启用读写() {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.PLC_HOST)).thenReturn(" 192.168.1.88 ");
        when(config.get(ConfigKeys.PLC_ENABLED)).thenReturn("false");
        when(config.getInt(ConfigKeys.PLC_PORT)).thenReturn(502);
        when(config.getInt(ConfigKeys.PLC_UNIT_ID)).thenReturn(1);
        when(config.getInt(ConfigKeys.PLC_TIMEOUT_MS)).thenReturn(2000);
        PlcService service = new PlcService(config, mock(Vertx.class));

        PlcProfile profile = service.profile();
        assertThat(profile.host()).isEqualTo("192.168.1.88");
        assertThat(profile.port()).isEqualTo(502);
        assertThat(profile.unitId()).isEqualTo(1);
        assertThat(profile.timeoutMs()).isEqualTo(2000);
        assertThat(profile.enabled()).isFalse();
        assertThatThrownBy(() -> service.readCoils(0, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未启用");
    }

    @Test
    void 重量乘以100后按有符号INT16写入并支持负数() {
        assertThat(PlcService.scaledWeightRegisters(new BigDecimal("12.34"))).containsExactly(1234);
        assertThat(PlcService.scaledWeightRegisters(new BigDecimal("-2.56"))).containsExactly(0xFF00);
        assertThat(PlcService.scaledWeightRegisters(new BigDecimal("1.235"))).containsExactly(124);
        assertThat(PlcService.scaledWeightRegisters(new BigDecimal("327.67"))).containsExactly(32767);
        assertThat(PlcService.scaledWeightRegisters(new BigDecimal("-327.68"))).containsExactly(0x8000);
        assertThatThrownBy(() -> PlcService.scaledWeightRegisters(new BigDecimal("327.68")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlcService.scaledWeightRegisters(new BigDecimal("-327.69")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 重量按IEEE754REAL低字在前写两个寄存器并支持负数() {
        assertThat(PlcService.realRegisters(new BigDecimal("12.34")))
                .containsExactly(0x70A4, 0x4145);
        assertThat(PlcService.realRegisters(new BigDecimal("-2.56")))
                .containsExactly(0xD70A, 0xC023);
        assertThatThrownBy(() -> PlcService.realRegisters(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlcService.realRegisters(new BigDecimal("1E1000")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 序列号按四个连续寄存器读取且不受有符号INT限制() {
        assertThat(PlcService.serialNo(new int[]{0x78AC, 0x9B49, 0, 0})).isEqualTo("2605283500");
        assertThat(PlcService.serialNo(new int[]{0, 0, 0, 0})).isEqualTo("0");
        assertThatThrownBy(() -> PlcService.serialNo(new int[]{1, 2}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 重量按大端IEEE754转换为四个寄存器() {
        assertThat(PlcService.doubleRegisters(12.5)).containsExactly(0x4029, 0, 0, 0);
        assertThat(PlcService.doubleRegisters(0)).containsExactly(0, 0, 0, 0);
        assertThatThrownBy(() -> PlcService.doubleRegisters(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

