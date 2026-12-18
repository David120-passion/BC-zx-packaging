package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.scale.ContinuousScaleReader;
import com.hq.iol.device.scale.ScaleDeviceException;
import com.hq.iol.device.scale.ScaleProfile;
import com.hq.iol.device.scale.ScaleProtocolException;
import com.hq.iol.device.scale.ScaleReading;
import com.hq.iol.device.scale.ScaleTimeoutException;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

@Primary
@Service
public class UiScaleService extends ScaleService {

    private final ScaleRegistry scales;
    private final ConfigService config;

    public UiScaleService(ConfigService config, ScaleRegistry scales) {
        super(config, scales);
        this.scales = scales;
        this.config = config;
    }

    @Override
    public ScaleReading readStableReading()
            throws IOException, ScaleProtocolException, ScaleTimeoutException, ScaleDeviceException {
        try {
            return super.readStableReading();
        } catch (ScaleTimeoutException e) {
            ScaleProfile profile = scales.active();
            try (ContinuousScaleReader scale = ContinuousScaleReader.open(profile)) {
                BigDecimal weight = scale.readStableWeight(timeout());
                return new ScaleReading("STEADY", "", weight, "g", Map.of());
            }
        }
    }

    @Override
    public ScaleReading readCurrentFrame()
            throws IOException, ScaleProtocolException, ScaleTimeoutException, ScaleDeviceException {
        try {
            return super.readCurrentFrame();
        } catch (ScaleTimeoutException e) {
            ScaleProfile profile = scales.active();
            try (ContinuousScaleReader scale = ContinuousScaleReader.open(profile)) {
                BigDecimal weight = scale.readCurrentWeight(timeout());
                return new ScaleReading("UNSTEADY", "", weight, "g", Map.of());
            }
        }
    }

    private Duration timeout() {
        return Duration.ofMillis(config.getInt(ConfigKeys.SCALE_READ_TIMEOUT_MS));
    }
}
