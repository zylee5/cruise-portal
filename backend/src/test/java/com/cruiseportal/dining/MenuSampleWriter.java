package com.cruiseportal.dining;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** Generates disposable upload fixtures. Never loads an application context or credentials. */
public final class MenuSampleWriter {
    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[0]);
        Files.createDirectories(directory);
        pdf(directory.resolve("menu-two-pages.pdf"), 2, false);
        pdf(directory.resolve("menu-eleven-pages.pdf"), 11, false);
        pdf(directory.resolve("menu-encrypted.pdf"), 1, true);
        var image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.WHITE);
        graphics.fillRect(0, 0, 640, 480);
        graphics.setColor(java.awt.Color.BLACK);
        graphics.drawString("Fictional Coral Dining - Garden lunch", 35, 60);
        graphics.drawString("Roasted tomato soup / Herb chicken / Lemon tart", 35, 100);
        graphics.dispose();
        ImageIO.write(image, "PNG", directory.resolve("menu.png").toFile());
        ImageIO.write(image, "JPEG", directory.resolve("menu.jpg").toFile());
        ImageIO.write(new BufferedImage(5000, 1, BufferedImage.TYPE_INT_RGB), "PNG", directory.resolve("menu-5000px.png").toFile());
        Files.write(directory.resolve("menu-over-5mb.pdf"), new byte[5 * 1024 * 1024 + 1]);
        Files.writeString(directory.resolve("menu-text.pdf"), "This is plain text, not a PDF.");
        String eicar = "X5O!P%@AP[4" + "\\PZX54(P^)7CC)7}$" + "EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
        Files.write(directory.resolve("menu-eicar.pdf"), eicar.getBytes(StandardCharsets.US_ASCII));
        System.out.println("Created 9 disposable menu samples.");
    }

    private static void pdf(Path path, int pages, boolean encrypted) throws Exception {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                var page = new PDPage();
                doc.addPage(page);
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 18);
                    stream.newLineAtOffset(40, 720);
                    stream.showText("Fictional menu - page " + (i + 1));
                    stream.endText();
                }
            }
            if (encrypted) {
                // These fictional passwords protect disposable samples only.
                doc.protect(new StandardProtectionPolicy("sample-owner", "sample-reader", new AccessPermission()));
            }
            doc.save(path.toFile());
        }
    }

    private MenuSampleWriter() {}
}
