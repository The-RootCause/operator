package com.platform.application.knowledge;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression coverage for real PDF text extraction ({@link KnowledgeIngestionService#extractPdfText},
 * package-private purely so this test can exercise it directly — same "pure testable core" pattern
 * as {@code extractReadableText}'s own dedicated test) — this was a documented, unimplemented gap
 * ({@code fetchContent} threw {@code UnsupportedOperationException} for {@code UPLOADED_OBJECT})
 * before this task.
 *
 * <p>Builds a real PDF in-process via PDFBox's own writer API (a genuine PDF byte stream, not a
 * text file with a {@code .pdf} extension), writes it to a temp file, and asserts the extracted
 * text actually contains the sentence that was written into it — proof this is real extraction,
 * not a stub.
 */
class KnowledgeIngestionServiceUploadedObjectTest {

    @Test
    void extractPdfText_extractsRealTextFromARealPdf(@TempDir Path tempDir) throws IOException {
        Path pdfPath = tempDir.resolve("real-document.pdf");
        writeRealPdf(pdfPath, "The quick brown fox jumps over the lazy dog.", "Second line of real content.");

        String extracted = KnowledgeIngestionService.extractPdfText(pdfPath);

        assertTrue(extracted.contains("The quick brown fox jumps over the lazy dog."),
                "extracted text must contain the real sentence written into the PDF: " + extracted);
        assertTrue(extracted.contains("Second line of real content."), "extracted text: " + extracted);
        // Genuinely extracted text, not raw PDF binary structure leaking through.
        assertFalse(extracted.contains("%PDF-"), "extracted text must not contain raw PDF binary markers");
        assertFalse(extracted.contains("stream"), "extracted text must not contain raw PDF stream markers");
    }

    private static void writeRealPdf(Path path, String... lines) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                contentStream.beginText();
                contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                contentStream.newLineAtOffset(50, 700);
                for (String line : lines) {
                    contentStream.showText(line);
                    contentStream.newLineAtOffset(0, -20);
                }
                contentStream.endText();
            }
            document.save(path.toFile());
        }
    }
}
