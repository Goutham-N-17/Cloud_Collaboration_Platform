package com.collab.worker;

import com.collab.storage.ObjectStorage;
import com.collab.versioning.VersionService.Content;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Turns untrusted files into plain pixels or plain text, with a limit on everything that is read. */
@Component
public class Renderer {
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final long MAX_SOURCE = 100L * 1024 * 1024;
    private static final long MAX_PIXELS = 60_000_000;
    private static final int MAX_TEXT = 400_000;

    static {
        ImageIO.setUseCache(false);
    }

    private final ObjectStorage storage;

    public Renderer(ObjectStorage storage) {
        this.storage = storage;
    }

    /** The image, or the first page of a PDF, scaled to fit. Empty if the type has no picture. */
    public Optional<BufferedImage> picture(Content content, int maxEdge) throws IOException {
        boolean pdf = content.contentType().equals("application/pdf");
        if (!pdf && !ImageIO.getImageReadersByMIMEType(content.contentType()).hasNext()) {
            return Optional.empty();
        }
        return Optional.of(withFile(content, file -> pdf ? pdfPage(file, maxEdge) : image(file, maxEdge)));
    }

    private static BufferedImage image(Path file, int maxEdge) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw invalid("INVALID_IMAGE", "The image is damaged and cannot be shown");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * height > MAX_PIXELS) {
                    throw invalid("IMAGE_TOO_LARGE", "The image has too many pixels for a preview");
                }
                // Reading only every n-th pixel keeps memory small for large photos.
                ImageReadParam param = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(width, height) / (maxEdge * 2));
                param.setSourceSubsampling(step, step, 0, 0);
                return fit(reader.read(0, param), maxEdge);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw e instanceof TaskFailure known ? known : invalid("INVALID_IMAGE", "The image is damaged and cannot be shown");
        }
    }

    private static BufferedImage pdfPage(Path file, int maxEdge) {
        try (PDDocument document = openPdf(file)) {
            var box = document.getPage(0).getCropBox();
            float scale = Math.min(4, maxEdge / Math.max(1, Math.max(box.getWidth(), box.getHeight())));
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            return renderer.renderImage(0, scale, ImageType.RGB);
        } catch (IOException | RuntimeException e) {
            throw pdfFailure(e);
        }
    }

    private static PDDocument openPdf(Path file) throws IOException {
        PDDocument document = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache());
        if (document.getNumberOfPages() == 0) {
            document.close();
            throw new IOException("No pages");
        }
        return document;
    }

    private static TaskFailure pdfFailure(Exception e) {
        if (e instanceof TaskFailure known) {
            return known;
        }
        return e instanceof InvalidPasswordException ? invalid("PROTECTED_PDF", "The PDF is protected by a password")
                : invalid("INVALID_PDF", "The document structure is invalid; a preview could not be generated");
    }

    private static BufferedImage fit(BufferedImage source, int maxEdge) {
        double scale = Math.min(1, (double) maxEdge / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, 0, 0, width, height, Color.WHITE, null);
        g.dispose();
        return target;
    }

    /** Searchable text. Empty if the type contains none. */
    public Optional<String> text(Content content) throws IOException {
        String type = content.contentType();
        if (type.startsWith("text/") || type.equals("application/json") || type.equals("application/xml")) {
            return Optional.of(plainText(content, MAX_TEXT));
        }
        if (type.equals("application/pdf")) {
            return Optional.of(clean(withFile(content, Renderer::pdfText)));
        }
        if (type.equals(DOCX)) {
            return Optional.of(clean(withFile(content, Renderer::docxText)));
        }
        return Optional.empty();
    }

    public String plainText(Content content, int maxBytes) throws IOException {
        int length = (int) Math.min(maxBytes, content.sizeBytes());
        try (InputStream in = storage.open(content.objectKey(), 0, length)) {
            return clean(new String(in.readNBytes(length), StandardCharsets.UTF_8));
        }
    }

    private static String pdfText(Path file) {
        try (PDDocument document = openPdf(file)) {
            PDFTextStripper stripper = new PDFTextStripper();
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= document.getNumberOfPages() && page <= 500 && text.length() < MAX_TEXT; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                text.append(stripper.getText(document));
            }
            return text.toString();
        } catch (IOException | RuntimeException e) {
            throw pdfFailure(e);
        }
    }

    /** A DOCX file is a ZIP archive; the text is in the w:t elements of word/document.xml. */
    private static String docxText(Path file) {
        XMLInputFactory xml = XMLInputFactory.newFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file))) {
            int entries = 0;
            for (ZipEntry entry = zip.getNextEntry(); entry != null && entries++ < 2000; entry = zip.getNextEntry()) {
                if (!entry.getName().equals("word/document.xml")) {
                    continue;
                }
                StringBuilder text = new StringBuilder();
                XMLStreamReader reader = xml.createXMLStreamReader(zip);
                boolean inText = false;
                // Stopping at MAX_TEXT also limits how much of a ZIP bomb is unpacked.
                for (long events = 0; reader.hasNext() && text.length() < MAX_TEXT && events < 5_000_000; events++) {
                    switch (reader.next()) {
                        case XMLStreamConstants.START_ELEMENT -> inText = reader.getLocalName().equals("t");
                        case XMLStreamConstants.CHARACTERS -> {
                            if (inText) {
                                text.append(reader.getText());
                            }
                        }
                        case XMLStreamConstants.END_ELEMENT -> {
                            inText = false;
                            if (reader.getLocalName().equals("p")) {
                                text.append('\n');
                            }
                        }
                        default -> { }
                    }
                }
                return text.toString();
            }
        } catch (IOException | XMLStreamException | RuntimeException e) {
            throw invalid("INVALID_DOCUMENT", "The document is damaged and its text could not be read");
        }
        throw invalid("INVALID_DOCUMENT", "The document is damaged and its text could not be read");
    }

    /** PostgreSQL cannot store NUL characters. */
    private static String clean(String text) {
        String bounded = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
        return bounded.replace("\0", "");
    }

    private interface FileWork<T> {
        T apply(Path file) throws IOException;
    }

    /** The parsers need random access, so the object is copied to a temporary file first. */
    private <T> T withFile(Content content, FileWork<T> work) throws IOException {
        if (content.sizeBytes() > MAX_SOURCE) {
            throw invalid("FILE_TOO_LARGE", "The file is too large for a preview");
        }
        Path file = Files.createTempFile("collab-render-", ".tmp");
        try {
            try (InputStream in = storage.open(content.objectKey(), 0, content.sizeBytes())) {
                Files.copy(in, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return work.apply(file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static TaskFailure invalid(String code, String message) {
        return TaskFailure.permanent(code, message);
    }
}
