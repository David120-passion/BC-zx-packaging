package com.hq.iol.service.packaging;

public record PendingVision(String serialNo, long refreshedAtMillis, long deadlineAtMillis, int timeoutSeconds) {
}
