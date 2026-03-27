package dev.rag.ragassistant;

import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/**
 * Utility class to extract page/sheet/slide information from documents
 * and map content chunks to their source locations
 */
public class DocumentPageExtractor {
    
    private static final Logger logger = LoggerFactory.getLogger(DocumentPageExtractor.class);
    
    /**
     * Represents a content chunk with its page/sheet/slide reference
     */
    public static class ChunkWithReference {
        private final String content;
        private final String pageReference;
        private final int startChar;
        private final int endChar;
        
        public ChunkWithReference(String content, String pageReference, int startChar, int endChar) {
            this.content = content;
            this.pageReference = pageReference;
            this.startChar = startChar;
            this.endChar = endChar;
        }
        
        public String getContent() { return content; }
        public String getPageReference() { return pageReference; }
        public int getStartChar() { return startChar; }
        public int getEndChar() { return endChar; }
    }
    
    /**
     * Extract text with page references from PDF
     * Returns list of chunks with their page numbers
     */
    public static List<ChunkWithReference> extractPdfWithPages(byte[] fileBytes, String fileName) {
        List<ChunkWithReference> chunks = new ArrayList<>();
        
        try {
            PDFParser pdfParser = new PDFParser();
            BodyContentHandler handler = new BodyContentHandler(-1); // No limit
            Metadata metadata = new Metadata();
            ParseContext parseContext = new ParseContext();
            
            InputStream inputStream = new ByteArrayInputStream(fileBytes);
            pdfParser.parse(inputStream, handler, metadata, parseContext);
            
            String fullText = handler.toString();
            if (fullText == null || fullText.trim().isEmpty()) {
                logger.debug("⚠️ No text extracted from PDF: {}", fileName);
                return chunks;
            }
            
            // Extract page numbers from metadata or use page break markers
            // Tika's PDF parser includes page break markers in some cases
            // We'll use a heuristic: split by common page break patterns and estimate pages
            
            // Try to get page count from metadata (try multiple keys)
            int totalPages = 1;
            String[] pageCountKeys = {
                "xmpTPg:NPages",
                "xmp:PageCount", 
                "pdf:docinfo:pages",
                "pages"
            };
            
            for (String key : pageCountKeys) {
                String pageCount = metadata.get(key);
                if (pageCount != null) {
                    try {
                        totalPages = Integer.parseInt(pageCount);
                        logger.debug("Found page count from {}: {}", key, totalPages);
                        break;
                    } catch (NumberFormatException e) {
                        // Try next key
                    }
                }
            }
            
            // If we can't get exact page count, estimate based on content length
            // Average PDF page has ~2000-3000 characters of text
            if (totalPages == 1 && fullText.length() > 3000) {
                totalPages = Math.max(1, fullText.length() / 2500);
                logger.debug("Estimated {} pages based on content length: {} chars", totalPages, fullText.length());
            }
            
            logger.info("📄 PDF page extraction: {} total pages (estimated: {}), {} chars", 
                       totalPages, totalPages == 1 ? "yes" : "no", fullText.length());
            
            // Look for page break markers (form feed characters or "Page X" patterns)
            Pattern pageBreakPattern = Pattern.compile("(?i)(?:\\f|page\\s+\\d+|\\[page\\s+\\d+\\])");
            Matcher matcher = pageBreakPattern.matcher(fullText);
            
            List<Integer> pageBreaks = new ArrayList<>();
            pageBreaks.add(0); // Start of document
            
            while (matcher.find()) {
                int breakPos = matcher.start();
                // Extract page number if available
                String match = matcher.group();
                Pattern pageNumPattern = Pattern.compile("\\d+");
                Matcher pageNumMatcher = pageNumPattern.matcher(match);
                if (pageNumMatcher.find()) {
                    try {
                        int pageNum = Integer.parseInt(pageNumMatcher.group());
                        if (pageNum > 0 && pageNum <= totalPages) {
                            pageBreaks.add(breakPos);
                        }
                    } catch (NumberFormatException e) {
                        // Ignore
                    }
                } else {
                    pageBreaks.add(breakPos);
                }
            }
            
            pageBreaks.add(fullText.length()); // End of document
            
            // Create chunks with page references
            for (int i = 0; i < pageBreaks.size() - 1; i++) {
                int start = pageBreaks.get(i);
                int end = pageBreaks.get(i + 1);
                String pageContent = fullText.substring(start, end).trim();
                
                if (!pageContent.isEmpty()) {
                    int pageNum = i + 1;
                    if (pageNum > totalPages) pageNum = totalPages;
                    chunks.add(new ChunkWithReference(pageContent, String.valueOf(pageNum), start, end));
                }
            }
            
            // If no page breaks found but we have text, split evenly by estimated pages
            if (chunks.isEmpty() && !fullText.trim().isEmpty()) {
                // Split text evenly across estimated pages
                int estimatedPages = Math.max(1, totalPages);
                int charsPerPage = fullText.length() / Math.max(1, estimatedPages);
                
                for (int i = 0; i < estimatedPages; i++) {
                    int start = i * charsPerPage;
                    int end = (i == estimatedPages - 1) ? fullText.length() : (i + 1) * charsPerPage;
                    String pageContent = fullText.substring(start, end).trim();
                    
                    if (!pageContent.isEmpty()) {
                        chunks.add(new ChunkWithReference(pageContent, String.valueOf(i + 1), start, end));
                    }
                }
                
                // If still empty, create single chunk without page reference
                if (chunks.isEmpty()) {
                    chunks.add(new ChunkWithReference(fullText, null, 0, fullText.length()));
                }
            }
            
            logger.info("✅ Extracted PDF with {} pages (estimated), {} chunks: {}", totalPages, chunks.size(), fileName);
            
        } catch (Exception e) {
            logger.warn("⚠️ Error extracting PDF pages from {}: {}", fileName, e.getMessage());
            // Fallback: return full text as single chunk
            try {
                Tika tika = new Tika();
                String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
                if (text != null && !text.trim().isEmpty()) {
                    chunks.add(new ChunkWithReference(text, null, 0, text.length()));
                }
            } catch (Exception fallbackException) {
                logger.debug("Fallback extraction also failed: {}", fallbackException.getMessage());
            }
        }
        
        return chunks;
    }
    
    /**
     * Extract text with sheet references from Excel
     * Returns list of chunks with their sheet names
     */
    public static List<ChunkWithReference> extractExcelWithSheets(byte[] fileBytes, String fileName) {
        List<ChunkWithReference> chunks = new ArrayList<>();
        
        try {
            Tika tika = new Tika();
            String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
            
            if (text == null || text.trim().isEmpty()) {
                logger.debug("⚠️ No text extracted from Excel: {}", fileName);
                return chunks;
            }
            
            // Excel extraction with Tika typically includes sheet names
            // Look for patterns like "Sheet1", "Sheet 1", or sheet name markers
            Pattern sheetPattern = Pattern.compile("(?i)(?:sheet|worksheet)\\s*[:\"']?\\s*([^\\n\\r]+)");
            Matcher matcher = sheetPattern.matcher(text);
            
            List<Integer> sheetBreaks = new ArrayList<>();
            List<String> sheetNames = new ArrayList<>();
            sheetBreaks.add(0);
            sheetNames.add("Sheet1"); // Default
            
            while (matcher.find()) {
                int pos = matcher.start();
                String sheetName = matcher.group(1).trim();
                if (!sheetName.isEmpty()) {
                    sheetBreaks.add(pos);
                    sheetNames.add(sheetName);
                }
            }
            
            sheetBreaks.add(text.length());
            
            // Create chunks with sheet references
            for (int i = 0; i < sheetBreaks.size() - 1; i++) {
                int start = sheetBreaks.get(i);
                int end = sheetBreaks.get(i + 1);
                String sheetContent = text.substring(start, end).trim();
                
                if (!sheetContent.isEmpty()) {
                    String sheetName = i < sheetNames.size() ? sheetNames.get(i) : "Sheet" + (i + 1);
                    chunks.add(new ChunkWithReference(sheetContent, sheetName, start, end));
                }
            }
            
            // If no sheets found, create single chunk
            if (chunks.isEmpty() && !text.trim().isEmpty()) {
                chunks.add(new ChunkWithReference(text, "Sheet1", 0, text.length()));
            }
            
            logger.debug("✅ Extracted Excel with {} sheets, {} chunks: {}", sheetNames.size(), chunks.size(), fileName);
            
        } catch (Exception e) {
            logger.warn("⚠️ Error extracting Excel sheets from {}: {}", fileName, e.getMessage());
            // Fallback: return full text as single chunk
            try {
                Tika tika = new Tika();
                String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
                if (text != null && !text.trim().isEmpty()) {
                    chunks.add(new ChunkWithReference(text, "Sheet1", 0, text.length()));
                }
            } catch (Exception fallbackException) {
                logger.debug("Fallback extraction also failed: {}", fallbackException.getMessage());
            }
        }
        
        return chunks;
    }
    
    /**
     * Extract text with slide references from PowerPoint
     * Returns list of chunks with their slide numbers
     */
    public static List<ChunkWithReference> extractPowerPointWithSlides(byte[] fileBytes, String fileName) {
        List<ChunkWithReference> chunks = new ArrayList<>();
        
        try {
            Tika tika = new Tika();
            String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
            
            if (text == null || text.trim().isEmpty()) {
                logger.debug("⚠️ No text extracted from PowerPoint: {}", fileName);
                return chunks;
            }
            
            // PowerPoint extraction with Tika may include slide markers
            // Look for patterns like "Slide 1", "Page 1", or slide separators
            Pattern slidePattern = Pattern.compile("(?i)(?:slide|page)\\s+(\\d+)");
            Matcher matcher = slidePattern.matcher(text);
            
            List<Integer> slideBreaks = new ArrayList<>();
            List<Integer> slideNumbers = new ArrayList<>();
            slideBreaks.add(0);
            slideNumbers.add(1); // Default
            
            while (matcher.find()) {
                int pos = matcher.start();
                try {
                    int slideNum = Integer.parseInt(matcher.group(1));
                    slideBreaks.add(pos);
                    slideNumbers.add(slideNum);
                } catch (NumberFormatException e) {
                    // Ignore
                }
            }
            
            slideBreaks.add(text.length());
            
            // Create chunks with slide references
            for (int i = 0; i < slideBreaks.size() - 1; i++) {
                int start = slideBreaks.get(i);
                int end = slideBreaks.get(i + 1);
                String slideContent = text.substring(start, end).trim();
                
                if (!slideContent.isEmpty()) {
                    int slideNum = i < slideNumbers.size() ? slideNumbers.get(i) : i + 1;
                    chunks.add(new ChunkWithReference(slideContent, String.valueOf(slideNum), start, end));
                }
            }
            
            // If no slides found, create single chunk
            if (chunks.isEmpty() && !text.trim().isEmpty()) {
                chunks.add(new ChunkWithReference(text, "1", 0, text.length()));
            }
            
            logger.debug("✅ Extracted PowerPoint with {} slides, {} chunks: {}", slideNumbers.size(), chunks.size(), fileName);
            
        } catch (Exception e) {
            logger.warn("⚠️ Error extracting PowerPoint slides from {}: {}", fileName, e.getMessage());
            // Fallback: return full text as single chunk
            try {
                Tika tika = new Tika();
                String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
                if (text != null && !text.trim().isEmpty()) {
                    chunks.add(new ChunkWithReference(text, "1", 0, text.length()));
                }
            } catch (Exception fallbackException) {
                logger.debug("Fallback extraction also failed: {}", fallbackException.getMessage());
            }
        }
        
        return chunks;
    }
    
    /**
     * Extract text from Word document (page tracking is less reliable)
     * Returns list of chunks - page numbers are estimated
     */
    public static List<ChunkWithReference> extractWordWithPages(byte[] fileBytes, String fileName) {
        List<ChunkWithReference> chunks = new ArrayList<>();
        
        try {
            Tika tika = new Tika();
            String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
            
            if (text == null || text.trim().isEmpty()) {
                logger.debug("⚠️ No text extracted from Word: {}", fileName);
                return chunks;
            }
            
            // Word documents don't have reliable page break markers in extracted text
            // Estimate pages based on content length (average ~2000 chars per page)
            int estimatedPages = Math.max(1, text.length() / 2000);
            int charsPerPage = text.length() / Math.max(1, estimatedPages);
            
            // Split into estimated pages
            for (int i = 0; i < estimatedPages; i++) {
                int start = i * charsPerPage;
                int end = (i == estimatedPages - 1) ? text.length() : (i + 1) * charsPerPage;
                String pageContent = text.substring(start, end).trim();
                
                if (!pageContent.isEmpty()) {
                    chunks.add(new ChunkWithReference(pageContent, String.valueOf(i + 1), start, end));
                }
            }
            
            // If content is too short, create single chunk
            if (chunks.isEmpty() && !text.trim().isEmpty()) {
                chunks.add(new ChunkWithReference(text, "1", 0, text.length()));
            }
            
            logger.debug("✅ Extracted Word with estimated {} pages, {} chunks: {}", estimatedPages, chunks.size(), fileName);
            
        } catch (Exception e) {
            logger.warn("⚠️ Error extracting Word pages from {}: {}", fileName, e.getMessage());
            // Fallback: return full text as single chunk
            try {
                Tika tika = new Tika();
                String text = tika.parseToString(new ByteArrayInputStream(fileBytes));
                if (text != null && !text.trim().isEmpty()) {
                    chunks.add(new ChunkWithReference(text, null, 0, text.length()));
                }
            } catch (Exception fallbackException) {
                logger.debug("Fallback extraction also failed: {}", fallbackException.getMessage());
            }
        }
        
        return chunks;
    }
    
    /**
     * Determine document type from mime type or file name
     */
    public static String getDocumentType(String mimeType, String fileName) {
        if (mimeType != null) {
            if (mimeType.contains("pdf")) return "pdf";
            if (mimeType.contains("word") || mimeType.contains("wordprocessing")) return "word";
            if (mimeType.contains("excel") || mimeType.contains("spreadsheet")) return "excel";
            if (mimeType.contains("powerpoint") || mimeType.contains("presentation")) return "powerpoint";
        }
        
        if (fileName != null) {
            String lower = fileName.toLowerCase();
            if (lower.endsWith(".pdf")) return "pdf";
            if (lower.endsWith(".doc") || lower.endsWith(".docx")) return "word";
            if (lower.endsWith(".xls") || lower.endsWith(".xlsx")) return "excel";
            if (lower.endsWith(".ppt") || lower.endsWith(".pptx")) return "powerpoint";
        }
        
        return "unknown";
    }
}

