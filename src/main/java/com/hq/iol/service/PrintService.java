package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.printer.PrinterProfile;
import com.hq.iol.device.printer.PrinterStatus;
import com.hq.iol.device.printer.TscPrinterDriver;
import com.hq.iol.label.LabelRenderer;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.TemplateRepository;
import com.hq.iol.label.VariableSupport;
import io.vertx.core.Vertx;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 打印业务编排：模板渲染 + 下发（打印前状态检查在驱动层）。 */
@Service
public class PrintService {
    private static final Logger log = LoggerFactory.getLogger(PrintService.class);

    private final ConfigService config;
    private final TemplateRepository templates;
    private final Vertx vertx;
    private final PrinterRegistry printers;
    private PrinterProfile packagingPrinter;
    private TscPrinterDriver packagingDriver;
    private RenderedLabel renderedLabel;

    public PrintService(ConfigService config, TemplateRepository templates, Vertx vertx,
                        PrinterRegistry printers) {
        this.config = config;
        this.templates = templates;
        this.vertx = vertx;
        this.printers = printers;
    }

    public List<LabelTemplate> listTemplates() {
        return templates.findAll();
    }

    /** 模板变量 = 显式变量绑定 ∪ GS1 模式必需变量。 */
    public Set<String> templateVariables(String templateName) {
        LabelTemplate t = templates.findByName(templateName);
        return VariableSupport.extractRequired(t.designJson());
    }

    /** 查模板并渲染 TSPL（包级可见供测试）。 */
    String buildTspl(String templateName, Map<String, String> vars) {
        LabelTemplate t = templates.findByName(templateName);
        int dpi = LabelRenderer.templateDpi(t.designJson(), config.getInt(ConfigKeys.PRINTER_DPI));
        return LabelRenderer.renderTspl(t.designJson(), vars, dpi);
    }

    /** 按当前画布设计生成实际发送的 TSPL，优先使用模板自身 DPI。 */
    public String previewTspl(String designJson, Map<String, String> vars) {
        int dpi = LabelRenderer.templateDpi(designJson, config.getInt(ConfigKeys.PRINTER_DPI));
        return LabelRenderer.renderTspl(designJson, vars, dpi);
    }

    /** 直接打印当前画布设计，发送前仍由驱动检查真实打印机状态。 */
    public synchronized void printDesign(String designJson, Map<String, String> vars)
            throws IOException, TscPrinterDriver.PrinterNotReadyException {
        closePackagingDriver();
        newDriver().print(previewTspl(designJson, vars));
    }

    /** 查询打印机状态描述。 */
    public synchronized String queryPrinterStatus() throws IOException {
        return PrinterStatus.describe(newDriver().queryStatus());
    }

    /** 按模板打印（synchronized 串行化，防同 SN 双标签）。 */
    public synchronized void print(String templateName, Map<String, String> vars)
            throws IOException, TscPrinterDriver.PrinterNotReadyException {
        closePackagingDriver();
        newDriver().print(buildTspl(templateName, vars));
    }

    public synchronized void printForPackaging(int recipe, Map<String, String> vars)
            throws IOException, TscPrinterDriver.PrinterNotReadyException {
        printForPackaging(recipe, vars, LocalDateTime.now());
    }

    public synchronized void printForPackaging(int recipe, Map<String, String> vars, LocalDateTime dateTime)
            throws IOException, TscPrinterDriver.PrinterNotReadyException {
        long started = System.nanoTime();
        RenderedLabel previous = renderedLabel;
        String tspl = preparePackagingTspl(templates.findPrintTemplate(recipe), vars, dateTime);
        log.info("PLC 标签指令准备耗时={} ms，复用上位机渲染结果={}",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                previous != null && previous == renderedLabel);
        PrinterProfile active = printers.active();
        if (!active.equals(packagingPrinter)) {
            closePackagingDriver();
            packagingDriver = new TscPrinterDriver(vertx, active.host(), active.port(), 2000);
            packagingPrinter = active;
        }
        packagingDriver.printAndWait(tspl);
    }

    String preparePackagingTspl(String templateName, Map<String, String> vars) {
        return preparePackagingTspl(templates.findByName(templateName), vars, LocalDateTime.now());
    }

    private String preparePackagingTspl(LabelTemplate template, Map<String, String> vars, LocalDateTime dateTime) {
        String design = template.designJson();
        int defaultDpi = config.getInt(ConfigKeys.PRINTER_DPI);
        if (renderedLabel != null && renderedLabel.design().equals(design)
                && renderedLabel.defaultDpi() == defaultDpi && Objects.equals(renderedLabel.variables(), vars)) {
            return renderedLabel.tspl();
        }
        int dpi = LabelRenderer.templateDpi(design, defaultDpi);
        String tspl = LabelRenderer.renderTspl(design, vars, dpi, dateTime);
        renderedLabel = LabelRenderer.canReuseRenderedTspl(design)
                ? new RenderedLabel(design, defaultDpi, vars == null ? null : new HashMap<>(vars), tspl) : null;
        return tspl;
    }

    private record RenderedLabel(String design, int defaultDpi, Map<String, String> variables, String tspl) {
    }

    @PreDestroy
    synchronized void closePackagingDriver() {
        if (packagingDriver != null) {
            packagingDriver.close();
            packagingDriver = null;
            packagingPrinter = null;
        }
    }

    private TscPrinterDriver newDriver() {
        PrinterProfile active = printers.active();
        return new TscPrinterDriver(vertx, active.host(), active.port(), 2000);
    }
}
