package com.arrheniq.reporting;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a report (ADR 0020): a Thymeleaf template under {@code classpath:reports/} (XHTML, the shared layout in
 * {@code reports/common.html}) filled with the report's data (maps and lists: templates use no Java getters) and
 * its {@link ReportHeader}, then openhtmltopdf to
 * PDF/A-2b with the Liberation Sans fonts embedded and an sRGB output intent.
 */
@Component
public class PdfRenderer {

    static final String FONT = "Liberation Sans";

    private final TemplateEngine templates;
    private final byte[] regular;
    private final byte[] bold;
    private final byte[] colorProfile;
    private final String css;

    PdfRenderer() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("reports/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.XML);
        resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resolver.setCacheable(true);
        this.templates = new TemplateEngine();
        this.templates.setTemplateResolver(resolver);
        this.regular = resource("reports/fonts/LiberationSans-Regular.ttf");
        this.bold = resource("reports/fonts/LiberationSans-Bold.ttf");
        this.css = new String(resource("reports/report.css"), StandardCharsets.UTF_8);
        this.colorProfile = ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData();
    }

    /** The report's XHTML (also what tests look at). */
    public String html(String template, ReportHeader header, Map<String, ?> model) {
        Context context = new Context(Locale.US);
        model.forEach(context::setVariable);
        context.setVariable("doc", header.asMap());
        context.setVariable("css", css);
        return templates.process(template, context);
    }

    /** The report as PDF/A-2b bytes. */
    public byte[] pdf(String template, ReportHeader header, Map<String, ?> model) {
        String html = html(template, header, model);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            PdfRendererBuilder b = new PdfRendererBuilder();
            b.usePdfAConformance(PdfRendererBuilder.PdfAConformance.PDFA_2_B);
            b.useColorProfile(colorProfile);
            b.useFont(() -> stream(regular), FONT, 400, BaseRendererBuilder.FontStyle.NORMAL, true);
            b.useFont(() -> stream(bold), FONT, 700, BaseRendererBuilder.FontStyle.NORMAL, true);
            b.withHtmlContent(html, "classpath:/reports/");
            b.toStream(out);
            b.run();
        } catch (IOException e) {
            throw new UncheckedIOException("can't render report " + header.documentNumber(), e);
        }
        return out.toByteArray();
    }

    private static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    private static byte[] resource(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("missing report resource " + path, e);
        }
    }
}
