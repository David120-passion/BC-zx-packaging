package com.hq.iol.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

public final class WindowsStartup {

    public static final String LAUNCH_ARGUMENT = "--windows-autostart";
    public static final String LASER_ARGUMENT = "--windows-autostart-laser";

    private final Path executable;
    private final Path shortcut;
    private final String argument;

    private WindowsStartup(Path executable, Path shortcut, String argument) {
        this.executable = executable;
        this.shortcut = shortcut;
        this.argument = argument;
    }

    public static Optional<String> launchMode(List<String> arguments) {
        if (arguments.contains(LASER_ARGUMENT)) {
            return Optional.of("LASER_CLIENT");
        }
        return arguments.contains(LAUNCH_ARGUMENT) ? Optional.of("HOST") : Optional.empty();
    }

    public static Optional<WindowsStartup> find(boolean laserClient) {
        String appPath = System.getProperty("jpackage.app-path", "");
        String appData = System.getenv("APPDATA");
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")
                || appPath.isBlank() || appData == null || appData.isBlank()) {
            return Optional.empty();
        }
        Path executable = Path.of(appPath).toAbsolutePath();
        if (!Files.isRegularFile(executable)) {
            return Optional.empty();
        }
        Path startup = Path.of(appData, "Microsoft", "Windows", "Start Menu", "Programs", "Startup");
        String name = laserClient ? "IOLPackaging-Laser.lnk" : "IOLPackaging-Host.lnk";
        return Optional.of(new WindowsStartup(executable, startup.resolve(name),
                laserClient ? LASER_ARGUMENT : LAUNCH_ARGUMENT));
    }

    public boolean isEnabled() {
        return Files.isRegularFile(shortcut);
    }

    public void setEnabled(boolean enabled) throws IOException, InterruptedException {
        if (!enabled) {
            Files.deleteIfExists(shortcut);
            return;
        }
        Files.createDirectories(shortcut.getParent());
        ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-WindowStyle", "Hidden", "-Command", """
                $ErrorActionPreference = 'Stop'
                $shell = New-Object -ComObject WScript.Shell
                $link = $shell.CreateShortcut($env:IOL_STARTUP_SHORTCUT)
                $link.TargetPath = $env:IOL_STARTUP_EXECUTABLE
                $link.WorkingDirectory = $env:IOL_STARTUP_WORKING_DIRECTORY
                $link.Arguments = $env:IOL_STARTUP_ARGUMENT
                $link.Save()
                """);
        builder.environment().put("IOL_STARTUP_SHORTCUT", shortcut.toString());
        builder.environment().put("IOL_STARTUP_EXECUTABLE", executable.toString());
        builder.environment().put("IOL_STARTUP_WORKING_DIRECTORY", executable.getParent().toString());
        builder.environment().put("IOL_STARTUP_ARGUMENT", argument);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0 || !isEnabled()) {
                throw new IOException("无法创建当前用户的 Windows 启动快捷方式");
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
