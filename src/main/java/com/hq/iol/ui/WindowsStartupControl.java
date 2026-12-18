package com.hq.iol.ui;

import com.hq.iol.config.WindowsStartup;
import javafx.application.Platform;
import javafx.scene.control.CheckBox;

import java.util.Optional;

final class WindowsStartupControl {

    private WindowsStartupControl() {
    }

    static Optional<CheckBox> build(boolean laserClient, ResultBanner banner, UiLogService uiLog) {
        return WindowsStartup.find(laserClient).map(startup -> {
            CheckBox toggle = new CheckBox(laserClient ? "Windows 登录后自动启动激光打标客户端"
                    : "Windows 登录后自动启动上位机客户端和包装流程");
            toggle.setSelected(startup.isEnabled());
            toggle.setOnAction(event -> {
                boolean enabled = toggle.isSelected();
                toggle.setDisable(true);
                Thread worker = new Thread(() -> {
                    try {
                        startup.setEnabled(enabled);
                        banner.success(enabled ? "已启用开机自启动" : "已关闭开机自启动");
                    } catch (Exception e) {
                        banner.fail("设置开机自启动失败：" + e.getMessage());
                        uiLog.error("设置开机自启动失败：" + e.getMessage());
                    } finally {
                        Platform.runLater(() -> {
                            toggle.setSelected(startup.isEnabled());
                            toggle.setDisable(false);
                        });
                    }
                }, "windows-startup-settings");
                worker.start();
            });
            return toggle;
        });
    }
}
