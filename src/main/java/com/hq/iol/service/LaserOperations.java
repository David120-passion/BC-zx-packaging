package com.hq.iol.service;

import com.hq.iol.device.laser.LaserDesign;
import com.hq.iol.device.laser.LaserEntity;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public interface LaserOperations extends AutoCloseable {

    void initialize(Path sdkDirectory, boolean testMode) throws Exception;

    default void initializeForPreview(Path sdkDirectory) throws Exception {
        initialize(sdkDirectory, true);
    }

    void buildDesign(LaserDesign design) throws Exception;
    byte[] previewPng() throws Exception;

    default List<LaserEntity> loadEzd(Path file) throws Exception {
        throw new UnsupportedOperationException("当前驱动不支持 EZD 模板");
    }

    default void updateEzdText(String name, String text) throws Exception {
        throw new UnsupportedOperationException("当前驱动不支持 EZD 参数");
    }

    default List<LaserEntity> readEzdEntities() throws Exception {
        throw new UnsupportedOperationException("当前驱动不支持读取 EZD 对象");
    }

    default void replaceEzdGs1(String name, String text, double rotationDegrees) throws Exception {
        throw new UnsupportedOperationException("当前驱动不支持填充 EZD GS1 二维码");
    }

    void mark(Duration timeout) throws Exception;

    void redLight() throws Exception;

    void stopMarking() throws Exception;

    @Override
    void close();
}
