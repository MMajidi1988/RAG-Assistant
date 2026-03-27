package dev.rag.ragassistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.view.RedirectView;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import java.io.ByteArrayInputStream;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Admin Controller for system administration and OAuth authentication
 */
@Controller
@RequestMapping("/api/admin")
public class AdminController {
    
    private static final Logger logger = LoggerFactory.getLogger(AdminController.class);
    
    @Autowired
    private SharePointService sharePointService;
    
    @Autowired
    private DocumentRepository documentRepository;
    
    @Autowired
    private OpenAIEmbeddingService embeddingService;
    
    @Autowired
    private ConversationRepository conversationRepository;
    
    @Autowired
    private FeedbackRepository feedbackRepository;
    
    @Autowired
    private TransactionTemplate transactionTemplate;
    
    /**
     * Initiate OAuth 2.0 login flow
     * Redirects user to Microsoft login page
     */
    @GetMapping("/oauth/login")
    public RedirectView oauthLogin() {
        try {
            logger.info("🚀 Initiating OAuth login flow...");
            String authUrl = sharePointService.generateOAuthUrl();
            logger.info("🔗 Redirecting to: {}", authUrl);
            return new RedirectView(authUrl);
        } catch (Exception e) {
            logger.error("❌ Error initiating OAuth login: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to initiate OAuth login", e);
        }
    }
    
    /**
     * Basic analytics summary for dashboard
     */
    @GetMapping("/analytics/summary")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> analyticsSummary() {
        try {
            Map<String, Object> summary = new HashMap<>();
            long totalConversations = conversationRepository.count();
            // Calculate CSAT only from positive/negative ratings (case-insensitive); exclude neutral/other
            long positive = feedbackRepository.countByRatingIgnoreCase("positive")
                    + feedbackRepository.countByRatingIgnoreCase("thumbs_up")
                    + feedbackRepository.countByRatingIgnoreCase("good");
            long negative = feedbackRepository.countByRatingIgnoreCase("negative")
                    + feedbackRepository.countByRatingIgnoreCase("thumbs_down")
                    + feedbackRepository.countByRatingIgnoreCase("bad");
            long totalFeedback = positive + negative; // exclude neutral/other from denominator
            java.time.LocalDateTime sevenDaysAgo = java.time.LocalDateTime.now().minusDays(7);
            long conversationsLast7d = conversationRepository.countByTimestampAfter(sevenDaysAgo);
            summary.put("totalConversations", totalConversations);
            summary.put("conversationsLast7d", conversationsLast7d);
            summary.put("totalFeedback", totalFeedback);
            summary.put("positiveFeedback", positive);
            summary.put("negativeFeedback", negative);
            summary.put("csat", totalFeedback == 0 ? null : (double) positive / (double) totalFeedback);
            return ResponseEntity.ok(summary);
        } catch (Exception e) {
            logger.error("❌ Error generating analytics summary: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Recent conversations (top 20)
     */
    @GetMapping("/conversations/recent")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> recentConversations() {
        try {
            List<Conversation> items = conversationRepository.findTop20ByOrderByTimestampDesc();
            List<Map<String, Object>> result = new java.util.ArrayList<>();
            for (Conversation c : items) {
                Map<String, Object> m = new HashMap<>();
                m.put("id", c.getId());
                m.put("timestamp", c.getTimestamp());
                m.put("question", c.getQuestion());
                m.put("response", c.getResponse());
                m.put("session", c.getUserSession());
                result.add(m);
            }
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("❌ Error fetching recent conversations: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(java.util.Collections.emptyList());
        }
    }

    /**
     * Paged conversations list
     */
    @GetMapping("/conversations")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pagedConversations(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        try {
            org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(page, size);
            org.springframework.data.domain.Page<Conversation> p = conversationRepository.findAllByOrderByTimestampDesc(pageable);
            java.util.List<Map<String, Object>> items = new java.util.ArrayList<>();
            for (Conversation c : p.getContent()) {
                Map<String, Object> m = new HashMap<>();
                m.put("id", c.getId());
                m.put("timestamp", c.getTimestamp());
                m.put("question", c.getQuestion());
                m.put("response", c.getResponse());
                m.put("session", c.getUserSession());
                items.add(m);
            }
            Map<String, Object> resp = new HashMap<>();
            resp.put("items", items);
            resp.put("total", p.getTotalElements());
            resp.put("page", p.getNumber());
            resp.put("size", p.getSize());
            resp.put("hasNext", p.hasNext());
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            logger.error("❌ Error fetching paged conversations: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("items", java.util.Collections.emptyList(), "total", 0));
        }
    }

    /**
     * Recent feedback (top 20)
     */
    @GetMapping("/feedback/recent")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> recentFeedback() {
        try {
            List<Feedback> items = feedbackRepository.findTop20ByOrderByTimestampDesc();
            List<Map<String, Object>> result = new java.util.ArrayList<>();
            for (Feedback f : items) {
                Map<String, Object> m = new HashMap<>();
                m.put("id", f.getId());
                m.put("timestamp", f.getTimestamp());
                m.put("conversationId", f.getConversationId());
                m.put("rating", f.getRating());
                m.put("comment", f.getComment() != null ? f.getComment() : "");
                result.add(m);
            }
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("❌ Error fetching recent feedback: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(java.util.Collections.emptyList());
        }
    }

    /**
     * Fetch latest feedback entries for given conversation IDs
     */
    @GetMapping("/feedback/by-conversation")
    @ResponseBody
    public ResponseEntity<Map<Long, Map<String, Object>>> feedbackByConversation(@RequestParam("ids") String idsCsv) {
        try {
            if (idsCsv == null || idsCsv.isBlank()) {
                return ResponseEntity.ok(java.util.Collections.emptyMap());
            }
            String[] parts = idsCsv.split(",");
            java.util.List<Long> ids = new java.util.ArrayList<>();
            for (String p : parts) {
                try { ids.add(Long.parseLong(p.trim())); } catch (NumberFormatException ignore) {}
            }
            if (ids.isEmpty()) {
                return ResponseEntity.ok(java.util.Collections.emptyMap());
            }
            java.util.List<Feedback> list = feedbackRepository.findByConversationIdInOrderByTimestampDesc(ids);
            java.util.Map<Long, Map<String, Object>> result = new java.util.HashMap<>();
            for (Feedback f : list) {
                // keep the first (latest) for each conversation
                if (!result.containsKey(f.getConversationId())) {
                    Map<String, Object> m = new java.util.HashMap<>();
                    m.put("id", f.getId());
                    m.put("timestamp", f.getTimestamp());
                    m.put("conversationId", f.getConversationId());
                    m.put("rating", f.getRating());
                    m.put("comment", f.getComment() != null ? f.getComment() : "");
                    result.put(f.getConversationId(), m);
                }
            }
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("❌ Error fetching feedback by conversation: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(java.util.Collections.emptyMap());
        }
    }

    /**
     * OAuth callback endpoint
     * Receives authorization code and exchanges it for access tokens
     */
    @GetMapping("/oauth/callback")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> oauthCallback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String error,
            @RequestParam(required = false) String error_description) {
        
        Map<String, Object> response = new HashMap<>();
        
        try {
            // Check for errors from OAuth provider
            if (error != null) {
                logger.error("❌ OAuth error: {} - {}", error, error_description);
                response.put("success", false);
                response.put("error", error);
                response.put("error_description", error_description);
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
            }
            
            // Check if authorization code was provided
            if (code == null || code.trim().isEmpty()) {
                logger.error("❌ No authorization code received");
                response.put("success", false);
                response.put("error", "No authorization code received");
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
            }
            
            logger.info("✅ Received authorization code");
            logger.info("🔄 Exchanging code for access tokens...");
            
            // Exchange authorization code for tokens
            boolean success = sharePointService.exchangeCodeForTokens(code);
            
            if (success) {
                logger.info("✅ OAuth authentication successful!");
                response.put("success", true);
                response.put("message", "Successfully authenticated with Microsoft. You can now access SharePoint content.");
                response.put("next_steps", "Use /api/admin/sharepoint/re-embed to ingest SharePoint content");
                return ResponseEntity.ok(response);
            } else {
                logger.error("❌ Failed to exchange authorization code for tokens");
                response.put("success", false);
                response.put("error", "Failed to exchange authorization code for tokens");
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
            }
            
        } catch (Exception e) {
            logger.error("❌ Error in OAuth callback: {}", e.getMessage(), e);
            response.put("success", false);
            response.put("error", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
        }
    }
    
    /**
     * Get system statistics
     */
    @GetMapping("/stats")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getStats() {
        try {
            Map<String, Object> stats = sharePointService.getStats();
            return ResponseEntity.ok(stats);
        } catch (Exception e) {
            logger.error("❌ Error getting stats: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", e.getMessage()));
        }
    }
    
    /**
     * Test SharePoint connection
     */
    @GetMapping("/sharepoint/test")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> testSharePointConnection() {
        try {
            Map<String, Object> result = sharePointService.testConnection();
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("❌ Error testing SharePoint connection: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", e.getMessage()));
        }
    }
    
    /**
     * Re-embed all SharePoint content (full process)
     */
    @PostMapping("/sharepoint/re-embed")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> reEmbedSharePointContent() {
        try {
            logger.info("🔄 Starting SharePoint content re-embedding...");
            sharePointService.reEmbedAllContent();
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Successfully re-embedded SharePoint content");
            response.put("totalDocuments", documentRepository.count());
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error re-embedding SharePoint content: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }
    
    /**
     * Resume embedding from where it stopped
     */
    @PostMapping("/sharepoint/resume-embed")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> resumeEmbedding() {
        try {
            logger.info("▶️ Resuming SharePoint content embedding...");
            sharePointService.resumeEmbedding();
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Successfully resumed embedding process");
            response.put("totalDocuments", documentRepository.count());
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error resuming embedding: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }
    
    /**
     * Incremental embedding - only embed new/updated documents
     */
    @PostMapping("/sharepoint/incremental-embed")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> incrementalEmbedding() {
        try {
            logger.info("🔄 Starting incremental SharePoint embedding...");
            sharePointService.incrementalEmbedding();
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Successfully completed incremental embedding");
            response.put("totalDocuments", documentRepository.count());
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error in incremental embedding: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }
    

    
    /**
     * Get list of all embedded documents and webpages
     * Optimized: Only fetches metadata (no content/embeddings) to prevent OutOfMemoryError
     */
    @GetMapping("/documents")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getEmbeddedDocuments() {
        try {
            // Use native query to get only metadata (excludes content and embedding fields)
            @SuppressWarnings("unchecked")
            java.util.List<Object[]> metadataResults = documentRepository.findUniqueDocumentsMetadata();
            
            // Count total chunks separately (lightweight query)
            long totalChunks = documentRepository.count();
            
            Map<String, Map<String, Object>> uniqueDocuments = new HashMap<>();
            Map<String, Map<String, Object>> uniqueWebpages = new HashMap<>();
            
            for (Object[] row : metadataResults) {
                String sourceUrl = (String) row[0];
                String title = (String) row[1];
                String documentType = (String) row[2];
                String country = (String) row[3];
                java.time.LocalDateTime lastUpdated = convertToLocalDateTime(row[4]);
                
                Map<String, Object> itemInfo = new HashMap<>();
                itemInfo.put("title", cleanDocumentTitle(title));
                itemInfo.put("url", sourceUrl);
                itemInfo.put("type", documentType);
                itemInfo.put("country", country);
                itemInfo.put("lastUpdated", lastUpdated);
                
                // Separate documents from webpages based on type
                if (documentType != null && documentType.contains("Page")) {
                    if (!uniqueWebpages.containsKey(sourceUrl)) {
                        uniqueWebpages.put(sourceUrl, itemInfo);
                    }
                } else {
                    if (!uniqueDocuments.containsKey(sourceUrl)) {
                        uniqueDocuments.put(sourceUrl, itemInfo);
                    }
                }
            }
            
            // Get last re-embed time
            java.time.LocalDateTime lastReEmbed = documentRepository.findMostRecentUpdateTime();
            
            Map<String, Object> response = new HashMap<>();
            response.put("totalItems", uniqueDocuments.size() + uniqueWebpages.size());
            response.put("totalChunks", totalChunks);
            response.put("documents", uniqueDocuments.values());
            response.put("webpages", uniqueWebpages.values());
            response.put("documentCount", uniqueDocuments.size());
            response.put("webpageCount", uniqueWebpages.size());
            response.put("lastReEmbed", lastReEmbed);
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error getting embedded documents: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Get detailed list of all unique documents with file types (one row per document/page)
     * Optimized: Only fetches metadata (no content/embeddings) to prevent OutOfMemoryError
     */
    @GetMapping("/documents/list")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> getDocumentsList() {
        try {
            // Use native query to get only metadata (excludes content and embedding fields)
            @SuppressWarnings("unchecked")
            java.util.List<Object[]> metadataResults = documentRepository.findUniqueDocumentsMetadata();
            
            // Group by sourceUrl to get unique documents (one row per document/page)
            Map<String, Map<String, Object>> uniqueDocs = new HashMap<>();
            
            for (Object[] row : metadataResults) {
                String sourceUrl = (String) row[0];
                String title = (String) row[1];
                String documentType = (String) row[2];
                java.time.LocalDateTime lastUpdated = convertToLocalDateTime(row[4]);
                
                if (!uniqueDocs.containsKey(sourceUrl)) {
                    Map<String, Object> docInfo = new HashMap<>();
                    // Clean title: remove [SharePoint] prefix and (Part X) suffix
                    String cleanTitle = cleanDocumentTitle(title);
                    docInfo.put("title", cleanTitle);
                    docInfo.put("url", sourceUrl);
                    docInfo.put("fileType", extractFileType(sourceUrl, documentType));
                    docInfo.put("lastUpdated", lastUpdated);
                    uniqueDocs.put(sourceUrl, docInfo);
                }
            }
            
            // Convert to list and sort by lastUpdated (newest first)
            List<Map<String, Object>> result = new java.util.ArrayList<>(uniqueDocs.values());
            result.sort((a, b) -> {
                java.time.LocalDateTime dateA = (java.time.LocalDateTime) a.get("lastUpdated");
                java.time.LocalDateTime dateB = (java.time.LocalDateTime) b.get("lastUpdated");
                if (dateA == null || dateB == null) return 0;
                return dateB.compareTo(dateA);
            });
            
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("❌ Error getting documents list: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(java.util.Collections.emptyList());
        }
    }

    /**
     * Exclude/remove a document and all its chunks from the database
     */
    @DeleteMapping("/documents/exclude")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> excludeDocument(@RequestParam String sourceUrl) {
        try {
            if (sourceUrl == null || sourceUrl.trim().isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Source URL is required"));
            }
            
            // Count chunks before deletion
            long chunkCount = documentRepository.countChunksBySourceUrl(sourceUrl);
            
            // Delete all chunks for this sourceUrl
            documentRepository.deleteBySourceUrl(sourceUrl);
            
            logger.info("🗑️ Excluded document: {} (removed {} chunks)", sourceUrl, chunkCount);
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Document excluded successfully");
            response.put("chunksRemoved", chunkCount);
            response.put("sourceUrl", sourceUrl);
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error excluding document: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }

    /**
     * Clean document title by removing [SharePoint] prefix and (Part X) suffix
     */
    private String cleanDocumentTitle(String title) {
        if (title == null) return "";
        
        // Remove [SharePoint] prefix
        String cleaned = title.replaceFirst("^\\[SharePoint\\]\\s*", "");
        
        // Remove (Part X) suffix where X is any number
        cleaned = cleaned.replaceFirst("\\s*\\(Part\\s+\\d+\\)$", "");
        
        return cleaned.trim();
    }

    /**
     * Extract file type from URL or document type
     */
    private String extractFileType(String sourceUrl, String documentType) {
        if (sourceUrl == null) return "Unknown";
        
        // Check if it's a SharePoint page
        if (documentType != null && documentType.contains("Page")) {
            return "SharePoint Page";
        }
        
        // Extract file extension from URL
        String urlLower = sourceUrl.toLowerCase();
        if (urlLower.contains(".pdf")) return "PDF";
        if (urlLower.contains(".docx") || urlLower.contains(".doc")) return "Word";
        if (urlLower.contains(".xlsx") || urlLower.contains(".xls")) return "Excel";
        if (urlLower.contains(".pptx") || urlLower.contains(".ppt")) return "PowerPoint";
        if (urlLower.contains(".txt")) return "Text";
        if (urlLower.contains(".html") || urlLower.contains(".htm")) return "HTML";
        if (urlLower.contains(".md")) return "Markdown";
        if (urlLower.contains(".csv")) return "CSV";
        if (urlLower.contains(".json")) return "JSON";
        
        // Check for SharePoint-specific patterns
        if (urlLower.contains("/sites/") || urlLower.contains("sharepoint.com")) {
            return "SharePoint Page";
        }
        
        // Fallback to document type if available
        if (documentType != null && !documentType.isEmpty()) {
            return documentType;
        }
        
        return "Unknown";
    }
    
    /**
     * Analyze content coverage - what's embedded vs available
     * Optimized: Only fetches metadata to prevent OutOfMemoryError
     */
    @GetMapping("/coverage")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> analyzeCoverage() {
        try {
            // Use lightweight metadata query instead of loading all documents
            @SuppressWarnings("unchecked")
            java.util.List<Object[]> metadataResults = documentRepository.findUniqueDocumentsMetadata();
            
            long totalChunks = documentRepository.count();
            Set<String> uniqueUrls = new HashSet<>();
            Map<String, Integer> embeddedByType = new HashMap<>();
            Map<String, Integer> embeddedBySite = new HashMap<>();
            
            for (Object[] row : metadataResults) {
                String sourceUrl = (String) row[0];
                String documentType = (String) row[2];
                
                uniqueUrls.add(sourceUrl);
                embeddedByType.put(documentType, embeddedByType.getOrDefault(documentType, 0) + 1);
                
                String site = extractSiteFromUrl(sourceUrl);
                embeddedBySite.put(site, embeddedBySite.getOrDefault(site, 0) + 1);
            }
            
            // Expected content from screenshot analysis
            Map<String, Object> expectedContent = new HashMap<>();
            expectedContent.put("PeopleandCulture_Documents", 82);
            expectedContent.put("PeopleandCulture_SitePages", 52);
            expectedContent.put("PeopleandCulture_RoleDescriptions", 167);
            expectedContent.put("PeopleandCulture_Onboarding", 16);
            expectedContent.put("PeopleandCulture_B2BRoles", 9);
            expectedContent.put("PeopleandCulture_WorkingEnvironment", 17);
            expectedContent.put("PeopleandCulture_ProjectLINK", 5);
            expectedContent.put("PeopleandCulture_PeopleDevelopment", 4);
            expectedContent.put("AllHRteam_EstimatedDocs", 50); // Estimated
            
            Map<String, Object> response = new HashMap<>();
            response.put("totalEmbedded", totalChunks);
            response.put("uniqueDocuments", uniqueUrls.size());
            response.put("embeddedByType", embeddedByType);
            response.put("embeddedBySite", embeddedBySite);
            response.put("expectedFromSharePoint", expectedContent);
            response.put("coverageAnalysis", "Compare embedded counts with expected SharePoint content");
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            logger.error("❌ Error analyzing coverage: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", e.getMessage()));
        }
    }
    
    private String extractSiteFromUrl(String url) {
        if (url == null) return "unknown";
        if (url.contains("/sites/PeopleandCulture")) return "PeopleandCulture";
        if (url.contains("/sites/AllHRteam")) return "AllHRteam";
        return "other";
    }
    
    /**
     * Convert database timestamp to LocalDateTime
     * Handles both java.sql.Timestamp (from native queries) and LocalDateTime (from JPQL queries)
     */
    private java.time.LocalDateTime convertToLocalDateTime(Object timestamp) {
        if (timestamp == null) {
            return null;
        }
        if (timestamp instanceof java.time.LocalDateTime) {
            return (java.time.LocalDateTime) timestamp;
        }
        if (timestamp instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) timestamp).toLocalDateTime();
        }
        if (timestamp instanceof java.util.Date) {
            return java.time.LocalDateTime.ofInstant(
                ((java.util.Date) timestamp).toInstant(),
                java.time.ZoneId.systemDefault()
            );
        }
        throw new IllegalArgumentException("Cannot convert " + timestamp.getClass() + " to LocalDateTime");
    }
    
    /**
     * Health check endpoint
     */
    @GetMapping("/health")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> health = new HashMap<>();
        health.put("status", "UP");
        health.put("timestamp", System.currentTimeMillis());
        health.put("documentsCount", documentRepository.count());
        return ResponseEntity.ok(health);
    }
    
    /**
     * Extract text from uploaded file
     */
    @PostMapping("/extract-file-text")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> extractFileText(@RequestParam("file") MultipartFile file) {
        try {
            if (file.isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "File is empty"));
            }
            
            logger.info("📄 Extracting text from uploaded file: {} ({} bytes)", 
                       file.getOriginalFilename(), file.getSize());
            
            // Extract text using Apache Tika
            byte[] fileBytes = file.getBytes();
            String extractedText = extractTextFromFileBytes(fileBytes, file.getOriginalFilename());
            
            if (extractedText == null || extractedText.trim().isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Could not extract text from file. The file may be empty, corrupted, or in an unsupported format."));
            }
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("extractedText", extractedText);
            response.put("fileName", file.getOriginalFilename());
            response.put("fileSize", file.getSize());
            response.put("extractedLength", extractedText.length());
            
            logger.info("✅ Extracted {} characters from {}", extractedText.length(), file.getOriginalFilename());
            
            return ResponseEntity.ok(response);
            
        } catch (Exception e) {
            logger.error("❌ Error extracting text from file: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }
    
    /**
     * Extract text from file bytes using Apache Tika
     */
    private String extractTextFromFileBytes(byte[] fileBytes, String fileName) {
        try {
            // Skip empty or very small files
            if (fileBytes == null || fileBytes.length < 10) {
                logger.debug("⚠️ File too small to extract content: {}", fileName);
                return null;
            }
            
            logger.debug("🔍 Extracting from {} bytes, file: {}", fileBytes.length, fileName);
            
            // Use Apache Tika to extract text from any format
            Tika tika = new Tika();
            tika.setMaxStringLength(200000); // Increase max length for large documents
            
            String extractedText = tika.parseToString(new ByteArrayInputStream(fileBytes));
            
            if (extractedText != null && !extractedText.trim().isEmpty()) {
                // Clean up the text - preserve some structure but normalize whitespace
                extractedText = extractedText
                    .replaceAll("\\r\\n", "\n")  // Normalize line endings
                    .replaceAll("\\r", "\n")      // Normalize line endings
                    .replaceAll("\\t", " ")       // Replace tabs with spaces
                    .replaceAll(" {2,}", " ")     // Multiple spaces to single space
                    .replaceAll("\\n{3,}", "\n\n") // Multiple newlines to double newline
                    .trim();
                
                // Limit content size
                if (extractedText.length() > 100000) {
                    extractedText = extractedText.substring(0, 100000) + "\n...[content truncated]";
                }
                
                // Validate that we extracted meaningful content (not just metadata)
                if (extractedText.length() < 20) {
                    logger.debug("⚠️ Extracted text too short from {}: only {} characters", 
                               fileName, extractedText.length());
                    return null;
                }
                
                logger.debug("✅ Extracted {} characters from {}", extractedText.length(), fileName);
                return extractedText;
            } else {
                logger.debug("⚠️ Tika extracted no text from {}", fileName);
            }
        } catch (TikaException e) {
            logger.debug("⚠️ Tika parsing error for {}: {}", fileName, e.getMessage());
        } catch (Exception e) {
            logger.debug("⚠️ Could not extract text from {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Save manual knowledge content to database
     * Generic endpoint for adding any knowledge manually (self-knowledge, missed documents, etc.)
     */
    @PostMapping("/manual-knowledge")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> saveManualKnowledge(@RequestBody Map<String, String> request) {
        try {
            String title = request.get("title");
            String type = request.get("type");
            String country = request.get("country");
            String sourceUrl = request.get("sourceUrl");
            String content = request.get("content");
            
            // Validation
            if (title == null || title.trim().isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Title cannot be empty"));
            }
            
            if (type == null || type.trim().isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Document type cannot be empty"));
            }
            
            if (content == null || content.trim().isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Content cannot be empty"));
            }
            
            // Default values
            if (country == null || country.trim().isEmpty()) {
                country = "General";
            }
            
            if (sourceUrl == null || sourceUrl.trim().isEmpty()) {
                sourceUrl = "admin-panel://" + title.toLowerCase().replaceAll("[^a-z0-9]+", "-");
            }
            
            logger.info("💾 Saving manual knowledge: '{}' (Type: {}, Country: {}) - {} chars", 
                       title, type, country, content.length());
            
            // Step 1: Chunk the content with page references if file bytes are provided
            // Check if we have file bytes in the request (for page extraction)
            byte[] fileBytes = null;
            String fileBytesBase64 = request.get("fileBytes");
            if (fileBytesBase64 != null && !fileBytesBase64.trim().isEmpty()) {
                try {
                    fileBytes = Base64.getDecoder().decode(fileBytesBase64);
                    logger.info("📄 Received file bytes for page extraction: {} bytes (type: {})", fileBytes.length, type);
                } catch (Exception e) {
                    logger.warn("⚠️ Could not decode file bytes, proceeding without page extraction: {}", e.getMessage());
                }
            } else {
                logger.info("ℹ️ No file bytes provided, page extraction will not be available");
            }
            
            // Use page-aware chunking if we have file bytes and it's a supported format
            List<ChunkWithPageRef> chunksWithRefs = createChunksWithPageReferences(
                content, title, fileBytes, type);
            logger.info("📊 Created {} chunks from content", chunksWithRefs.size());
            
            // Count how many chunks have page references
            long chunksWithPageRefs = chunksWithRefs.stream()
                .filter(chunk -> chunk.pageReference != null && !chunk.pageReference.trim().isEmpty())
                .count();
            if (chunksWithPageRefs > 0) {
                logger.info("✅ {} chunks have page references", chunksWithPageRefs);
            } else if (fileBytes != null) {
                logger.warn("⚠️ File bytes provided but no page references extracted - check document type and extraction logic");
            }
            
            if (chunksWithRefs.isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "error", "Failed to create chunks from content"));
            }
            
            // Step 2: Generate embeddings (outside transaction - this is the slow part)
            logger.info("🔄 Generating embeddings for {} chunks...", chunksWithRefs.size());
            List<Document> documents = new ArrayList<>();
            for (int i = 0; i < chunksWithRefs.size(); i++) {
                ChunkWithPageRef chunkRef = chunksWithRefs.get(i);
                String chunkContent = chunkRef.content;
                
                // Generate embedding (this can take time - no DB connection needed)
                double[] embeddingArray = embeddingService.generateEmbedding(chunkContent);
                if (embeddingArray == null || embeddingArray.length == 0) {
                    logger.warn("⚠️ Failed to generate embedding for chunk {}/{}", i + 1, chunksWithRefs.size());
                    continue;
                }
                
                // Create document with "Admin Panel" prefix in document type
                Document document = new Document();
                String docTitle = chunksWithRefs.size() > 1 
                    ? String.format("[Admin Panel] %s (Part %d)", title, i + 1)
                    : String.format("[Admin Panel] %s", title);
                document.setTitle(truncate(docTitle, 1000));
                document.setContent(sanitizeForPostgres(chunkContent));
                document.setSourceUrl(sanitizeForPostgres(truncate(sourceUrl, 2048)));
                document.setEmbedding(Arrays.toString(embeddingArray));
                document.setCountry(sanitizeForPostgres(truncate(country, 100)));
                // Document type format: "Admin Panel - [File Type]" for clarity
                String documentType = "Admin Panel - " + type;
                document.setDocumentType(sanitizeForPostgres(truncate(documentType, 100)));
                document.setChunkIndex(i);
                document.setChecksum(truncate(String.valueOf(chunkContent.hashCode()), 500));
                document.setLastUpdated(java.time.LocalDateTime.now());
                
                // Set page reference if available
                if (chunkRef.pageReference != null && !chunkRef.pageReference.trim().isEmpty()) {
                    document.setPageReference(sanitizeForPostgres(truncate(chunkRef.pageReference, 100)));
                    logger.debug("📄 Set page reference for chunk {}: {}", i + 1, chunkRef.pageReference);
                }
                
                documents.add(document);
                
                // Log progress for large batches
                if ((i + 1) % 50 == 0) {
                    logger.info("📊 Generated embeddings for {}/{} chunks", i + 1, chunksWithRefs.size());
                }
            }
            
            logger.info("✅ Generated embeddings for {} documents, saving to database...", documents.size());
            
            // Step 3: Save to database (in transaction - this is fast)
            if (!documents.isEmpty()) {
                saveDocumentsInTransaction(documents, title, type);
            }
            
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Knowledge saved successfully");
            response.put("chunksCreated", documents.size());
            response.put("totalChars", content.length());
            response.put("documentType", "Admin Panel - " + type);
            
            return ResponseEntity.ok(response);
            
        } catch (Exception e) {
            logger.error("❌ Error saving manual knowledge: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("success", false, "error", e.getMessage()));
        }
    }
    
    /**
     * Save documents to database in a transaction.
     * This method is separate to avoid holding DB connection during embedding generation.
     * Uses TransactionTemplate for programmatic transaction management.
     */
    private void saveDocumentsInTransaction(List<Document> documents, String title, String type) {
        transactionTemplate.execute(status -> {
            documentRepository.saveAll(documents);
            documentRepository.flush();
            logger.info("✅ Saved {} chunks to database (Title: '{}', Type: 'Admin Panel - {}')", 
                       documents.size(), title, type);
            return null;
        });
    }
    
    /**
     * Helper class to represent a chunk with its page/sheet/slide reference
     */
    private static class ChunkWithPageRef {
        final String content;
        final String pageReference;
        
        ChunkWithPageRef(String content, String pageReference) {
            this.content = content;
            this.pageReference = pageReference;
        }
    }
    
    /**
     * Create chunks with page references for documents that support it
     */
    private List<ChunkWithPageRef> createChunksWithPageReferences(
            String content, String title, byte[] fileBytes, String documentType) {
        
        List<ChunkWithPageRef> chunks = new ArrayList<>();
        
        // Try to extract with page references if we have raw bytes and it's a supported format
        if (fileBytes != null && fileBytes.length > 0 && documentType != null) {
            String docType = DocumentPageExtractor.getDocumentType(null, title);
            // Also check documentType from request
            if (documentType != null) {
                String lowerType = documentType.toLowerCase();
                if (lowerType.contains("pdf")) docType = "pdf";
                else if (lowerType.contains("word")) docType = "word";
                else if (lowerType.contains("excel")) docType = "excel";
                else if (lowerType.contains("powerpoint")) docType = "powerpoint";
            }
            
            try {
                List<DocumentPageExtractor.ChunkWithReference> pageChunks = null;
                
                switch (docType) {
                    case "pdf":
                        pageChunks = DocumentPageExtractor.extractPdfWithPages(fileBytes, title);
                        break;
                    case "word":
                        pageChunks = DocumentPageExtractor.extractWordWithPages(fileBytes, title);
                        break;
                    case "excel":
                        pageChunks = DocumentPageExtractor.extractExcelWithSheets(fileBytes, title);
                        break;
                    case "powerpoint":
                        pageChunks = DocumentPageExtractor.extractPowerPointWithSlides(fileBytes, title);
                        break;
                }
                
                if (pageChunks != null && !pageChunks.isEmpty()) {
                    // Further chunk each page/sheet/slide if needed
                    int optimalChunkSize = analyzeContentDensity(content);
                    
                    for (DocumentPageExtractor.ChunkWithReference pageChunk : pageChunks) {
                        String pageContent = pageChunk.getContent();
                        String pageRef = pageChunk.getPageReference();
                        
                        // If page content is small enough, use it as-is
                        if (pageContent.length() <= optimalChunkSize) {
                            chunks.add(new ChunkWithPageRef(pageContent, pageRef));
                        } else {
                            // Further chunk the page content
                            List<String> subChunks = chunkContent(pageContent, title, optimalChunkSize);
                            for (String subChunk : subChunks) {
                                chunks.add(new ChunkWithPageRef(subChunk, pageRef));
                            }
                        }
                    }
                    
                    if (!chunks.isEmpty()) {
                        logger.debug("✅ Created {} chunks with page references for: {}", chunks.size(), title);
                        return chunks;
                    }
                }
            } catch (Exception e) {
                logger.debug("⚠️ Error extracting page references for {}: {}, falling back to regular chunking", 
                           title, e.getMessage());
            }
        }
        
        // Fallback: regular chunking without page references
        List<String> regularChunks = createSmartChunks(content, title);
        for (String chunk : regularChunks) {
            chunks.add(new ChunkWithPageRef(chunk, null));
        }
        
        return chunks;
    }
    
    /**
     * Helper method to create smart chunks (reusing SharePointService logic)
     */
    private List<String> createSmartChunks(String content, String title) {
        // Analyze content density to determine optimal chunk size
        int optimalChunkSize = analyzeContentDensity(content);
        
        logger.debug("📊 Content analysis for '{}': {} chars, optimal chunk size: {}", 
                    title, content.length(), optimalChunkSize);
        
        return chunkContent(content, title, optimalChunkSize);
    }
    
    /**
     * Analyze content to determine optimal chunk size
     */
    private int analyzeContentDensity(String content) {
        int wordCount = content.split("\\s+").length;
        int charCount = content.length();
        
        double tokensPerChar = (double) wordCount * 1.3 / charCount;
        int maxChars = (int) (5000 / tokensPerChar);
        
        return Math.max(3000, Math.min(maxChars, 8000));
    }
    
    /**
     * Chunk content with specified maximum size
     * IMPROVED: Merges very small chunks to avoid tiny fragments that contain no useful information
     */
    private List<String> chunkContent(String content, String title, int maxCharsPerChunk) {
        List<String> chunks = new ArrayList<>();
        int minChunkSize = 200; // Minimum meaningful chunk size (increased from implicit 0)
        
        String[] paragraphs = content.split("\\n\\s*\\n");
        
        for (String paragraph : paragraphs) {
            paragraph = paragraph.trim();
            if (paragraph.isEmpty()) continue;
            
            if (paragraph.length() > maxCharsPerChunk) {
                String[] sentences = paragraph.split("(?<=[.!?])\\s+");
                StringBuilder currentChunk = new StringBuilder();
                
                for (String sentence : sentences) {
                    if (currentChunk.length() + sentence.length() > maxCharsPerChunk) {
                        if (currentChunk.length() > 0) {
                            chunks.add(currentChunk.toString().trim());
                            currentChunk = new StringBuilder();
                        }
                        
                        if (sentence.length() > maxCharsPerChunk) {
                            List<String> subChunks = splitLongText(sentence, maxCharsPerChunk);
                            chunks.addAll(subChunks);
                        } else {
                            currentChunk.append(sentence).append(" ");
                        }
                    } else {
                        currentChunk.append(sentence).append(" ");
                    }
                }
                
                if (currentChunk.length() > 0) {
                    chunks.add(currentChunk.toString().trim());
                }
            } else {
                chunks.add(paragraph);
            }
        }
        
        if (chunks.isEmpty()) {
            if (content.length() > maxCharsPerChunk) {
                List<String> subChunks = splitLongText(content, maxCharsPerChunk);
                chunks.addAll(subChunks);
            } else {
                chunks.add(content);
            }
        }
        
        // Post-process: Merge very small chunks (< minChunkSize) with adjacent chunks
        // This prevents tiny fragments that contain no useful information
        List<String> mergedChunks = new ArrayList<>();
        StringBuilder accumulator = new StringBuilder();
        
        for (String chunk : chunks) {
            chunk = chunk.trim();
            if (chunk.isEmpty()) continue;
            
            if (chunk.length() < minChunkSize && accumulator.length() + chunk.length() < maxCharsPerChunk) {
                // Merge small chunk with accumulator
                if (accumulator.length() > 0) {
                    accumulator.append(" ");
                }
                accumulator.append(chunk);
            } else {
                // Flush accumulator if it has content
                if (accumulator.length() > 0) {
                    mergedChunks.add(accumulator.toString().trim());
                    accumulator = new StringBuilder();
                }
                
                // Add current chunk
                if (chunk.length() < minChunkSize) {
                    // Still too small, try to merge with next chunk or add to accumulator
                    accumulator.append(chunk);
                } else {
                    mergedChunks.add(chunk);
                }
            }
        }
        
        // Flush any remaining accumulator
        if (accumulator.length() > 0) {
            mergedChunks.add(accumulator.toString().trim());
        }
        
        // Final validation: ensure no empty chunks
        mergedChunks.removeIf(String::isEmpty);
        
        logger.debug("📊 Chunking '{}': {} original chunks -> {} merged chunks (min size: {} chars)", 
            title, chunks.size(), mergedChunks.size(), minChunkSize);
        
        return mergedChunks.isEmpty() ? chunks : mergedChunks; // Fallback to original if merge failed
    }
    
    /**
     * Split very long text into smaller chunks
     */
    private List<String> splitLongText(String text, int maxChars) {
        List<String> chunks = new ArrayList<>();
        String[] words = text.split("\\s+");
        StringBuilder currentChunk = new StringBuilder();
        
        for (String word : words) {
            if (currentChunk.length() + word.length() + 1 > maxChars) {
                if (currentChunk.length() > 0) {
                    chunks.add(currentChunk.toString().trim());
                    currentChunk = new StringBuilder();
                }
                
                if (word.length() > maxChars) {
                    chunks.add(word.substring(0, maxChars - 3) + "...");
                } else {
                    currentChunk.append(word).append(" ");
                }
            } else {
                currentChunk.append(word).append(" ");
            }
        }
        
        if (currentChunk.length() > 0) {
            chunks.add(currentChunk.toString().trim());
        }
        
        return chunks;
    }
    
    /**
     * Sanitize string for PostgreSQL (basic sanitization)
     */
    private String sanitizeForPostgres(String input) {
        if (input == null) return "";
        // Remove null bytes and other problematic characters
        return input.replace("\u0000", "").trim();
    }
    
    /**
     * Truncate string to max length
     */
    private String truncate(String input, int maxLength) {
        if (input == null) return "";
        if (input.length() <= maxLength) return input;
        return input.substring(0, maxLength - 3) + "...";
    }
}
