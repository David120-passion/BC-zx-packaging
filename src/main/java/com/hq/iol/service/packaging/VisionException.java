package com.hq.iol.service.packaging;

import java.time.LocalDateTime;

public record VisionException(long id, String serialNo, LocalDateTime refreshedAt,
                              LocalDateTime timedOutAt, int timeoutSeconds) {
}
