package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.scale.ContinuousScaleReader;
import com.hq.iol.device.scale.KxqyScaleDriver;
import com.hq.iol.device.scale.ScaleDeviceException;
import com.hq.iol.device.scale.ScaleProfile;
import com.hq.iol.device.scale.ScaleProtocolException;
import com.hq.iol.device.scale.ScaleReading;
import com.hq.iol.device.scale.ScaleTimeoutException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

@Service
public class IndexedScaleService {

    private final ConfigService config;
    private final ScaleRegistry scales;

    public IndexedScaleService(ConfigService config, ScaleRegistry scales) {
        this.config = config;
        this.scales = scales;
    }

    public BigDecimal readStableWeight(int index)
            throws IOException, ScaleProtocolException, ScaleTimeoutException, ScaleDeviceException {
        ScaleProfile profile = scales.get(index);
        try (KxqyScaleDriver scale = KxqyScaleDriver.open(profile)) {
            return scale.readStableReading(timeout()).value();
        } catch (ScaleTimeoutException e) {
            try (ContinuousScaleReader scale = ContinuousScaleReader.open(profile)) {
                return scale.readStableWeight(timeout());
            }
        }
    }

    public Optional<ScaleReading> zero(int index) throws IOException {
        ScaleProfile profile = scales.get(index);
        try (KxqyScaleDriver scale = KxqyScaleDriver.open(profile)) {
            try {
                scale.zero();
            } catch (IOException ex) {
                throw new IOException("置零发送阶段异常：" + ex.getMessage(), ex);
            }
            if (profile.address() == 0) {
                return Optional.empty();
            }
            try {
                return Optional.of(scale.readAfterAdjustment(timeout()));
            } catch (IOException | ScaleProtocolException | ScaleTimeoutException ex) {
                throw new IOException("置零发送队列已排空，回读失败：" + ex.getMessage(), ex);
            }
        }
    }

    private Duration timeout() {
        return Duration.ofMillis(config.getInt(ConfigKeys.SCALE_READ_TIMEOUT_MS));
    }
}
