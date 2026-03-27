package dev.rag.ragassistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.net.URLEncoder;
import java.io.File;
import java.io.ByteArrayInputStream;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;

/**
 * Simplified SharePoint service using Graph API
 * - Fetches content from SharePoint using Graph API
 * - Creates embeddings for all found content
 * - No web crawling - uses API only
 */
@Service
public class SharePointService {
    
    private static final Logger logger = LoggerFactory.getLogger(SharePointService.class);
    
    @Autowired
    private DocumentRepository documentRepository;
    
    @Autowired
    private OpenAIEmbeddingService embeddingService;
    
    @Value("${azure.client-id:}")
    private String clientId;

    @Value("${azure.tenant-id:}")
    private String tenantId;

    @Value("${azure.client-secret:}")
    private String clientSecret;

    @Value("${sharepoint.base-url:}")
    private String sharePointBaseUrl;

    @Value("${sharepoint.site-url:}")
    private String sharePointSiteUrl;
    
    private final RestTemplate restTemplate = new RestTemplate();
    private String accessToken;
    private String refreshToken;
    private long tokenExpiryTime;
    private String codeVerifier;
    private String codeChallenge;
    
    // Token persistence file
    private static final String TOKEN_FILE = "sharepoint_tokens.json";
    
    /**
     * Generate PKCE code verifier and challenge
     */
    private void generatePKCE() {
        try {
            // Generate random code verifier (43-128 characters)
            SecureRandom random = new SecureRandom();
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            codeVerifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            
            // Generate code challenge (SHA256 hash of verifier)
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(codeVerifier.getBytes(StandardCharsets.UTF_8));
            codeChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            
            logger.info("🔐 Generated PKCE code verifier and challenge");
        } catch (Exception e) {
            logger.error("❌ Error generating PKCE: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to generate PKCE", e);
        }
    }
    
    /**
     * Generate OAuth 2.0 authorization URL for user login with PKCE
     */
    public String generateOAuthUrl() {
        try {
            // Generate PKCE parameters
            generatePKCE();
            
            String state = UUID.randomUUID().toString();
            String scope = "https://graph.microsoft.com/Sites.Read.All https://graph.microsoft.com/Files.Read.All offline_access";
            String redirectUri = "http://localhost:8080/api/admin/oauth/callback";
            
            String authUrl = String.format(
                "https://login.microsoftonline.com/%s/oauth2/v2.0/authorize?" +
                "client_id=%s&response_type=code&redirect_uri=%s&scope=%s&state=%s" +
                "&code_challenge=%s&code_challenge_method=S256",
                tenantId, clientId, 
                URLEncoder.encode(redirectUri, "UTF-8"), 
                URLEncoder.encode(scope, "UTF-8"), 
                state,
                URLEncoder.encode(codeChallenge, "UTF-8"));
            
            logger.info("🔗 Generated OAuth authorization URL with PKCE");
            return authUrl;
        } catch (Exception e) {
            logger.error("❌ Error generating OAuth URL: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to generate OAuth URL", e);
        }
    }
    
    /**
     * Exchange authorization code for access and refresh tokens
     */
    public boolean exchangeCodeForTokens(String authorizationCode) {
        try {
            logger.info("🔄 Exchanging authorization code for tokens...");
            
            String tokenUrl = String.format("https://login.microsoftonline.com/%s/oauth2/v2.0/token", tenantId);
            String redirectUri = "http://localhost:8080/api/admin/oauth/callback";
            
            // Build request body
            String body = String.format(
                "client_id=%s&scope=%s&code=%s&redirect_uri=%s&grant_type=authorization_code&code_verifier=%s&client_secret=%s",
                clientId,
                URLEncoder.encode("https://graph.microsoft.com/Sites.Read.All https://graph.microsoft.com/Files.Read.All offline_access", "UTF-8"),
                authorizationCode,
                URLEncoder.encode(redirectUri, "UTF-8"),
                codeVerifier,
                URLEncoder.encode(clientSecret, "UTF-8"));
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            
            HttpEntity<String> entity = new HttpEntity<>(body, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                tokenUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> tokenResponse = response.getBody();
                
                accessToken = (String) tokenResponse.get("access_token");
                refreshToken = (String) tokenResponse.get("refresh_token");
                
                // Calculate expiry time
                Integer expiresIn = (Integer) tokenResponse.get("expires_in");
                if (expiresIn != null) {
                    tokenExpiryTime = System.currentTimeMillis() + (expiresIn * 1000L);
                }
                
                logger.info("✅ Successfully obtained OAuth tokens");
                logger.info("🔑 Access token expires in: {} seconds", expiresIn);
                
                // Save tokens for persistence
                saveTokens();
                
                return true;
            } else {
                logger.error("❌ Failed to exchange code for tokens. Status: {}", response.getStatusCode());
                return false;
            }
            
        } catch (Exception e) {
            logger.error("❌ Error exchanging code for tokens: {}", e.getMessage(), e);
            return false;
        }
    }
    
    /**
     * Re-embed all SharePoint content using Graph API
     * Two-phase approach: Download first, then embed
     */
    public void reEmbedAllContent() {
        logger.info("🔄 Starting SharePoint content ingestion...");
        
        try {
            // Step 1: Clear all existing documents
            clearAllDocuments();
            
            // Step 2: Download all content first
            List<SharePointItem> items = downloadAllContent();
            
            if (items.isEmpty()) {
                logger.warn("⚠️ No content found in SharePoint site");
                return;
            }
            
            // Step 3: Process and embed all downloaded content
            embedAllContent(items);
            
            logger.info("✅ Successfully ingested and embedded content ({} items)", items.size());
            
        } catch (Exception e) {
            logger.error("❌ Error ingesting content: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to ingest content", e);
        }
    }
    
    /**
     * Resume embedding from where it stopped
     * Only embeds items that don't already exist in the database
     */
    public void resumeEmbedding() {
        logger.info("▶️ Resuming SharePoint content embedding...");
        
        try {
            // Step 1: Download all content first
            List<SharePointItem> items = downloadAllContent();
            
            if (items.isEmpty()) {
                logger.warn("⚠️ No content found in SharePoint site");
                return;
            }
            
            // Step 2: Process and embed only items that don't exist yet
            embedAllContentResuming(items);
            
            logger.info("✅ Successfully resumed embedding process ({} items processed)", items.size());
            
        } catch (Exception e) {
            logger.error("❌ Error resuming embedding: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to resume embedding", e);
        }
    }
    
    /**
     * Incremental embedding - only embed new/updated documents
     * Only embeds items that don't already exist in the database
     */
    public void incrementalEmbedding() {
        logger.info("🔄 Starting incremental SharePoint embedding...");
        
        try {
            // Step 1: Download all content first
            List<SharePointItem> items = downloadAllContent();
            
            if (items.isEmpty()) {
                logger.warn("⚠️ No content found in SharePoint site");
                return;
            }
            
            // Step 2: Process and embed only items that don't exist yet
            embedAllContentResuming(items);
            
            logger.info("✅ Successfully completed incremental embedding ({} items processed)", items.size());
            
        } catch (Exception e) {
            logger.error("❌ Error in incremental embedding: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to perform incremental embedding", e);
        }
    }
    
    /**
     * Download all SharePoint content without embedding
     */
    private List<SharePointItem> downloadAllContent() {
        logger.info("💾 Phase 1: Downloading all SharePoint content...");
        
        // Get access token
        String token = getAccessToken();
        if (token == null) {
            throw new RuntimeException("No valid access token. Please authenticate via OAuth: http://localhost:8080/api/admin/oauth/login");
        }
        
        // Get site ID
        String siteId = getSiteId();
        if (siteId == null) {
            throw new RuntimeException("Failed to get SharePoint site ID");
        }
        
        // Download all content
        List<SharePointItem> items = fetchAllSharePointContent(siteId);
        
        logger.info("✅ Downloaded {} items from SharePoint", items.size());
        return items;
    }
    
    /**
     * Embed all downloaded content with proper chunking
     */
    private void embedAllContent(List<SharePointItem> items) {
        logger.info("🧠 Phase 2: Embedding all downloaded content...");
        
        int processedCount = 0;
        int skippedCount = 0;
        int errorCount = 0;
        
        for (SharePointItem item : items) {
            try {
                boolean processed = embedSingleItem(item);
                if (processed) {
                    processedCount++;
                } else {
                    skippedCount++;
                }
                
                if ((processedCount + skippedCount) % 10 == 0) {
                    logger.info("📊 Embedded {}/{} items (Success: {}, Skipped: {}, Errors: {})", 
                               processedCount + skippedCount, items.size(), 
                               processedCount, skippedCount, errorCount);
                }
                
            } catch (Exception e) {
                logger.error("❌ Error embedding item {}: {}", item.getTitle(), e.getMessage());
                errorCount++;
            }
        }
        
        logger.info("✅ Embedding completed. Success: {}, Skipped: {}, Errors: {}", 
                   processedCount, skippedCount, errorCount);
    }
    
    /**
     * Embed all downloaded content, skipping items that already exist
     * Used for resume and incremental embedding
     */
    private void embedAllContentResuming(List<SharePointItem> items) {
        logger.info("🧠 Phase 2: Embedding content (skipping existing items)...");
        
        int processedCount = 0;
        int skippedCount = 0;
        int alreadyExistsCount = 0;
        int errorCount = 0;
        
        for (SharePointItem item : items) {
            try {
                // Check if this item already exists in the database
                String sourceUrl = item.getWebUrl();
                long existingCount = documentRepository.countBySourceUrl(sourceUrl);
                
                if (existingCount > 0) {
                    logger.debug("⏭️ Skipping item (already embedded): {}", item.getTitle());
                    alreadyExistsCount++;
                    // Don't increment skippedCount here - already counted in alreadyExistsCount
                } else {
                    // Item doesn't exist, embed it
                    boolean processed = embedSingleItem(item);
                    if (processed) {
                        processedCount++;
                    } else {
                        skippedCount++;
                    }
                }
                
                // Calculate total processed items (alreadyExistsCount is separate from skippedCount)
                int totalProcessed = processedCount + alreadyExistsCount + skippedCount;
                
                if (totalProcessed % 10 == 0) {
                    logger.info("📊 Processed {}/{} items (New: {}, Already exists: {}, Skipped: {}, Errors: {})", 
                               totalProcessed, items.size(), 
                               processedCount, alreadyExistsCount, skippedCount, errorCount);
                }
                
            } catch (Exception e) {
                logger.error("❌ Error embedding item {}: {}", item.getTitle(), e.getMessage());
                errorCount++;
            }
        }
        
        logger.info("✅ Embedding completed. New: {}, Already exists: {}, Skipped: {}, Errors: {}", 
                   processedCount, alreadyExistsCount, skippedCount, errorCount);
    }
    

    

    

    
    /**
     * Fetch all SharePoint content using Graph API
     */
    private List<SharePointItem> fetchAllSharePointContent(String siteId) {
        logger.info("📡 Fetching SharePoint content using Graph API...");
        
        List<SharePointItem> items = new ArrayList<>();
        
        try {
            // Fetch pages
            List<SharePointItem> pages = fetchSharePointPages(siteId);
            items.addAll(pages);
            
            // Fetch documents
            List<SharePointItem> documents = fetchSharePointDocuments(siteId);
            items.addAll(documents);
            
            logger.info("📄 Found {} SharePoint items ({} pages, {} documents)", 
                       items.size(), pages.size(), documents.size());
            
        } catch (Exception e) {
            logger.error("❌ Error fetching SharePoint content: {}", e.getMessage(), e);
        }
        
        return items;
    }
    
    /**
     * Fetch SharePoint pages with pagination and full content
     */
    private List<SharePointItem> fetchSharePointPages(String siteId) {
        List<SharePointItem> pages = new ArrayList<>();
        
        try {
            logger.info("📄 Fetching SharePoint pages...");
            
            // Fetch pages with pagination support (without canvasLayout expand - not supported by API)
            String url = String.format("https://graph.microsoft.com/v1.0/sites/%s/pages", siteId);
            pages.addAll(fetchPagesWithPagination(url, siteId));
            
            logger.info("✅ Fetched {} SharePoint pages", pages.size());
            
        } catch (Exception e) {
            logger.error("❌ Error fetching SharePoint pages: {}", e.getMessage(), e);
        }
        
        return pages;
    }
    
    /**
     * Fetch pages with pagination support
     */
    private List<SharePointItem> fetchPagesWithPagination(String url, String siteId) {
        List<SharePointItem> pages = new ArrayList<>();
        
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            while (url != null) {
                @SuppressWarnings("unchecked")
                ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                    url, HttpMethod.GET, entity, Map.class);
                
                if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                    Map<String, Object> responseBody = response.getBody();
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> pagesData = (List<Map<String, Object>>) responseBody.get("value");
                    
                    if (pagesData != null) {
                        for (Map<String, Object> pageData : pagesData) {
                            String id = (String) pageData.get("id");
                            String title = (String) pageData.get("title");
                            String webUrl = (String) pageData.get("webUrl");
                            
                            // Extract full page content
                            String content = extractPageContent(siteId, id, pageData);
                            
                            if (title != null && !title.trim().isEmpty() && content != null && !content.trim().isEmpty()) {
                                logger.debug("📝 Found page: {}", title);
                                pages.add(new SharePointItem(id, title, webUrl, content, "Page"));
                            }
                        }
                    }
                    
                    // Check for next page
                    url = (String) responseBody.get("@odata.nextLink");
                } else {
                    break;
                }
            }
            
        } catch (Exception e) {
            logger.error("❌ Error fetching pages with pagination: {}", e.getMessage(), e);
        }
        
        return pages;
    }
    
    /**
     * Extract content from a SharePoint page
     */
    private String extractPageContent(String siteId, String pageId, Map<String, Object> pageData) {
        StringBuilder content = new StringBuilder();
        
        try {
            // Get title
            String title = (String) pageData.get("title");
            if (title != null) {
                content.append(title).append("\n\n");
            }
            
            // Get description if available
            String description = (String) pageData.get("description");
            if (description != null && !description.trim().isEmpty()) {
                content.append(description).append("\n\n");
            }
            
            // Try multiple methods to extract full page content
            String extractedContent = extractFullPageContent(siteId, pageId, title);
            if (extractedContent != null && !extractedContent.trim().isEmpty()) {
                content.append(extractedContent).append("\n\n");
            } else {
                logger.debug("⚠️ Could not extract full page content for {}, using basic info", title);
                
            }
            
            // Always add URL for reference
            String webUrl = (String) pageData.get("webUrl");
            if (webUrl != null) {
                content.append("URL: ").append(webUrl).append("\n");
            }
            
        } catch (Exception e) {
            logger.debug("⚠️ Error extracting page content: {}", e.getMessage());
        }
        
        return content.toString().trim();
    }
    
    /**
     * Fetch SharePoint documents - recursively crawl all drives
     */
    private List<SharePointItem> fetchSharePointDocuments(String siteId) {
        List<SharePointItem> documents = new ArrayList<>();
        
        try {
            logger.info("📁 Fetching SharePoint documents and folders...");
            
            String url = String.format("https://graph.microsoft.com/v1.0/sites/%s/drives", siteId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                url, HttpMethod.GET, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK) {
                Map<String, Object> responseBody = response.getBody();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> drivesData = (List<Map<String, Object>>) responseBody.get("value");
                
                for (Map<String, Object> driveData : drivesData) {
                    String driveId = (String) driveData.get("id");
                    String driveName = (String) driveData.get("name");
                    
                    // Skip "Role Descriptions" drive
                    if ("Role Descriptions".equalsIgnoreCase(driveName)) {
                        logger.info("⏭️ Skipping drive: {} (excluded from embedding)", driveName);
                        continue;
                    }
                    
                    logger.info("📂 Crawling drive: {}", driveName);
                    
                    // Recursively fetch all documents from this drive
                    List<SharePointItem> driveDocuments = fetchDocumentsFromDrive(driveId, driveName, "/");
                    documents.addAll(driveDocuments);
                    
                    logger.info("✅ Found {} items in drive: {}", driveDocuments.size(), driveName);
                }
            }
            
            logger.info("✅ Total documents/files fetched: {}", documents.size());
            
        } catch (Exception e) {
            logger.error("❌ Error fetching SharePoint documents: {}", e.getMessage(), e);
        }
        
        return documents;
    }
    
    /**
     * Fetch documents from a specific drive - with recursive folder traversal
     */
    private List<SharePointItem> fetchDocumentsFromDrive(String driveId, String driveName, String folderPath) {
        List<SharePointItem> documents = new ArrayList<>();
        
        try {
            String url = String.format("https://graph.microsoft.com/v1.0/drives/%s/root%s/children", 
                driveId, 
                folderPath.equals("/") ? "" : ":" + folderPath);
            
            documents.addAll(fetchItemsWithPagination(url, driveId, driveName, folderPath));
            
        } catch (Exception e) {
            logger.error("❌ Error fetching documents from drive {} folder {}: {}", driveId, folderPath, e.getMessage());
        }
        
        return documents;
    }
    
    /**
     * Fetch items with pagination and recursive folder traversal
     */
    private List<SharePointItem> fetchItemsWithPagination(String url, String driveId, String driveName, String currentPath) {
        List<SharePointItem> items = new ArrayList<>();
        
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            while (url != null) {
                @SuppressWarnings("unchecked")
                ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                    url, HttpMethod.GET, entity, Map.class);
                
                if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                    Map<String, Object> responseBody = response.getBody();
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> itemsData = (List<Map<String, Object>>) responseBody.get("value");
                    
                    if (itemsData != null) {
                        for (Map<String, Object> itemData : itemsData) {
                            String id = (String) itemData.get("id");
                            String name = (String) itemData.get("name");
                            String webUrl = (String) itemData.get("webUrl");
                            
                            // Check if it's a folder
                            if (itemData.get("folder") instanceof Map) {
                                // It's a folder - recursively crawl it using item ID (more reliable than path)
                                logger.debug("📁 Entering folder: {} ({})", name, currentPath);
                                
                                try {
                                    String folderUrl = String.format(
                                        "https://graph.microsoft.com/v1.0/drives/%s/items/%s/children", 
                                        driveId, id);
                                    String subPath = currentPath.equals("/") ? "/" + name : currentPath + "/" + name;
                                    List<SharePointItem> subItems = fetchItemsWithPagination(folderUrl, driveId, driveName, subPath);
                                    items.addAll(subItems);
                                } catch (Exception e) {
                                    logger.warn("⚠️ Could not access folder '{}': {}", name, e.getMessage());
                                }
                                
                            } else if (itemData.get("file") instanceof Map) {
                                // It's a file - download raw bytes
                                @SuppressWarnings("unchecked")
                                Map<String, Object> fileData = (Map<String, Object>) itemData.get("file");
                                String mimeType = (String) fileData.get("mimeType");
                                
                                if (name != null && !name.trim().isEmpty()) {
                                    logger.debug("📄 Found file: {} ({})", name, mimeType);
                                    
                                    // Download raw file (extraction happens later)
                                    SharePointItem item = downloadDocumentRaw(driveId, id, name, mimeType, webUrl, currentPath, driveName);
                                    
                                    if (item != null) {
                                        items.add(item);
                                    }
                                }
                            }
                        }
                    }
                    
                    // Check for next page
                    url = (String) responseBody.get("@odata.nextLink");
                } else {
                    break;
                }
            }
            
        } catch (Exception e) {
            logger.error("❌ Error fetching items with pagination from {}: {}", currentPath, e.getMessage());
        }
        
        return items;
    }
    
    /**
     * Download document as raw bytes (extraction happens later in embedding phase)
     */
    private SharePointItem downloadDocumentRaw(String driveId, String itemId, String fileName, String mimeType, String webUrl, String folderPath, String driveName) {
        try {
            logger.debug("📥 Downloading: {} ({})", fileName, mimeType);
            
            // Skip non-document files
            if (mimeType == null || shouldSkipFileType(mimeType)) {
                logger.debug("⏭️ Skipping non-document file: {} ({})", fileName, mimeType);
                return null;
            }
            
            // Download the raw file
            String downloadUrl = String.format("https://graph.microsoft.com/v1.0/drives/%s/items/%s/content", driveId, itemId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            ResponseEntity<byte[]> response = restTemplate.exchange(
                downloadUrl, HttpMethod.GET, entity, byte[].class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                byte[] fileBytes = response.getBody();
                
                logger.debug("✅ Downloaded {} bytes: {}", fileBytes.length, fileName);
                
                // Return item with raw bytes - extraction will happen in embedding phase
                return new SharePointItem(itemId, fileName, webUrl, "Document", mimeType, fileBytes);
            } else {
                logger.debug("⚠️ Download failed for {}: status {}", fileName, response.getStatusCode());
            }
            
        } catch (Exception e) {
            logger.debug("⚠️ Error downloading document {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Check if file type should be skipped
     */
    private boolean shouldSkipFileType(String mimeType) {
        // Skip images, videos, audio, archives, etc.
        String[] skipTypes = {
            "image/", "video/", "audio/", 
            "application/zip", "application/x-zip",
            "application/x-rar", "application/x-7z",
            "application/octet-stream" // Generic binary
        };
        
        for (String skipType : skipTypes) {
            if (mimeType.contains(skipType)) {
                return true;
            }
        }
        
        return false;
    }
    
    /**
     * Extract content from SharePoint page canvas layout
     */
    private String extractCanvasContent(Map<String, Object> canvasLayout) {
        StringBuilder content = new StringBuilder();
        
        try {
            if (canvasLayout.get("horizontalSections") instanceof List) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> sections = (List<Map<String, Object>>) canvasLayout.get("horizontalSections");
                
                for (Map<String, Object> section : sections) {
                    if (section.get("columns") instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> columns = (List<Map<String, Object>>) section.get("columns");
                        
                        for (Map<String, Object> column : columns) {
                            if (column.get("webParts") instanceof List) {
                                @SuppressWarnings("unchecked")
                                List<Map<String, Object>> webParts = (List<Map<String, Object>>) column.get("webParts");
                                
                                for (Map<String, Object> webPart : webParts) {
                                    String webPartContent = extractWebPartContent(webPart);
                                    if (webPartContent != null && !webPartContent.trim().isEmpty()) {
                                        content.append(webPartContent).append("\n\n");
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Error extracting canvas content: {}", e.getMessage());
        }
        
        return content.toString().trim();
    }
    
    /**
     * Extract content from individual web parts
     */
    private String extractWebPartContent(Map<String, Object> webPart) {
        StringBuilder content = new StringBuilder();
        
        try {
            // Extract from innerHtml
            if (webPart.get("innerHtml") instanceof String) {
                String html = (String) webPart.get("innerHtml");
                String text = cleanHtmlToText(html);
                if (!text.isEmpty()) {
                    content.append(text).append(" ");
                }
            }
            
            // Extract from data fields
            if (webPart.get("data") instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> data = (Map<String, Object>) webPart.get("data");
                
                // Try innerHTML
                if (data.get("innerHTML") instanceof String) {
                    String html = (String) data.get("innerHTML");
                    String text = cleanHtmlToText(html);
                    if (!text.isEmpty()) {
                        content.append(text).append(" ");
                    }
                }
                
                // Try text content
                if (data.get("text") instanceof String) {
                    String text = (String) data.get("text");
                    if (!text.trim().isEmpty()) {
                        content.append(text).append(" ");
                    }
                }
                
                // Try content field
                if (data.get("content") instanceof String) {
                    String text = (String) data.get("content");
                    if (!text.trim().isEmpty()) {
                        content.append(text).append(" ");
                    }
                }
            }
            
            // Extract from properties
            if (webPart.get("properties") instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> properties = (Map<String, Object>) webPart.get("properties");
                
                if (properties.get("text") instanceof String) {
                    String text = (String) properties.get("text");
                    if (!text.trim().isEmpty()) {
                        content.append(text).append(" ");
                    }
                }
            }
            
        } catch (Exception e) {
            logger.debug("⚠️ Error extracting web part content: {}", e.getMessage());
        }
        
        return content.toString().trim();
    }
    
    /**
     * Extract full page content using multiple methods
     */
    private String extractFullPageContent(String siteId, String pageId, String title) {
        StringBuilder content = new StringBuilder();
        
        // Method 1: Try v1.0 API to get web parts
        try {
            String pageContentUrl = String.format(
                "https://graph.microsoft.com/v1.0/sites/%s/pages/%s/microsoft.graph.sitePage/webParts", 
                siteId, pageId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                pageContentUrl, HttpMethod.GET, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> webPartsData = response.getBody();
                
                if (webPartsData.get("value") instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> webParts = (List<Map<String, Object>>) webPartsData.get("value");
                    
                    for (Map<String, Object> webPart : webParts) {
                        String webPartContent = extractWebPartContent(webPart);
                        if (webPartContent != null && !webPartContent.trim().isEmpty()) {
                            content.append(webPartContent).append("\n\n");
                        }
                    }
                    
                    logger.debug("✅ Extracted {} web parts from page: {}", webParts.size(), title);
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Web parts extraction failed for {}: {}", title, e.getMessage());
        }
        
        // Method 2: Try beta API with canvas layout
        try {
            String pageContentUrl = String.format(
                "https://graph.microsoft.com/beta/sites/%s/pages/%s?expand=canvasLayout", 
                siteId, pageId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                pageContentUrl, HttpMethod.GET, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> pageDetails = response.getBody();
                
                // Extract canvas layout content
                if (pageDetails.get("canvasLayout") instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> canvasLayout = (Map<String, Object>) pageDetails.get("canvasLayout");
                    String pageContent = extractCanvasContent(canvasLayout);
                    if (pageContent != null && !pageContent.trim().isEmpty()) {
                        content.append(pageContent).append("\n\n");
                    }
                }
                
                // Extract description
                if (pageDetails.get("description") instanceof String) {
                    String desc = (String) pageDetails.get("description");
                    if (desc != null && !desc.trim().isEmpty()) {
                        content.append(desc).append("\n\n");
                    }
                }
                
                // Extract any other text fields
                extractAdditionalPageFields(pageDetails, content);
            }
        } catch (Exception e) {
            logger.debug("⚠️ Beta API failed for {}: {}", title, e.getMessage());
        }
        
        // Method 3: Try to get page as file and extract with Tika
        if (content.length() < 100) { // If we didn't get much content
            try {
                String pageAsFileContent = extractPageAsFile(siteId, pageId, title);
                if (pageAsFileContent != null && !pageAsFileContent.trim().isEmpty()) {
                    content.append(pageAsFileContent).append("\n\n");
                }
            } catch (Exception e) {
                logger.debug("⚠️ File extraction failed for {}: {}", title, e.getMessage());
            }
        }
        
        // Method 4: Try Microsoft Graph API content endpoint
        if (content.length() < 100) {
            try {
                String htmlContent = extractPageHtmlContent(siteId, pageId);
                if (htmlContent != null && !htmlContent.trim().isEmpty()) {
                    content.append(htmlContent).append("\n\n");
                }
            } catch (Exception e) {
                logger.debug("⚠️ HTML content extraction failed for {}: {}", title, e.getMessage());
            }
        }
        
        // Method 5: Try search API to get indexed content
        if (content.length() < 100) {
            try {
                String searchContent = getPageSearchContent(title);
                if (searchContent != null && !searchContent.trim().isEmpty()) {
                    content.append(searchContent).append("\n\n");
                }
            } catch (Exception e) {
                logger.debug("⚠️ Search extraction failed for {}: {}", title, e.getMessage());
            }
        }
        
        String finalContent = content.toString().trim();
        if (finalContent.length() > 0) {
            logger.debug("✅ Successfully extracted {} characters from page: {}", finalContent.length(), title);
        } else {
            logger.warn("⚠️ No content extracted from page: {}", title);
        }
        
        return finalContent;
    }
    
    /**
     * Extract HTML content directly from page
     */
    private String extractPageHtmlContent(String siteId, String pageId) {
        try {
            // Try to get the full page object which includes more fields
            String pageUrl = String.format(
                "https://graph.microsoft.com/v1.0/sites/%s/pages/%s", 
                siteId, pageId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                pageUrl, HttpMethod.GET, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> pageData = response.getBody();
                StringBuilder pageContent = new StringBuilder();
                
                // Try to extract from various fields
                if (pageData.get("webUrl") != null) {
                    // Try to get the page's list item which might have more content
                    String listItemUrl = String.format(
                        "https://graph.microsoft.com/v1.0/sites/%s/pages/%s/listItem?expand=fields", 
                        siteId, pageId);
                    
                    @SuppressWarnings("unchecked")
                    ResponseEntity<Map<String, Object>> listItemResponse = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                        listItemUrl, HttpMethod.GET, entity, Map.class);
                    
                    if (listItemResponse.getStatusCode() == HttpStatus.OK && listItemResponse.getBody() != null) {
                        Map<String, Object> listItemData = listItemResponse.getBody();
                        
                        if (listItemData.get("fields") instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> fields = (Map<String, Object>) listItemData.get("fields");
                            
                            // Extract CanvasContent1 field which contains the page HTML
                            if (fields.get("CanvasContent1") instanceof String) {
                                String canvasHtml = (String) fields.get("CanvasContent1");
                                String text = cleanHtmlToText(canvasHtml);
                                if (!text.isEmpty()) {
                                    pageContent.append(text).append("\n");
                                }
                            }
                            
                            // Extract other potential content fields
                            String[] contentFields = {"WikiField", "PageContent", "LayoutWebpartsContent"};
                            for (String field : contentFields) {
                                if (fields.get(field) instanceof String) {
                                    String fieldContent = (String) fields.get(field);
                                    String text = cleanHtmlToText(fieldContent);
                                    if (!text.isEmpty() && !pageContent.toString().contains(text)) {
                                        pageContent.append(text).append("\n");
                                    }
                                }
                            }
                        }
                    }
                }
                
                return pageContent.toString().trim();
            }
        } catch (Exception e) {
            logger.debug("⚠️ Could not extract HTML content: {}", e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Extract additional fields from page details
     */
    private void extractAdditionalPageFields(Map<String, Object> pageDetails, StringBuilder content) {
        // Try to extract from various possible fields
        String[] possibleFields = {"content", "body", "text", "summary", "excerpt"};
        
        for (String field : possibleFields) {
            if (pageDetails.get(field) instanceof String) {
                String fieldContent = (String) pageDetails.get(field);
                if (fieldContent != null && !fieldContent.trim().isEmpty()) {
                    String cleanContent = cleanHtmlToText(fieldContent);
                    if (!cleanContent.isEmpty() && !content.toString().contains(cleanContent)) {
                        content.append(cleanContent).append(" ");
                    }
                }
            }
        }
    }
    
    /**
     * Try to extract page content by treating it as a file
     */
    private String extractPageAsFile(String siteId, String pageId, String title) {
        try {
            // Try to get the page content as HTML file
            String pageFileUrl = String.format(
                "https://graph.microsoft.com/v1.0/sites/%s/pages/%s/content", 
                siteId, pageId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            ResponseEntity<String> response = restTemplate.exchange(
                pageFileUrl, HttpMethod.GET, entity, String.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                String htmlContent = response.getBody();
                return cleanHtmlToText(htmlContent);
            }
        } catch (Exception e) {
            logger.debug("⚠️ Could not get page as file: {}", e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Get page content using search API
     */
    private String getPageSearchContent(String title) {
        try {
            String searchUrl = "https://graph.microsoft.com/v1.0/search/query";
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            String requestBody = String.format(
                "{\"requests\":[{\"entityTypes\":[\"site\",\"sitePage\"],\"query\":{\"queryString\":\"%s\"},\"from\":0,\"size\":1}]}",
                title.replace("\"", "\\\""));
            
            HttpEntity<String> entity = new HttpEntity<>(requestBody, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                searchUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                return extractSearchResults(response.getBody());
            }
        } catch (Exception e) {
            logger.debug("⚠️ Search API failed: {}", e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Extract content from search results
     */
    private String extractSearchResults(Map<String, Object> searchResult) {
        try {
            if (searchResult.get("value") instanceof List) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> results = (List<Map<String, Object>>) searchResult.get("value");
                
                for (Map<String, Object> result : results) {
                    if (result.get("hitsContainers") instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> containers = (List<Map<String, Object>>) result.get("hitsContainers");
                        
                        for (Map<String, Object> container : containers) {
                            if (container.get("hits") instanceof List) {
                                @SuppressWarnings("unchecked")
                                List<Map<String, Object>> hits = (List<Map<String, Object>>) container.get("hits");
                                
                                for (Map<String, Object> hit : hits) {
                                    StringBuilder content = new StringBuilder();
                                    
                                    if (hit.get("summary") instanceof String) {
                                        content.append((String) hit.get("summary")).append(" ");
                                    }
                                    
                                    if (hit.get("resource") instanceof Map) {
                                        @SuppressWarnings("unchecked")
                                        Map<String, Object> resource = (Map<String, Object>) hit.get("resource");
                                        if (resource.get("body") instanceof String) {
                                            String body = cleanHtmlToText((String) resource.get("body"));
                                            content.append(body).append(" ");
                                        }
                                    }
                                    
                                    if (content.length() > 0) {
                                        return content.toString().trim();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Error extracting search results: {}", e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Clean HTML and convert to text
     */
    private String cleanHtmlToText(String html) {
        if (html == null || html.trim().isEmpty()) {
            return "";
        }
        
        // Remove HTML tags and decode entities
        String text = html
            .replaceAll("<[^>]+>", " ")  // Remove HTML tags
            .replaceAll("&nbsp;", " ")   // Replace non-breaking spaces
            .replaceAll("&amp;", "&")     // Decode ampersands
            .replaceAll("&lt;", "<")     // Decode less than
            .replaceAll("&gt;", ">")     // Decode greater than
            .replaceAll("&quot;", "\"")   // Decode quotes
            .replaceAll("&#39;", "'")    // Decode apostrophes
            .replaceAll("\\s+", " ")     // Normalize whitespace
            .trim();
            
        return text;
    }
    
    /**
     * Extract text content from Office documents and PDFs
     */
    private String extractOfficeDocumentText(String driveId, String itemId, String fileName, String mimeType) {
        try {
            logger.debug("🔍 Extracting text from {} ({})", fileName, mimeType);
            
            // Method 1: Try Graph API content preview (works for many file types)
            String previewText = extractDocumentPreview(driveId, itemId, fileName);
            if (previewText != null && !previewText.trim().isEmpty() && previewText.length() > 100) {
                logger.debug("✅ Extracted {} characters using preview API from {}", previewText.length(), fileName);
                return previewText;
            }
            
            // Method 2: For Office documents, try converting to PDF and extract
            if (mimeType != null && (mimeType.contains("word") || mimeType.contains("excel") || mimeType.contains("powerpoint"))) {
                String convertedText = extractOfficeDocumentViaPdfConversion(driveId, itemId, fileName);
                if (convertedText != null && !convertedText.trim().isEmpty() && convertedText.length() > 100) {
                    logger.debug("✅ Extracted {} characters via PDF conversion from {}", convertedText.length(), fileName);
                    return convertedText;
                }
            }
            
            // Method 3: Download file and extract text using Apache Tika (most reliable)
            String tikaText = extractTextWithTika(driveId, itemId, fileName);
            if (tikaText != null && !tikaText.trim().isEmpty()) {
                logger.debug("✅ Extracted {} characters using Tika from {}", tikaText.length(), fileName);
                return tikaText;
            }
            
            // Method 4: Try search API to get indexed content
            String searchText = getDocumentSearchContent(driveId, itemId, fileName);
            if (searchText != null && !searchText.trim().isEmpty()) {
                logger.debug("✅ Extracted {} characters using search API from {}", searchText.length(), fileName);
                return searchText;
            }
            
            logger.warn("⚠️ All extraction methods failed for {}", fileName);
            
        } catch (Exception e) {
            logger.debug("⚠️ Error extracting text from {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Extract document preview content using Graph API
     */
    private String extractDocumentPreview(String driveId, String itemId, String fileName) {
        try {
            // Use the preview endpoint to get document content
            String previewUrl = String.format(
                "https://graph.microsoft.com/v1.0/drives/%s/items/%s/preview", 
                driveId, itemId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            // Empty POST body required for preview endpoint
            HttpEntity<String> entity = new HttpEntity<>("{}", headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                previewUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> previewData = response.getBody();
                
                // The preview might contain a getUrl which we can use to access the content
                if (previewData.get("getUrl") instanceof String) {
                    String contentUrl = (String) previewData.get("getUrl");
                    
                    // Try to fetch the preview content
                    try {
                        ResponseEntity<String> contentResponse = restTemplate.exchange(
                            contentUrl, HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), String.class);
                        
                        if (contentResponse.getStatusCode() == HttpStatus.OK && contentResponse.getBody() != null) {
                            String htmlContent = contentResponse.getBody();
                            return cleanHtmlToText(htmlContent);
                        }
                    } catch (Exception e) {
                        logger.debug("⚠️ Could not fetch preview content: {}", e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Preview extraction failed for {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Extract Office document content by converting to PDF first
     */
    private String extractOfficeDocumentViaPdfConversion(String driveId, String itemId, String fileName) {
        try {
            // Graph API can convert Office documents to PDF format
            String convertUrl = String.format(
                "https://graph.microsoft.com/v1.0/drives/%s/items/%s/content?format=pdf", 
                driveId, itemId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            ResponseEntity<byte[]> response = restTemplate.exchange(
                convertUrl, HttpMethod.GET, entity, byte[].class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                byte[] pdfBytes = response.getBody();
                
                // Use Tika to extract text from the converted PDF
                Tika tika = new Tika();
                String extractedText = tika.parseToString(new ByteArrayInputStream(pdfBytes));
                
                if (extractedText != null && !extractedText.trim().isEmpty()) {
                    // Clean up the text
                    extractedText = extractedText.replaceAll("\\s+", " ").trim();
                    
                    // Limit content size
                    if (extractedText.length() > 100000) {
                        extractedText = extractedText.substring(0, 100000) + "\n...[content truncated]";
                    }
                    
                    return extractedText;
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ PDF conversion extraction failed for {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Extract text using Apache Tika
     */
    private String extractTextWithTika(String driveId, String itemId, String fileName) {
        try {
            // Download the file content
            String downloadUrl = String.format("https://graph.microsoft.com/v1.0/drives/%s/items/%s/content", driveId, itemId);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            ResponseEntity<byte[]> response = restTemplate.exchange(
                downloadUrl, HttpMethod.GET, entity, byte[].class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                byte[] fileBytes = response.getBody();
                
                logger.debug("📥 Downloaded {} bytes for {}", fileBytes.length, fileName);
                
                // Skip empty or very small files
                if (fileBytes.length < 10) {
                    logger.debug("⚠️ File too small to extract content: {}", fileName);
                    return null;
                }
                
                // Use Apache Tika to extract text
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
                        logger.debug("⚠️ Extracted text too short from {}: only {} characters", fileName, extractedText.length());
                        return null;
                    }
                    
                    logger.debug("✅ Tika extracted {} characters from {}", extractedText.length(), fileName);
                    return extractedText;
                } else {
                    logger.debug("⚠️ Tika extracted no text from {}", fileName);
                }
            } else {
                logger.debug("⚠️ Download failed for {}: status {}", fileName, response.getStatusCode());
            }
        } catch (TikaException e) {
            logger.debug("⚠️ Tika parsing error for {}: {}", fileName, e.getMessage());
        } catch (Exception e) {
            logger.debug("⚠️ Could not extract text with Tika for {}: {}", fileName, e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Get document content using Microsoft Search API
     */
    private String getDocumentSearchContent(String driveId, String itemId, String fileName) {
        try {
            // Use Microsoft Search API to get indexed content
            String searchUrl = "https://graph.microsoft.com/v1.0/search/query";
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(accessToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            // Search for the specific file
            String requestBody = String.format(
                "{\"requests\":[{\"entityTypes\":[\"driveItem\"],\"query\":{\"queryString\":\"%s\"},\"from\":0,\"size\":1}]}",
                fileName.replace("\"", "\\\""));
            
            HttpEntity<String> entity = new HttpEntity<>(requestBody, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                searchUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> searchResult = response.getBody();
                // Extract search results content if available
                if (searchResult.get("value") instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> results = (List<Map<String, Object>>) searchResult.get("value");
                    
                    for (Map<String, Object> result : results) {
                        if (result.get("hitsContainers") instanceof List) {
                            @SuppressWarnings("unchecked")
                            List<Map<String, Object>> containers = (List<Map<String, Object>>) result.get("hitsContainers");
                            
                            for (Map<String, Object> container : containers) {
                                if (container.get("hits") instanceof List) {
                                    @SuppressWarnings("unchecked")
                                    List<Map<String, Object>> hits = (List<Map<String, Object>>) container.get("hits");
                                    
                                    for (Map<String, Object> hit : hits) {
                                        if (hit.get("summary") instanceof String) {
                                            return (String) hit.get("summary");
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Could not get search content: {}", e.getMessage());
        }
        
        return null;
    }
    
    /**
     * Check if content only contains image file metadata
     */
    private boolean isOnlyImageMetadata(String content) {
        if (content == null || content.trim().isEmpty()) {
            return true;
        }
        
        String cleanContent = content.toLowerCase().trim();
        
        // Skip if content only mentions image file extensions
        if (cleanContent.matches(".*(png|jpg|jpeg|gif|bmp|svg|ico|webp).*") && cleanContent.length() < 150) {
            return true;
        }
        
        // Skip if content is mostly just image MIME types
        if (cleanContent.contains("image/") && cleanContent.length() < 200) {
            return true;
        }
        
        return false;
    }
    
    /**
     * Get friendly file type description
     */
    private String getFileTypeDescription(String mimeType) {
        if (mimeType == null) return "unknown";
        if (mimeType.contains("word")) return "Word document";
        if (mimeType.contains("excel") || mimeType.contains("spreadsheet")) return "Excel spreadsheet";
        if (mimeType.contains("powerpoint") || mimeType.contains("presentation")) return "PowerPoint presentation";
        if (mimeType.contains("pdf")) return "PDF document";
        if (mimeType.contains("text")) return "text";
        if (mimeType.contains("image")) return "image";
        return mimeType;
    }
    
    /**
     * Truncate string to maximum length
     */
    private String truncate(String value, int maxLength) {
        if (value == null) return null;
        if (value.length() <= maxLength) return value;
        return value.substring(0, maxLength - 3) + "...";
    }
    
    /**
     * Sanitize string for PostgreSQL - remove null bytes and invalid characters
     */
    private String sanitizeForPostgres(String value) {
        if (value == null) return null;
        
        // Remove null bytes (0x00) which are not allowed in PostgreSQL TEXT fields
        value = value.replace("\u0000", "");
        
        // Remove other problematic control characters
        value = value.replaceAll("\\p{Cntrl}&&[^\r\n\t]", "");
        
        return value;
    }
    
    /**
     * Detect country from content and metadata
     * Returns: "Norway", "Sweden", "Denmark", "Finland", or "General"
     */
    private String detectCountry(String title, String content, String url) {
        String combinedText = (title + " " + content + " " + url).toLowerCase();
        
        // Count mentions of each country
        int norwayCount = countMatches(combinedText, "norway", "norsk", "norwegian", "norge");
        int swedenCount = countMatches(combinedText, "sweden", "svensk", "swedish", "sverige");
        int denmarkCount = countMatches(combinedText, "denmark", "dansk", "danish", "danmark");
        int finlandCount = countMatches(combinedText, "finland", "suomi", "finnish", "finsk");
        
        // If multiple countries mentioned equally or no specific country, it's general
        int maxCount = Math.max(Math.max(norwayCount, swedenCount), Math.max(denmarkCount, finlandCount));
        
        // If no country mentioned or very low count, it's general
        if (maxCount < 2) {
            return "General";
        }
        
        // Count how many countries have significant mentions
        int countriesWithMentions = 0;
        if (norwayCount >= maxCount - 1) countriesWithMentions++;
        if (swedenCount >= maxCount - 1) countriesWithMentions++;
        if (denmarkCount >= maxCount - 1) countriesWithMentions++;
        if (finlandCount >= maxCount - 1) countriesWithMentions++;
        
        // If multiple countries mentioned, it's general content
        if (countriesWithMentions > 1) {
            return "General";
        }
        
        // Return the country with most mentions
        if (norwayCount == maxCount) return "Norway";
        if (swedenCount == maxCount) return "Sweden";
        if (denmarkCount == maxCount) return "Denmark";
        if (finlandCount == maxCount) return "Finland";
        
        return "General";
    }
    
    /**
     * Count matches of multiple keywords in text
     */
    private int countMatches(String text, String... keywords) {
        int count = 0;
        for (String keyword : keywords) {
            int index = 0;
            while ((index = text.indexOf(keyword, index)) != -1) {
                count++;
                index += keyword.length();
            }
        }
        return count;
    }
    
    /**
     * Embed a single SharePoint item with smart chunking
     * Handles both pre-extracted content (pages) and raw files (documents)
     */
    @Transactional
    private boolean embedSingleItem(SharePointItem item) {
        try {
            String title = item.getTitle();
            String content = null;
            
            // Phase 1: Get or extract content
            if (item.hasContent()) {
                // Already extracted (e.g., SharePoint pages)
                content = item.getContent();
                logger.debug("📄 Using pre-extracted content for: {}", title);
            } else if (item.hasRawData()) {
                // Need to extract from raw bytes (e.g., Office documents, PDFs)
                logger.debug("🔍 Extracting text from downloaded file: {} ({} bytes)", 
                           title, item.getRawBytes().length);
                content = extractTextFromRawBytes(item.getRawBytes(), item.getMimeType(), title);
                
                if (content == null || content.trim().isEmpty()) {
                    logger.warn("⚠️ Failed to extract content from: {}", title);
                    return false;
                }
                
                logger.debug("✅ Extracted {} characters from: {}", content.length(), title);
            } else {
                logger.debug("⏭️ Skipping item with no content or data: {}", title);
                return false;
            }
            
            // Validate content
            if (content == null || content.trim().isEmpty()) {
                logger.debug("⏭️ Skipping item with empty content: {}", title);
                return false;
            }
            
            // Skip items that only contain image file metadata
            if (isOnlyImageMetadata(content)) {
                logger.debug("⏭️ Skipping item with only image metadata: {}", title);
                return false;
            }
            
            // Phase 2: Smart chunking with page reference tracking (if applicable)
            List<ChunkWithPageRef> chunksWithRefs = createChunksWithPageReferences(
                content, title, item.getRawBytes(), item.getMimeType());
            logger.debug("📊 Created {} chunks for: {}", chunksWithRefs.size(), title);
            
            // Phase 3: Create embeddings for all chunks
            List<dev.rag.ragassistant.Document> documents = new ArrayList<>();
            for (int i = 0; i < chunksWithRefs.size(); i++) {
                ChunkWithPageRef chunkRef = chunksWithRefs.get(i);
                String chunkContent = chunkRef.content;
                
                // Generate embedding
                double[] embeddingArray = embeddingService.generateEmbedding(chunkContent);
                if (embeddingArray == null || embeddingArray.length == 0) {
                    logger.warn("⚠️ Failed to generate embedding for chunk {}/{} of item: {}", 
                               i + 1, chunksWithRefs.size(), title);
                    continue;
                }
                
                // Create document
                dev.rag.ragassistant.Document document = new dev.rag.ragassistant.Document();
                String docTitle = String.format("[SharePoint] %s (Part %d)", title, i + 1);
                document.setTitle(sanitizeForPostgres(truncate(docTitle, 1000)));
                document.setContent(sanitizeForPostgres(chunkContent));
                document.setSourceUrl(sanitizeForPostgres(truncate(item.getWebUrl(), 2048)));
                document.setEmbedding(Arrays.toString(embeddingArray));
                document.setCountry(sanitizeForPostgres(truncate(detectCountry(title, content, item.getWebUrl()), 100)));
                document.setDocumentType(sanitizeForPostgres(truncate("SharePoint " + item.getType(), 100)));
                document.setChunkIndex(i);
                document.setChecksum(sanitizeForPostgres(truncate(String.valueOf(chunkContent.hashCode()), 500)));
                document.setLastUpdated(java.time.LocalDateTime.now());
                
                // Set page reference if available
                if (chunkRef.pageReference != null && !chunkRef.pageReference.trim().isEmpty()) {
                    document.setPageReference(sanitizeForPostgres(truncate(chunkRef.pageReference, 100)));
                }
                
                documents.add(document);
            }
            
            // Phase 4: Batch save
            if (!documents.isEmpty()) {
                documentRepository.saveAll(documents);
                documentRepository.flush();
            }
            
            logger.debug("✅ Embedded item: {} ({} chunks, {} total chars)", 
                        title, documents.size(), content.length());
            return !documents.isEmpty();
            
        } catch (Exception e) {
            logger.error("❌ Error embedding item: {}", e.getMessage());
            throw e;
        }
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
            String content, String title, byte[] rawBytes, String mimeType) {
        
        List<ChunkWithPageRef> chunks = new ArrayList<>();
        
        // Try to extract with page references if we have raw bytes and it's a supported format
        if (rawBytes != null && rawBytes.length > 0 && mimeType != null) {
            String docType = DocumentPageExtractor.getDocumentType(mimeType, title);
            
            try {
                List<DocumentPageExtractor.ChunkWithReference> pageChunks = null;
                
                switch (docType) {
                    case "pdf":
                        pageChunks = DocumentPageExtractor.extractPdfWithPages(rawBytes, title);
                        break;
                    case "word":
                        pageChunks = DocumentPageExtractor.extractWordWithPages(rawBytes, title);
                        break;
                    case "excel":
                        pageChunks = DocumentPageExtractor.extractExcelWithSheets(rawBytes, title);
                        break;
                    case "powerpoint":
                        pageChunks = DocumentPageExtractor.extractPowerPointWithSlides(rawBytes, title);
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
     * Extract text from raw downloaded bytes
     * This is called during the embedding phase, not during download
     */
    private String extractTextFromRawBytes(byte[] fileBytes, String mimeType, String fileName) {
        try {
            // Skip empty or very small files
            if (fileBytes == null || fileBytes.length < 10) {
                logger.debug("⚠️ File too small to extract content: {}", fileName);
                return null;
            }
            
            logger.debug("🔍 Extracting from {} bytes, mime: {}, file: {}", 
                        fileBytes.length, mimeType, fileName);
            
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
     * Create smart chunks based on content analysis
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
        // Estimate token density based on content characteristics
        int wordCount = content.split("\\s+").length;
        int charCount = content.length();
        
        // Calculate approximate tokens per character
        double tokensPerChar = (double) wordCount * 1.3 / charCount; // 1.3 tokens per word average
        
        // Conservative chunk size to stay under 6000 tokens
        int maxChars = (int) (5000 / tokensPerChar);
        
        // Ensure minimum and maximum bounds
        return Math.max(3000, Math.min(maxChars, 8000));
    }
    
    /**
     * Chunk content with specified maximum size
     */
    private List<String> chunkContent(String content, String title, int maxCharsPerChunk) {
        List<String> chunks = new ArrayList<>();
        
        // Split by paragraphs first
        String[] paragraphs = content.split("\\n\\s*\\n");
        
        for (String paragraph : paragraphs) {
            paragraph = paragraph.trim();
            if (paragraph.isEmpty()) continue;
            
            // If paragraph is too long, split by sentences
            if (paragraph.length() > maxCharsPerChunk) {
                String[] sentences = paragraph.split("(?<=[.!?])\\s+");
                StringBuilder currentChunk = new StringBuilder();
                
                for (String sentence : sentences) {
                    // Check if adding this sentence would exceed the limit
                    if (currentChunk.length() + sentence.length() > maxCharsPerChunk) {
                        if (currentChunk.length() > 0) {
                            chunks.add(currentChunk.toString().trim());
                            currentChunk = new StringBuilder();
                        }
                        
                        // If even a single sentence is too long, split it further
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
        
        // Ensure we have at least one chunk
        if (chunks.isEmpty()) {
            if (content.length() > maxCharsPerChunk) {
                List<String> subChunks = splitLongText(content, maxCharsPerChunk);
                chunks.addAll(subChunks);
            } else {
                chunks.add(content);
            }
        }
        
        // Post-process: Merge very small chunks (< 200 chars) with adjacent chunks
        // This prevents tiny fragments that contain no useful information
        int minChunkSize = 200;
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
        
        // Split by words to avoid breaking in the middle of words
        String[] words = text.split("\\s+");
        StringBuilder currentChunk = new StringBuilder();
        
        for (String word : words) {
            if (currentChunk.length() + word.length() + 1 > maxChars) {
                if (currentChunk.length() > 0) {
                    chunks.add(currentChunk.toString().trim());
                    currentChunk = new StringBuilder();
                }
                
                // If even a single word is too long, truncate it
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
     * Clear all existing documents from the database
     * FIXED: Use REQUIRES_NEW propagation to ensure transaction completes immediately
     * and connection is released before long-running operations
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearAllDocuments() {
        logger.info("🗑️ Clearing all existing documents...");
        
        try {
            long count = documentRepository.count();
            documentRepository.deleteAll();
            documentRepository.flush(); // Force immediate execution
            
            logger.info("✅ Cleared {} documents from database", count);
            
        } catch (Exception e) {
            logger.error("❌ Error clearing documents: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to clear documents", e);
        }
        // Transaction completes here, connection is released back to pool
    }
    
    
    /**
     * Get access token - check if we have a valid token from OAuth flow
     */
    private String getAccessToken() {
        try {
            // First try to load tokens from file if not already loaded
            if (accessToken == null) {
                if (loadTokens()) {
                    return accessToken;
                }
            }
            
            // Check if token is still valid
            if (accessToken != null && System.currentTimeMillis() < tokenExpiryTime) {
                return accessToken;
            }
            
            // If we have a refresh token, use it to get a new access token
            if (refreshToken != null) {
                if (refreshAccessToken()) {
                    return accessToken;
                }
            }
            
            // No valid tokens available - need to authenticate via OAuth
            logger.error("❌ No valid access token available. Please authenticate via OAuth first.");
            logger.info("🔗 Visit: http://localhost:8080/api/admin/oauth/login");
            return null;
            
        } catch (Exception e) {
            logger.error("❌ Error getting access token: {}", e.getMessage(), e);
            return null;
        }
    }
    
    /**
     * Authenticate with username and password using ROPC flow
     */
    public boolean authenticateWithCredentials(String username, String password) {
        try {
            logger.info("🔐 Authenticating with username/password...");
            
            String tokenUrl = String.format("https://login.microsoftonline.com/%s/oauth2/v2.0/token", tenantId);
            
            String body = String.format(
                "client_id=%s&client_secret=%s&username=%s&password=%s&grant_type=password&scope=%s",
                clientId, 
                URLEncoder.encode(clientSecret, "UTF-8"),
                URLEncoder.encode(username, "UTF-8"),
                URLEncoder.encode(password, "UTF-8"),
                URLEncoder.encode("https://graph.microsoft.com/.default", "UTF-8"));
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            
            HttpEntity<String> entity = new HttpEntity<>(body, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                tokenUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> tokenResponse = response.getBody();
                
                accessToken = (String) tokenResponse.get("access_token");
                refreshToken = (String) tokenResponse.get("refresh_token");
                
                // Calculate expiry time
                Integer expiresIn = (Integer) tokenResponse.get("expires_in");
                if (expiresIn != null) {
                    tokenExpiryTime = System.currentTimeMillis() + (expiresIn * 1000L);
                }
                
                logger.info("✅ Successfully authenticated with username/password");
                logger.info("🔑 Access token expires in: {} seconds", expiresIn);
                
                return true;
            } else {
                logger.error("❌ Failed to authenticate. Status: {}", response.getStatusCode());
                if (response.getBody() != null) {
                    logger.error("❌ Error details: {}", response.getBody());
                }
                return false;
            }
            
        } catch (Exception e) {
            logger.error("❌ Error authenticating with credentials: {}", e.getMessage(), e);
            return false;
        }
    }
    
    /**
     * Direct SharePoint access using session authentication
     * This bypasses OAuth and uses direct SharePoint API calls
     */
    public boolean authenticateDirectSharePoint(String username, String password) {
        try {
            logger.info("🔐 Attempting direct SharePoint authentication...");
            
            // Try to get SharePoint access token using different approach
            String tokenUrl = String.format("https://login.microsoftonline.com/%s/oauth2/v2.0/token", tenantId);
            
            // Use client credentials flow but with different scope
            String body = String.format(
                "client_id=%s&client_secret=%s&scope=https://graph.microsoft.com/.default&grant_type=client_credentials",
                clientId, 
                URLEncoder.encode(clientSecret, "UTF-8"));
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            
            HttpEntity<String> entity = new HttpEntity<>(body, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                tokenUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> tokenResponse = response.getBody();
                
                accessToken = (String) tokenResponse.get("access_token");
                
                // Calculate expiry time
                Integer expiresIn = (Integer) tokenResponse.get("expires_in");
                if (expiresIn != null) {
                    tokenExpiryTime = System.currentTimeMillis() + (expiresIn * 1000L);
                }
                
                logger.info("✅ Successfully obtained access token for SharePoint");
                logger.info("🔑 Access token expires in: {} seconds", expiresIn);
                
                return true;
            } else {
                logger.error("❌ Failed to get access token. Status: {}", response.getStatusCode());
                if (response.getBody() != null) {
                    logger.error("❌ Error details: {}", response.getBody());
                }
                return false;
            }
            
        } catch (Exception e) {
            logger.error("❌ Error getting SharePoint access: {}", e.getMessage(), e);
            return false;
        }
    }
    
    /**
     * Try to access SharePoint using different API endpoints
     */
    public boolean testSharePointAccess() {
        try {
            logger.info("🧪 Testing SharePoint access with client credentials...");
            
            String token = getAccessToken();
            if (token == null) {
                logger.error("❌ No access token available");
                return false;
            }
            
            // Test 1: Try to get tenant info
            String tenantUrl = "https://graph.microsoft.com/v1.0/organization";
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(token);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            try {
                @SuppressWarnings("unchecked")
                ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                    tenantUrl, HttpMethod.GET, entity, Map.class);
                
                if (response.getStatusCode() == HttpStatus.OK) {
                    logger.info("✅ Successfully accessed Microsoft Graph API");
                    logger.info("📊 Response: {}", response.getBody());
                    return true;
                } else {
                    logger.warn("⚠️ Graph API access failed: {}", response.getStatusCode());
                }
            } catch (Exception e) {
                logger.warn("⚠️ Graph API test failed: {}", e.getMessage());
            }
            
            // Test 2: Try to list sites
            String sitesUrl = "https://graph.microsoft.com/v1.0/sites";
            try {
                @SuppressWarnings("unchecked")
                ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                    sitesUrl, HttpMethod.GET, entity, Map.class);
                
                if (response.getStatusCode() == HttpStatus.OK) {
                    logger.info("✅ Successfully accessed SharePoint sites");
                    logger.info("📊 Sites response: {}", response.getBody());
                    return true;
                } else {
                    logger.warn("⚠️ Sites access failed: {}", response.getStatusCode());
                }
            } catch (Exception e) {
                logger.warn("⚠️ Sites test failed: {}", e.getMessage());
            }
            
            return false;
            
        } catch (Exception e) {
            logger.error("❌ Error testing SharePoint access: {}", e.getMessage(), e);
            return false;
        }
    }
    
    
    /**
     * Refresh access token using refresh token
     */
    private boolean refreshAccessToken() {
        try {
            logger.info("🔄 Refreshing access token...");
            
            String tokenUrl = String.format("https://login.microsoftonline.com/%s/oauth2/v2.0/token", tenantId);
            
            String body = String.format(
                "client_id=%s&scope=%s&refresh_token=%s&grant_type=refresh_token&client_secret=%s",
                clientId,
                URLEncoder.encode("https://graph.microsoft.com/Sites.Read.All https://graph.microsoft.com/Files.Read.All offline_access", "UTF-8"),
                refreshToken,
                URLEncoder.encode(clientSecret, "UTF-8"));
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            
            HttpEntity<String> entity = new HttpEntity<>(body, headers);
            
            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                tokenUrl, HttpMethod.POST, entity, Map.class);
            
            if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                Map<String, Object> tokenResponse = response.getBody();
                
                accessToken = (String) tokenResponse.get("access_token");
                String newRefreshToken = (String) tokenResponse.get("refresh_token");
                if (newRefreshToken != null) {
                    refreshToken = newRefreshToken;
                }
                
                // Calculate expiry time
                Integer expiresIn = (Integer) tokenResponse.get("expires_in");
                if (expiresIn != null) {
                    tokenExpiryTime = System.currentTimeMillis() + (expiresIn * 1000L);
                }
                
                logger.info("✅ Successfully refreshed access token");
                
                // Save refreshed tokens
                saveTokens();
                
                return true;
            } else {
                logger.error("❌ Failed to refresh access token. Status: {}", response.getStatusCode());
                return false;
            }
            
        } catch (Exception e) {
            logger.error("❌ Error refreshing access token: {}", e.getMessage(), e);
            return false;
        }
    }
    
    
    /**
     * Get SharePoint site ID
     */
    private String getSiteId() {
        try {
            String token = accessToken;
            if (token == null) return null;
            
            // Use the most basic approach - search for the site by name
            String searchUrl = "https://graph.microsoft.com/v1.0/sites?search=PeopleandCulture";
            
            logger.info("🔍 Searching for SharePoint site: {}", searchUrl);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(token);
            headers.setContentType(MediaType.APPLICATION_JSON);
            
            HttpEntity<String> entity = new HttpEntity<>(headers);
            
            try {
                @SuppressWarnings("unchecked")
                ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) restTemplate.exchange(
                    searchUrl, HttpMethod.GET, entity, Map.class);
                
                if (response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
                    Map<String, Object> responseBody = response.getBody();
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> sites = (List<Map<String, Object>>) responseBody.get("value");
                    
                    if (sites != null && !sites.isEmpty()) {
                        // Take the first matching site
                        Map<String, Object> site = sites.get(0);
                        String siteId = (String) site.get("id");
                        String siteName = (String) site.get("displayName");
                        
                        logger.info("✅ Found SharePoint site: {} (ID: {})", siteName, siteId);
                        return siteId;
                    } else {
                        logger.warn("⚠️ No sites found matching 'PeopleandCulture'");
                    }
                } else {
                    logger.warn("⚠️ Site search failed with status: {}", response.getStatusCode());
                }
                
            } catch (Exception e) {
                logger.error("❌ Error searching for SharePoint site: {}", e.getMessage(), e);
            }
            
            return null;

            
        } catch (Exception e) {
            logger.error("❌ Error getting site ID: {}", e.getMessage(), e);
            return null;
        }
    }
    
    /**
     * Test SharePoint connection
     */
    public Map<String, Object> testConnection() {
        try {
            logger.info("🧪 Testing real SharePoint connection...");
            
            // Test 1: Get access token from OAuth flow
            String token = getAccessToken();
            if (token == null) {
                return Map.of(
                    "success", false,
                    "error", "Failed to get SharePoint access token. Please authenticate via OAuth: http://localhost:8080/api/admin/oauth/login",
                    "step", "Authentication"
                );
            }
            
            // Test 2: Get site ID
            String siteId = getSiteId();
            if (siteId == null) {
                return Map.of(
                    "success", false,
                    "error", "Failed to get SharePoint site ID",
                    "step", "Site Access",
                    "tokenStatus", "Valid"
                );
            }
            
            // Test 3: Try to fetch some content
            List<SharePointItem> items = fetchAllSharePointContent(siteId);
            
            return Map.of(
                "success", true,
                "message", "SharePoint connection successful",
                "siteId", siteId,
                "contentItems", items.size(),
                "status", "Ready for content ingestion"
            );
            
        } catch (Exception e) {
            logger.error("❌ Error testing SharePoint connection: {}", e.getMessage(), e);
            return Map.of(
                "success", false,
                "error", e.getMessage(),
                "step", "Connection Test"
            );
        }
    }
    
    /**
     * Get service statistics
     */
    public Map<String, Object> getStats() {
        try {
            long totalDocuments = documentRepository.count();
            long sharePointDocuments = documentRepository.findByDocumentType("SharePoint Page").size();
            long sharePointDocDocuments = documentRepository.findByDocumentType("SharePoint Document").size();
            
            Map<String, Object> stats = new HashMap<>();
            stats.put("totalDocuments", totalDocuments);
            stats.put("sharePointPages", sharePointDocuments);
            stats.put("sharePointDocuments", sharePointDocDocuments);
            stats.put("pdfDocuments", totalDocuments - sharePointDocuments - sharePointDocDocuments);
            stats.put("systemStatus", totalDocuments > 0 ? "SharePoint Active" : "Empty");
            
            return stats;
            
        } catch (Exception e) {
            logger.error("❌ Error getting stats: {}", e.getMessage(), e);
            return Map.of("error", e.getMessage());
        }
    }
    
    /**
     * Save tokens to file for persistence
     */
    private void saveTokens() {
        try {
            Map<String, Object> tokenData = new HashMap<>();
            tokenData.put("accessToken", accessToken);
            tokenData.put("refreshToken", refreshToken);
            tokenData.put("tokenExpiryTime", tokenExpiryTime);
            tokenData.put("savedAt", System.currentTimeMillis());
            
            ObjectMapper mapper = new ObjectMapper();
            File tokenFile = new File(TOKEN_FILE);
            mapper.writeValue(tokenFile, tokenData);
            
            logger.info("💾 Tokens saved to file");
        } catch (Exception e) {
            logger.warn("⚠️ Could not save tokens: {}", e.getMessage());
        }
    }
    
    /**
     * Load tokens from file
     */
    private boolean loadTokens() {
        try {
            File tokenFile = new File(TOKEN_FILE);
            if (!tokenFile.exists()) {
                return false;
            }
            
            ObjectMapper mapper = new ObjectMapper();
            @SuppressWarnings("unchecked")
            Map<String, Object> tokenData = mapper.readValue(tokenFile, Map.class);
            
            accessToken = (String) tokenData.get("accessToken");
            refreshToken = (String) tokenData.get("refreshToken");
            tokenExpiryTime = ((Number) tokenData.get("tokenExpiryTime")).longValue();
            
            // Check if tokens are still valid
            if (accessToken != null && System.currentTimeMillis() < tokenExpiryTime) {
                logger.info("✅ Loaded valid tokens from file");
                return true;
            } else if (refreshToken != null) {
                logger.info("🔄 Loaded refresh token, attempting to refresh access token...");
                return refreshAccessToken();
            }
            
        } catch (Exception e) {
            logger.warn("⚠️ Could not load tokens: {}", e.getMessage());
        }
        
        return false;
    }
    
    /**
     * Clear saved tokens
     */
    private void clearSavedTokens() {
        try {
            File tokenFile = new File(TOKEN_FILE);
            if (tokenFile.exists()) {
                tokenFile.delete();
                logger.info("🗑️ Cleared saved tokens");
            }
        } catch (Exception e) {
            logger.warn("⚠️ Could not clear saved tokens: {}", e.getMessage());
        }
    }
    
    /**
     * SharePoint Item data class
     */
    public static class SharePointItem {
        private final String id;
        private final String title;
        private final String webUrl;
        private final String content;
        private final String type;
        private final String mimeType;
        private final byte[] rawBytes; // For downloaded files
        
        // Constructor for items with already extracted content (pages)
        public SharePointItem(String id, String title, String webUrl, String content, String type) {
            this.id = id;
            this.title = title;
            this.webUrl = webUrl;
            this.content = content;
            this.type = type;
            this.mimeType = null;
            this.rawBytes = null;
        }
        
        // Constructor for raw downloaded files (documents)
        public SharePointItem(String id, String title, String webUrl, String type, String mimeType, byte[] rawBytes) {
            this.id = id;
            this.title = title;
            this.webUrl = webUrl;
            this.content = null; // Will be extracted later
            this.type = type;
            this.mimeType = mimeType;
            this.rawBytes = rawBytes;
        }
        
        public String getId() { return id; }
        public String getTitle() { return title; }
        public String getWebUrl() { return webUrl; }
        public String getContent() { return content; }
        public String getType() { return type; }
        public String getMimeType() { return mimeType; }
        public byte[] getRawBytes() { return rawBytes; }
        
        public boolean hasContent() { 
            return content != null && !content.trim().isEmpty(); 
        }
        
        public boolean hasRawData() { 
            return rawBytes != null && rawBytes.length > 0; 
        }
        
        @Override
        public String toString() {
            return "SharePointItem{" +
                    "id='" + id + '\'' +
                    ", title='" + title + '\'' +
                    ", webUrl='" + webUrl + '\'' +
                    ", type='" + type + '\'' +
                    ", hasContent=" + hasContent() +
                    ", hasRawData=" + hasRawData() +
                    ", rawBytesSize=" + (rawBytes != null ? rawBytes.length : 0) +
                    '}';
        }
    }
}