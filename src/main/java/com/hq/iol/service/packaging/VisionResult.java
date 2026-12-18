package com.hq.iol.service.packaging;

record VisionResult(int step, boolean passed, int defectCode) {

    static final int BEFORE_PUSH_IN = 1;
    static final int SECONDARY_PACKAGING = 2;
    static final int FINISHED_PACKAGING = 3;

    VisionResult {
        if (step < BEFORE_PUSH_IN || step > FINISHED_PACKAGING) {
            throw new IllegalArgumentException("视觉步骤必须为 1、2 或 3");
        }
        if (passed ? defectCode != 0 : defectCode < 1 || defectCode > 9) {
            throw new IllegalArgumentException("视觉 OK 的错误代码须为 0，NG 须为 1–9");
        }
    }

    static VisionResult parse(String step, String status, String defectCode) {
        boolean passed = switch (status.trim()) {
            case "OK" -> true;
            case "NG" -> false;
            default -> throw new IllegalArgumentException("视觉检测结果必须为 OK 或 NG");
        };
        try {
            return new VisionResult(Integer.parseInt(step.trim()), passed, Integer.parseInt(defectCode.trim()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("视觉步骤和错误代码必须为整数", e);
        }
    }
}
