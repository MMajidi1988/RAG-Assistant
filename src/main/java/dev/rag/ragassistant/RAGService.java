package dev.rag.ragassistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.cache.annotation.Cacheable;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * RAG Service for text-embedding-3-large + gpt-4o
 *
 * Clean, optimized implementation designed specifically for high-quality models:
 * - High-quality 3072-dimensional embeddings
 * - JSON storage with manual similarity calculation
 * - Intelligent context building for gpt-4o
 * - Caching for performance
 * - Simplified, efficient retrieval pipeline
 */
@Service
public class RAGService {

    private static final Logger logger = LoggerFactory.getLogger(RAGService.class);

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private OpenAIEmbeddingService embeddingService;

    @Autowired
    private ChatGPTService chatGPTService;

    @Value("${rag.optimized.max-results:8}")
    private int maxResults;

    @Value("${rag.optimized.similarity-threshold:0.1}")
    private double similarityThreshold;

    @Value("${rag.hybrid.enabled:true}")
    private boolean hybridSearchEnabled;

    @Value("${rag.hybrid.vector-weight:0.7}")
    private double vectorWeight;

    @Value("${rag.hybrid.keyword-weight:0.3}")
    private double keywordWeight;

    @Value("${rag.optimized.context-max-length:8000}")
    private int maxContextLength;

    @Value("${rag.link-validation.enabled:false}")
    private boolean linkValidationEnabled;

    @Value("${rag.link-validation.timeout-ms:3000}")
    private int linkValidationTimeoutMs;

    @Value("${rag.link-validation.strict-relevance:true}")
    private boolean strictLinkRelevance;

    @Value("${rag.link-validation.content-question-patterns:what,how,when,where,which,explain,describe,tell me about,list,show me}")
    private String contentQuestionPatterns;

    @Value("${rag.link-validation.contact-question-patterns:who,contact,reach,speak to,talk to,get in touch}")
    private String contactQuestionPatterns;

    @Value("${rag.link-validation.directory-page-patterns:who,contact,directory,team,staff}")
    private String directoryPagePatterns;

    @Value("${rag.query-enhancement.moving-patterns:moving,permanent,residence,relocation}")
    private String movingPatterns;

    @Value("${rag.query-enhancement.leave-patterns:leave,day off,time off}")
    private String leavePatterns;

    @Value("${rag.query-enhancement.employment-keywords:employment,terms,moving,relocation,permanent,residence,place,compassionate,leave}")
    private String employmentKeywords;

    @Value("${rag.debugging.document-match-patterns:employment,terms,moving,permanent place}")
    private String documentMatchPatterns;

    @Value("${rag.comprehensive.max-results:15}")
    private int comprehensiveMaxResults;

    @Value("${rag.comprehensive.similarity-threshold:0.15}")
    private double comprehensiveSimilarityThreshold;

    @Value("${rag.comprehensive.context-max-length:12000}")
    private int comprehensiveContextMaxLength;

    @Value("${ai.debugging.comprehensive-question-patterns:all,complete,entire,mention}")
    private String comprehensiveQuestionPatterns;

    /**
     * Optional comma-separated substrings (e.g. your company intranet host) used to boost link scoring.
     * Leave empty for a generic deployment.
     */
    @Value("${rag.company-domain-hints:}")
    private String companyDomainHintsRaw;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private boolean matchesCompanyDomainHint(String lowerUrlOrLink) {
        if (companyDomainHintsRaw == null || companyDomainHintsRaw.isBlank()) {
            return false;
        }
        for (String part : companyDomainHintsRaw.split(",")) {
            String hint = part.trim().toLowerCase();
            if (!hint.isEmpty() && lowerUrlOrLink.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    public RAGService() {
        logger.info("🚀 Initializing RAG Service for text-embedding-3-large + gpt-4o");
        logger.info("🔍 Hybrid search enabled: {}", hybridSearchEnabled);
    }

    /**
     * Main entry point - optimized for gpt-4o's advanced capabilities
     */
    public String generateContext(String question, String country, List<String> conversationHistory) {
        long startTime = System.currentTimeMillis();

        try {
            logger.info("🔍 Optimized RAG: Processing '{}' for country '{}'", question, country);

            // Step 1: Enhance query with conversation context and generate embedding
            String enhancedQuestion = enhanceQueryWithHistory(question, conversationHistory);
            double[] queryEmbedding = generateQueryEmbedding(enhancedQuestion, country);
            if (queryEmbedding == null) {
                logger.error("❌ Query embedding is null, using fallback");
                return generateFallbackContext(question, country);
            }

            // Step 2: Check if this is a comprehensive question and adjust settings
            boolean isComprehensiveQuestion = isComprehensiveQuestion(question);

            // Step 3: Hybrid search (vector + keyword) or pure vector search
            List<ScoredDocument> relevantDocs;
            if (hybridSearchEnabled) {
                relevantDocs = performHybridSearch(queryEmbedding, question, country, isComprehensiveQuestion);
            } else {
                relevantDocs = performVectorSearch(queryEmbedding, country, isComprehensiveQuestion, question);
            }

            if (relevantDocs.isEmpty()) {
                logger.warn("⚠️ No relevant documents found for query");
                return generateFallbackContext(question, country);
            }

            // Step 4: Build optimized context for gpt-4o
            String context = buildOptimizedContext(relevantDocs, question, country, isComprehensiveQuestion);

            long duration = System.currentTimeMillis() - startTime;
            logger.info("✅ Optimized RAG completed in {}ms, found {} docs, context: {} chars",
                    duration, relevantDocs.size(), context.length());


            return context;

        } catch (Exception e) {
            logger.error("❌ Error in Optimized RAG: {}", e.getMessage(), e);
            return generateFallbackContext(question, country);
        }
    }

    /**
     * Generate query embedding with caching
     * Enhanced to include multilingual terms for better cross-language matching
     * Cache key includes both question and country to ensure different embeddings for different countries
     */
    @Cacheable(value = "queryEmbeddings", key = "'emb_' + #question + '_' + #country")
    protected double[] generateQueryEmbedding(String question, String country) {
        try {
            // Enhance query with context for better embedding, including multilingual terms
            String enhancedQuery = enhanceQueryForEmbedding(question, country);

            double[] embedding = embeddingService.generateEmbedding(enhancedQuery);
            if (embedding == null) {
                logger.error("❌ Embedding service returned null");
            }
            return embedding;
        } catch (Exception e) {
            logger.error("Failed to generate query embedding: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * Hybrid search: Combines vector similarity with keyword matching
     */
    private List<ScoredDocument> performHybridSearch(double[] queryEmbedding, String question,
                                                     String country, boolean isComprehensive) {
        try {
            logger.debug("🔍 Performing hybrid search (vector + keyword) for: {}", question);

            // 1. Vector search
            List<ScoredDocument> vectorResults = performVectorSearch(
                    queryEmbedding, country, isComprehensive, question);

            // 2. Extract key terms from question with Swedish translations for Sweden
            List<String> keyTerms = extractKeyTerms(question, country);

            // 3. Keyword search
            List<Document> keywordResults = new ArrayList<>();
            if (!keyTerms.isEmpty()) {
                String term1 = keyTerms.size() > 0 ? keyTerms.get(0) : "";
                String term2 = keyTerms.size() > 1 ? keyTerms.get(1) : term1;
                String term3 = keyTerms.size() > 2 ? keyTerms.get(2) : term1;

                keywordResults = documentRepository.findByKeywordSearch(country, term1, term2, term3);
                logger.debug("📝 Keyword search found {} documents with terms: {}, {}, {}", 
                    keywordResults.size(), term1, term2, term3);
                    
                // Log document types and titles for debugging
                if (logger.isDebugEnabled() && !keywordResults.isEmpty()) {
                    Map<String, Long> typeCount = keywordResults.stream()
                        .collect(Collectors.groupingBy(
                            doc -> doc.getDocumentType() != null ? doc.getDocumentType() : "Unknown",
                            Collectors.counting()));
                    logger.debug("📊 Document types found: {}", typeCount);
                    
                    // Removed verbose document listing - summarized in keyword search result
                }
            }

            // 4. Merge results with weighted scores
            // FIXED: Prioritize vector search results (more accurate) over keyword-only results
            Map<Long, ScoredDocument> merged = new HashMap<>();

            // Add vector results - these are more accurate, so use full score (not weighted down)
            for (ScoredDocument doc : vectorResults) {
                // Use the full vector score, not weighted down, to ensure vector results are prioritized
                merged.put(doc.getDocument().getId(),
                        new ScoredDocument(doc.getDocument(), doc.getScore(), "hybrid-vector"));
            }

            // Add/boost keyword results - but only if they add value
            for (Document doc : keywordResults) {
                Long docId = doc.getId();
                if (merged.containsKey(docId)) {
                    // Document appears in both - boost score (this is the best case)
                    ScoredDocument existing = merged.get(docId);
                    // Boost by adding keyword weight, but cap at 1.0
                    double boostedScore = Math.min(existing.getScore() + keywordWeight, 1.0);
                    merged.put(docId,
                            new ScoredDocument(doc, boostedScore, "hybrid-both"));
                    logger.debug("✨ Boosted document {} (appears in both searches, score: {})", 
                        doc.getTitle(), String.format("%.3f", boostedScore));
                } else {
                    // Only in keyword results - be more selective
                    // Only add if it has strong title match (e.g., "Bilpolicy" in title)
                    String docContent = doc.getContent().toLowerCase();
                    String docTitle = doc.getTitle().toLowerCase();
                    
                    // Check for title matches first (most reliable indicator of relevance)
                    boolean hasTitleMatch = false;
                    boolean hasStrongContentMatch = false;
                    
                    for (String term : keyTerms) {
                        String lowerTerm = term.toLowerCase();
                        // Title match is most reliable - e.g., "Bilpolicy" in title
                        if (docTitle.contains(lowerTerm)) {
                            hasTitleMatch = true;
                            break;
                        }
                    }
                    
                    // For content matches, require multiple terms to avoid false positives
                    int contentMatchCount = 0;
                    for (String term : keyTerms) {
                        String lowerTerm = term.toLowerCase();
                        if (docContent.contains(lowerTerm)) {
                            contentMatchCount++;
                        }
                    }
                    // Require at least 2 keyword matches in content to be considered relevant
                    hasStrongContentMatch = contentMatchCount >= 2;
                    
                    // Only add keyword-only documents if they have strong relevance signals
                    if (hasTitleMatch) {
                        // Title match is strong signal - add with moderate score
                        double score = keywordWeight * 1.5; // 0.3 * 1.5 = 0.45
                        merged.put(docId,
                                new ScoredDocument(doc, score, "hybrid-keyword-title"));
                        // Removed verbose keyword document logging - summarized in hybrid search result
                    } else if (hasStrongContentMatch) {
                        // Multiple keyword matches in content - add with lower score
                        double score = keywordWeight; // 0.3
                        merged.put(docId,
                                new ScoredDocument(doc, score, "hybrid-keyword-multilingual"));
                        // Removed verbose keyword document logging - summarized in hybrid search result
                    } else {
                        // Weak match - skip to avoid false positives
                        // Removed verbose skip logging - too many false positives
                    }
                }
            }

            // 5. Sort and return top results
            int currentMaxResults = isComprehensive ? comprehensiveMaxResults : maxResults;
            List<ScoredDocument> results = merged.values().stream()
                    .sorted((a, b) -> Double.compare(b.getScore(), a.getScore()))
                    .limit(currentMaxResults)
                    .collect(Collectors.toList());

            logger.info("🎯 Hybrid search: {} vector + {} keyword = {} merged results",
                    vectorResults.size(), keywordResults.size(), results.size());
            
            // Log top results for debugging
            if (logger.isDebugEnabled() && !results.isEmpty()) {
                logger.debug("📋 Top {} documents after hybrid search:", Math.min(5, results.size()));
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    ScoredDocument sd = results.get(i);
                    logger.debug("  {}. {} (score: {}, method: {})", 
                        i + 1, sd.getDocument().getTitle(), String.format("%.3f", sd.getScore()), sd.getMethod());
                }
            }

            return results;

        } catch (Exception e) {
            logger.error("❌ Hybrid search failed, falling back to vector search: {}", e.getMessage());
            return performVectorSearch(queryEmbedding, country, isComprehensive, question);
        }
    }

    /**
     * Extract key terms from question for keyword search, with dynamic translations for non-English countries
     * ENHANCED: Extracts more terms for better multilingual matching
     * ENHANCED: Normalizes abbreviations (e.g., "SW engineer" -> "software engineer")
     * FIXED: Preserves compound terms like "off-boarding" and "offboarding" to prevent splitting into "off" and "boarding"
     */
    private List<String> extractKeyTerms(String question, String country) {
        List<String> keyTerms = new ArrayList<>();
        
        // Normalize common abbreviations and compound terms before processing
        String normalizedQuestion = normalizeAbbreviations(question);
        
        // CRITICAL FIX: Extract and preserve compound terms BEFORE splitting
        // This prevents "off-boarding" from being split into "off" and "boarding"
        String lowerQuestion = normalizedQuestion.toLowerCase();
        Set<String> extractedCompoundTerms = new LinkedHashSet<>();
        
        // Extract off-boarding/offboarding variations (with or without hyphen, with or without space)
        if (lowerQuestion.contains("off-boarding") || lowerQuestion.contains("offboarding") || 
            lowerQuestion.contains("off boarding")) {
            extractedCompoundTerms.add("offboarding");
            // Remove the term from question to avoid double extraction (use word boundaries to be safe)
            normalizedQuestion = normalizedQuestion.replaceAll("(?i)\\boff[-\\s]?boarding\\b", " ");
        }
        
        // Extract on-boarding/onboarding variations
        if (lowerQuestion.contains("on-boarding") || lowerQuestion.contains("onboarding") || 
            lowerQuestion.contains("on boarding")) {
            extractedCompoundTerms.add("onboarding");
            // Remove the term from question to avoid double extraction (use word boundaries to be safe)
            normalizedQuestion = normalizedQuestion.replaceAll("(?i)\\bon[-\\s]?boarding\\b", " ");
        }
        
        // Add extracted compound terms first (they have highest priority)
        keyTerms.addAll(extractedCompoundTerms);
        
        // Now split the remaining question
        String[] words = normalizedQuestion.toLowerCase()
                .replaceAll("[^a-z0-9åäöæø\\s]", " ") // Include Nordic characters
                .split("\\s+");

        // Filter out question words and focus on content terms
        // Note: "har" appears in both English and Nordic, but Set.of() will handle duplicates
        Set<String> questionWords = Set.of("do", "we", "have", "any", "is", "there", "are", "what", "how", "when", "where", "why",
                                          "vil", "har", "er", "hva", "hvordan", "når", "hvor", "hvorfor", // Norwegian/Danish
                                          "vill", "är", "vad", "hur", "när", "var", "varför"); // Swedish (removed duplicate "har")
        
        // Extract more content terms (increased from 2 to 5 for better matching)
        // Skip words that are part of compound terms we already extracted
        for (String word : words) {
            // Skip "off" and "boarding" if we already extracted "offboarding"
            if (extractedCompoundTerms.contains("offboarding") && (word.equals("off") || word.equals("boarding"))) {
                continue;
            }
            // Skip "on" and "boarding" if we already extracted "onboarding"
            if (extractedCompoundTerms.contains("onboarding") && (word.equals("on") || word.equals("boarding"))) {
                continue;
            }
            
            if (word.length() >= 3 && !isStopWord(word) && !questionWords.contains(word)) {
                keyTerms.add(word);
                if (keyTerms.size() >= 5) break; // Increased to 5 content terms
            }
        }
        
        // Also add multi-word phrases for better matching (e.g., "software engineer", "engineering team")
        if (lowerQuestion.contains("software engineer") || lowerQuestion.contains("sw engineer")) {
            keyTerms.add("software engineer");
        }
        if (lowerQuestion.contains("engineering team")) {
            keyTerms.add("engineering team");
        }
        if (lowerQuestion.contains("organizational chart") || lowerQuestion.contains("org chart")) {
            keyTerms.add("organizational chart");
        }

        // For non-English countries, expand with translated terms
        String targetLanguage = chatGPTService.getLanguageFromCountry(country);
        if (!"English".equalsIgnoreCase(targetLanguage) && !keyTerms.isEmpty()) {
            keyTerms = expandWithTranslatedTerms(keyTerms, normalizedQuestion, targetLanguage, country);
        }

        // Expand with synonyms to improve semantic matching
        // This helps match queries like "smoking restriction" with documents containing "smoking forbidden"
        keyTerms = expandWithSynonyms(keyTerms);

        return keyTerms;
    }
    
    /**
     * Normalize common abbreviations in questions for better matching
     * e.g., "SW engineer" -> "software engineer"
     */
    private String normalizeAbbreviations(String question) {
        String normalized = question;
        
        // Normalize "SW engineer" or "SW Engineer" to "software engineer"
        normalized = normalized.replaceAll("\\bSW\\s+engineer\\b", "software engineer");
        normalized = normalized.replaceAll("\\bsw\\s+engineer\\b", "software engineer");
        normalized = normalized.replaceAll("\\bSw\\s+engineer\\b", "software engineer");
        
        // Normalize "org chart" to "organizational chart"
        normalized = normalized.replaceAll("\\borg\\s+chart\\b", "organizational chart");
        normalized = normalized.replaceAll("\\bOrg\\s+chart\\b", "organizational chart");
        normalized = normalized.replaceAll("\\bORG\\s+chart\\b", "organizational chart");
        
        return normalized;
    }

    /**
     * Expand key terms with translated terms using OpenAI for better search in non-English documents
     * FIXED: Handle duplicate elements properly using LinkedHashSet to preserve order
     */
    private List<String> expandWithTranslatedTerms(List<String> englishTerms, String question, 
                                                   String targetLanguage, String country) {
        String combinedTerms = String.join(" ", englishTerms);
        
        try {
            List<String> expandedTerms = chatGPTService.translateKeywordsForSearch(
                combinedTerms, targetLanguage);
            
            // Use LinkedHashSet to avoid duplicates while preserving order
            LinkedHashSet<String> uniqueTerms = new LinkedHashSet<>(expandedTerms);
            
            // Add original terms (will automatically skip duplicates)
            uniqueTerms.addAll(englishTerms);
            
            List<String> result = new ArrayList<>(uniqueTerms);
            
            logger.debug("🌍 Expanded terms for {} ({}): {} -> {} unique terms: {}", 
                country, targetLanguage, combinedTerms, result.size(), result);
            
            return result.stream()
                    .limit(8)
                    .collect(Collectors.toList());
            
        } catch (Exception e) {
            logger.warn("⚠️ Failed to translate terms for {}: {}, using original terms", 
                targetLanguage, e.getMessage());
            return new ArrayList<>(englishTerms); // Return a new list to avoid modification issues
        }
    }

    /**
     * Get synonyms for a given term to improve semantic matching
     * This helps match user queries with different terminology than what's in the database
     * Example: "restriction" -> ["forbidden", "prohibited", "banned", "not allowed"]
     */
    private List<String> getSynonyms(String term) {
        if (term == null || term.isEmpty()) {
            return Collections.emptyList();
        }
        
        String lowerTerm = term.toLowerCase().trim();
        List<String> synonyms = new ArrayList<>();
        
        // HR policy and rule synonyms
        if (lowerTerm.equals("restriction") || lowerTerm.equals("restrict") || lowerTerm.equals("restricted")) {
            synonyms.addAll(Arrays.asList("forbidden", "prohibited", "banned", "not allowed", 
                                         "not permitted", "disallowed", "barred", "restricted"));
        }
        if (lowerTerm.equals("forbidden") || lowerTerm.equals("forbid")) {
            synonyms.addAll(Arrays.asList("restriction", "prohibited", "banned", "not allowed", 
                                         "not permitted", "disallowed", "barred", "restricted"));
        }
        if (lowerTerm.equals("prohibited") || lowerTerm.equals("prohibit")) {
            synonyms.addAll(Arrays.asList("forbidden", "restriction", "banned", "not allowed", 
                                         "not permitted", "disallowed", "barred", "restricted"));
        }
        if (lowerTerm.equals("banned") || lowerTerm.equals("ban")) {
            synonyms.addAll(Arrays.asList("forbidden", "prohibited", "restriction", "not allowed", 
                                         "not permitted", "disallowed", "barred", "restricted"));
        }
        
        // Policy and rule synonyms
        if (lowerTerm.equals("policy") || lowerTerm.equals("policies")) {
            synonyms.addAll(Arrays.asList("rule", "rules", "regulation", "regulations", 
                                         "guideline", "guidelines", "procedure", "procedures"));
        }
        if (lowerTerm.equals("rule") || lowerTerm.equals("rules")) {
            synonyms.addAll(Arrays.asList("policy", "policies", "regulation", "regulations", 
                                         "guideline", "guidelines", "procedure", "procedures"));
        }
        
        // Requirement synonyms
        if (lowerTerm.equals("requirement") || lowerTerm.equals("required") || lowerTerm.equals("require")) {
            synonyms.addAll(Arrays.asList("mandatory", "necessary", "needed", "obligatory", 
                                         "compulsory", "essential", "prerequisite"));
        }
        if (lowerTerm.equals("mandatory")) {
            synonyms.addAll(Arrays.asList("requirement", "required", "necessary", "needed", 
                                         "obligatory", "compulsory", "essential"));
        }
        
        // Allowance and permission synonyms
        if (lowerTerm.equals("allowed") || lowerTerm.equals("allow") || lowerTerm.equals("permit")) {
            synonyms.addAll(Arrays.asList("permitted", "authorized", "approved", "acceptable"));
        }
        if (lowerTerm.equals("permitted") || lowerTerm.equals("permission")) {
            synonyms.addAll(Arrays.asList("allowed", "authorized", "approved", "acceptable"));
        }
        
        // Benefit and advantage synonyms
        if (lowerTerm.equals("benefit") || lowerTerm.equals("benefits")) {
            synonyms.addAll(Arrays.asList("advantage", "perk", "perks", "allowance", "allowances", 
                                         "subsidy", "subsidies", "entitlement", "entitlements"));
        }
        if (lowerTerm.equals("perk") || lowerTerm.equals("perks")) {
            synonyms.addAll(Arrays.asList("benefit", "benefits", "advantage", "allowance", 
                                         "subsidy", "entitlement"));
        }
        
        // Leave and vacation synonyms
        if (lowerTerm.equals("leave") || lowerTerm.equals("vacation")) {
            synonyms.addAll(Arrays.asList("holiday", "holidays", "time off", "absence", 
                                         "break", "days off"));
        }
        if (lowerTerm.equals("holiday") || lowerTerm.equals("holidays")) {
            synonyms.addAll(Arrays.asList("leave", "vacation", "time off", "absence", "break"));
        }
        
        // Contact and support synonyms
        if (lowerTerm.equals("contact") || lowerTerm.equals("reach")) {
            synonyms.addAll(Arrays.asList("get in touch", "speak to", "talk to", "reach out", 
                                         "connect with", "reach"));
        }
        if (lowerTerm.equals("support") || lowerTerm.equals("help")) {
            synonyms.addAll(Arrays.asList("assistance", "aid", "guidance", "help", "support"));
        }
        
        // Office and workplace synonyms
        if (lowerTerm.equals("office") || lowerTerm.equals("workplace")) {
            synonyms.addAll(Arrays.asList("workplace", "work space", "workplace", "building", 
                                         "facility", "premises"));
        }
        
        // Access and entry synonyms
        if (lowerTerm.equals("access") || lowerTerm.equals("entry")) {
            synonyms.addAll(Arrays.asList("entry", "entrance", "admission", "entry", "access"));
        }
        
        // Remove duplicates and the original term itself
        LinkedHashSet<String> uniqueSynonyms = new LinkedHashSet<>(synonyms);
        uniqueSynonyms.remove(lowerTerm); // Remove the original term to avoid redundancy
        
        List<String> result = new ArrayList<>(uniqueSynonyms);
        // Removed verbose synonym logging - too repetitive
        
        return result;
    }

    /**
     * Expand a list of terms with their synonyms for better semantic matching
     */
    private List<String> expandWithSynonyms(List<String> terms) {
        if (terms == null || terms.isEmpty()) {
            return terms;
        }
        
        LinkedHashSet<String> expanded = new LinkedHashSet<>(terms);
        
        for (String term : terms) {
            List<String> synonyms = getSynonyms(term);
            expanded.addAll(synonyms);
        }
        
        List<String> result = new ArrayList<>(expanded);
        // Removed verbose term expansion logging - too repetitive
        
        return result;
    }

    /**
     * Check if the question is asking for comprehensive information
     */
    private boolean isComprehensiveQuestion(String question) {
        String[] comprehensivePatterns = comprehensiveQuestionPatterns.split(",");
        return java.util.Arrays.stream(comprehensivePatterns)
                .anyMatch(pattern -> question.toLowerCase().contains(pattern.trim()));
    }

    private List<ScoredDocument> performVectorSearch(double[] queryEmbedding, String country, boolean isComprehensive, String question) {
        try {
            // Get all documents for similarity calculation
            List<Document> candidates = documentRepository.findDocumentsForSimilarity(country);

            List<ScoredDocument> scoredDocs = new ArrayList<>();

            for (Document doc : candidates) {
                try {
                    // Check if embedding exists and is not null
                    if (doc.getEmbedding() == null || doc.getEmbedding().trim().isEmpty()) {
                        logger.debug("Skipping document {} - no embedding available", doc.getId());
                        continue;
                    }

                    // Parse JSON embedding
                    double[] docEmbedding = objectMapper.readValue(doc.getEmbedding(), double[].class);

                    // Validate embedding array
                    if (docEmbedding == null || docEmbedding.length == 0) {
                        logger.debug("Skipping document {} - invalid embedding array", doc.getId());
                        continue;
                    }

                    // Ensure embedding dimensions match
                    if (queryEmbedding.length != docEmbedding.length) {
                        logger.debug("Skipping document {} - embedding dimension mismatch: query={}, doc={}",
                                doc.getId(), queryEmbedding.length, docEmbedding.length);
                        continue;
                    }

                    double baseSimilarity = calculateCosineSimilarity(queryEmbedding, docEmbedding);
                    
                    // Enhanced relevance scoring - boost similarity based on multiple factors
                    double enhancedScore = calculateEnhancedRelevanceScore(doc, question, baseSimilarity, country);

                    // Use comprehensive settings if this is a comprehensive question
                    double currentThreshold = isComprehensive ? comprehensiveSimilarityThreshold : similarityThreshold;

                    if (enhancedScore >= currentThreshold) {
                        scoredDocs.add(new ScoredDocument(doc, enhancedScore, "enhanced_vector_search"));
                    }
                } catch (Exception e) {
                    logger.debug("Error processing document {}: {}", doc.getId(), e.getMessage());
                }
            }

            // Sort by similarity and limit results
            int currentMaxResults = isComprehensive ? comprehensiveMaxResults : maxResults;
            List<ScoredDocument> results = scoredDocs.stream()
                    .sorted((a, b) -> Double.compare(b.getScore(), a.getScore()))
                    .limit(currentMaxResults)
                    .collect(Collectors.toList());

            logger.debug("📄 Enhanced vector search: {} documents found", results.size());
            
            // Log top documents for debugging
            if (logger.isDebugEnabled() && !results.isEmpty()) {
                logger.debug("🏆 Top 3 documents:");
                for (int i = 0; i < Math.min(3, results.size()); i++) {
                    ScoredDocument doc = results.get(i);
                    logger.debug("  {}. {} (score: {}, type: {})", 
                               i + 1, cleanDocumentTitle(doc.getDocument().getTitle()), 
                               String.format("%.4f", doc.getScore()), doc.getDocument().getDocumentType());
                }
            }

            return results;

        } catch (Exception e) {
            logger.error("Vector search failed: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Build optimized context specifically for gpt-4o's capabilities
     * Enhanced to extract more detailed content for richer responses
     */
    private String buildOptimizedContext(List<ScoredDocument> documents, String question, String country, boolean isComprehensive) {
        StringBuilder context = new StringBuilder();

        context.append(String.format("RELEVANT HR DOCUMENTS FOR %s:\n\n", country.toUpperCase()));

        // Reorder documents to prioritize those with better content and links
        List<ScoredDocument> prioritizedDocs = prioritizeDocumentsForDetailedResponse(documents, question);

        int currentLength = 0;
        int docCount = 0;
        String primaryDocumentTitle = null;
        String primaryDocumentUrl = null;
        double bestScore = -1.0;
        int bestRichness = -1;
        ScoredDocument bestDocument = null;
        
        // Collect all relevant links from document content
        Set<String> allRelevantLinks = new LinkedHashSet<>();

        for (ScoredDocument scoredDoc : prioritizedDocs) {
            Document doc = scoredDoc.getDocument();

            // Calculate content richness to determine if we should prioritize this document
            // Include title in richness calculation since titles are highly indicative (e.g., "Bilpolicy" in title)
            int contentRichness = calculateContentRichness(doc.getContent(), question, doc.getTitle());
            boolean isHighQuality = contentRichness >= 5; // Documents with car policy terms get 5-20+ points
            

            // Track the best document for primary source
            // Prefer documents with: high similarity score AND high content richness AND valid source URL
            // This ensures we pick the most relevant document that actually has the answer
            if (doc.getSourceUrl() != null && !doc.getSourceUrl().trim().isEmpty()) {
                // Combined score: similarity (weighted 0.5) + richness normalized (weighted 0.5)
                // Increased richness weight to prioritize documents with more relevant content
                // Richness is normalized to 0-1 scale (assuming max richness around 50-60)
                double normalizedRichness = Math.min(contentRichness / 50.0, 1.0);
                
                // Bonus for documents with very high content richness (>= 15) - these are highly relevant
                double richnessBonus = 0.0;
                if (contentRichness >= 15) {
                    richnessBonus = 0.1; // Extra boost for highly relevant documents
                }
                
                // For insurance/damages questions, prioritize travel insurance documents
                String lowerTitle = doc.getTitle() != null ? doc.getTitle().toLowerCase() : "";
                String lowerQuestion = question.toLowerCase();
                String lowerContent = doc.getContent() != null ? doc.getContent().toLowerCase() : "";
                double topicBonus = 0.0;
                
                // Check if question is about damages/injuries
                boolean isDamagesQuestion = lowerQuestion.contains("damage") || 
                                           lowerQuestion.contains("injury") || 
                                           lowerQuestion.contains("injuris") ||
                                           lowerQuestion.contains("skade") || 
                                           lowerQuestion.contains("erstatning") ||
                                           lowerQuestion.contains("compensation");
                
                // Check if document is travel insurance (Vilkår-Reisefasilitet)
                // Be specific - only match travel insurance documents, not general insurance documents
                boolean isTravelInsuranceDoc = lowerTitle.contains("reisefasilitet") || 
                                               lowerTitle.contains("vilkaar") ||
                                               lowerTitle.contains("vilkår") || // with special character
                                               (lowerTitle.contains("travel") && lowerTitle.contains("insurance"));
                
                // Also check if content contains specific damage/injury terms (more reliable indicator)
                boolean hasSpecificDamageContent = lowerContent.contains("brudd") || // fracture
                                                  lowerContent.contains("brannskade") || // burn
                                                  lowerContent.contains("fracture") ||
                                                  lowerContent.contains("burn") ||
                                                  (lowerContent.contains("benbrudd") && lowerContent.contains("erstatning")); // bone fracture + compensation
                
                // Exclude general insurance documents (like "insurances" in manager handbook)
                boolean isGeneralInsuranceDoc = (lowerTitle.contains("insurance") || lowerTitle.contains("insurances")) &&
                                               !lowerTitle.contains("reisefasilitet") &&
                                               !lowerTitle.contains("vilkaar") &&
                                               !lowerTitle.contains("vilkår");
                
                if (isDamagesQuestion && (isTravelInsuranceDoc || hasSpecificDamageContent) && !isGeneralInsuranceDoc) {
                    topicBonus = 0.3; // Significant boost for topic-specific travel insurance documents with damage content
                    logger.debug("🎯 Topic bonus applied: {} (question: damages/injury, doc: travel insurance, bonus: {}, richness: {})", 
                        doc.getTitle(), topicBonus, contentRichness);
                }
                
                double combinedScore = (scoredDoc.getScore() * 0.5) + (normalizedRichness * 0.5) + 
                                      richnessBonus + topicBonus;
                
                if (combinedScore > bestScore) {
                    bestScore = combinedScore;
                    bestRichness = contentRichness;
                    bestDocument = scoredDoc;
                }
            }

            // Create detailed document summary with more content
            String docSummary = createDetailedDocumentSummary(doc, question, country);
            
            // Extract links from both the summary (what ChatGPT sees) and full content
            // This ensures we capture links that are in the extracted content
            Set<String> docLinks = new LinkedHashSet<>();
            
            // First, extract from the summary (most relevant - this is what ChatGPT sees)
            List<String> summaryLinks = extractRelevantLinks(docSummary, question);
            docLinks.addAll(summaryLinks);
            
            // Also extract from full content to catch any links that might have been in the original
            // but ensure we're not too strict with relevance since the document is already relevant
            List<String> contentLinks = extractRelevantLinks(doc.getContent(), question);
            docLinks.addAll(contentLinks);
            
            // Also do a simple URL extraction from summary to catch any URLs that might not pass relevance filter
            // but are clearly in the relevant content
            extractUrlsFromContentSimple(docSummary, docLinks);
            
            allRelevantLinks.addAll(docLinks);
            if (!docLinks.isEmpty()) {
                logger.debug("🔗 Found {} relevant links in document: {}", docLinks.size(), doc.getTitle());
            }

            // Check if adding this document would exceed context limit
            int currentMaxLength = isComprehensive ? comprehensiveContextMaxLength : maxContextLength;
            int reservedSpace = 500; // Space for instructions and formatting
            
            // If this is the first document and it exceeds the limit, truncate it
            if (docCount == 0 && docSummary.length() > currentMaxLength - reservedSpace) {
                logger.debug("⚠️ First document exceeds context limit ({} chars), truncating to {} chars", 
                    docSummary.length(), currentMaxLength - reservedSpace);
                docSummary = docSummary.substring(0, currentMaxLength - reservedSpace) + "...";
            }
            
            // If adding this document would exceed limit, be smart about it
            if (currentLength + docSummary.length() > currentMaxLength - reservedSpace && docCount > 0) {
                int remainingSpace = currentMaxLength - reservedSpace - currentLength;
                
                // Check if this document has high vector similarity (strong relevance signal)
                boolean hasHighSimilarity = scoredDoc.getScore() >= 0.6;
                
                // If this is a high-quality document (has relevant content) OR has high vector similarity, make room for it
                if ((isHighQuality || hasHighSimilarity) && remainingSpace < docSummary.length() && docCount > 0) {
                    // Truncate previous documents to make room for this high-quality/high-similarity one
                    logger.debug("💎 High-quality/high-similarity document found (richness: {}, similarity: {}), making room by truncating previous documents", 
                        contentRichness, String.format("%.3f", scoredDoc.getScore()));
                    // For now, just truncate this document to fit, but we could be smarter
                    if (remainingSpace > 1000) { // Only if we have meaningful space
                        docSummary = docSummary.substring(0, Math.min(remainingSpace, docSummary.length())) + "...";
                    } else {
                        logger.debug("⚠️ Not enough space for high-quality/high-similarity document, skipping");
                        continue; // Skip this document if we can't fit it
                    }
                } else if (remainingSpace > 500) { // Only truncate if we have meaningful space left
                    logger.debug("⚠️ Truncating document {} to fit context limit ({} chars available)", 
                        docCount + 1, remainingSpace);
                    docSummary = docSummary.substring(0, Math.min(remainingSpace, docSummary.length())) + "...";
                } else {
                    logger.debug("⚠️ Context limit reached, stopping at document {} (content richness: {}, similarity: {})", 
                        docCount, contentRichness, String.format("%.3f", scoredDoc.getScore()));
                    break;
                }
            }

            context.append(String.format("Document %d - %s:\n", ++docCount, cleanDocumentTitle(doc.getTitle())));
            context.append(String.format("%s\n\n", docSummary));
            
            // Log which documents are being included in context
            logger.info("📄 Added to context: {} (score: {}, richness: {}, summary length: {} chars, country: {})", 
                doc.getTitle(), String.format("%.3f", scoredDoc.getScore()), contentRichness, docSummary.length(), doc.getCountry());
            
            // Log a preview of the content being added for debugging
            if (docSummary.length() > 50) {
                String preview = docSummary.substring(0, Math.min(200, docSummary.length())).replaceAll("\n", " ");
                logger.info("📝 Content preview from {}: {}...", doc.getTitle(), preview);
                
                // Log if content seems too short (might indicate extraction issues)
                if (docSummary.length() < 200 && doc.getContent().length() > 1000) {
                    logger.warn("⚠️ Extracted content from {} is very short ({} chars) compared to original ({} chars) - might indicate extraction issues", 
                        doc.getTitle(), docSummary.length(), doc.getContent().length());
                }
            }

            currentLength += docSummary.length();
        }

        // Select the best primary document for source attribution
        // Priority order:
        // 1. Top-ranked document (first in prioritizedDocs) - always use if it has a valid source URL
        //    This ensures the source URL matches the document that was ranked highest by similarity
        // 2. Document with best combined score (similarity + richness) - only if top doc has no URL
        // 3. First document as fallback
        
        // Always prioritize the top-ranked document (by similarity score) if it has a valid source URL
        // This ensures the source URL corresponds to the most relevant document found
        ScoredDocument topDoc = docCount > 0 ? prioritizedDocs.get(0) : null;
        if (topDoc != null && topDoc.getDocument().getSourceUrl() != null && 
            !topDoc.getDocument().getSourceUrl().trim().isEmpty()) {
            primaryDocumentTitle = topDoc.getDocument().getTitle();
            primaryDocumentUrl = appendPageReferenceToUrl(
                topDoc.getDocument().getSourceUrl(), 
                topDoc.getDocument().getPageReference(),
                topDoc.getDocument().getDocumentType());
            logger.debug("🎯 Selected top-ranked document as primary source: {} (score: {})", 
                primaryDocumentTitle, String.format("%.3f", topDoc.getScore()));
        }
        
        // If top document doesn't have a source URL, use best document based on combined score
        if (primaryDocumentTitle == null && bestDocument != null && 
            bestDocument.getDocument().getSourceUrl() != null && 
            !bestDocument.getDocument().getSourceUrl().trim().isEmpty()) {
            primaryDocumentTitle = bestDocument.getDocument().getTitle();
            primaryDocumentUrl = appendPageReferenceToUrl(
                bestDocument.getDocument().getSourceUrl(),
                bestDocument.getDocument().getPageReference(),
                bestDocument.getDocument().getDocumentType());
            logger.debug("🎯 Selected primary source based on combined score: {} (score: {}, richness: {})", 
                primaryDocumentTitle, String.format("%.3f", bestScore), bestRichness);
        } 
        // Final fallback to first document
        else if (primaryDocumentTitle == null && docCount > 0 && 
                 prioritizedDocs.get(0).getDocument().getSourceUrl() != null &&
                 !prioritizedDocs.get(0).getDocument().getSourceUrl().trim().isEmpty()) {
            primaryDocumentTitle = prioritizedDocs.get(0).getDocument().getTitle();
            primaryDocumentUrl = appendPageReferenceToUrl(
                prioritizedDocs.get(0).getDocument().getSourceUrl(),
                prioritizedDocs.get(0).getDocument().getPageReference(),
                prioritizedDocs.get(0).getDocument().getDocumentType());
            logger.debug("🎯 Using first document as primary source (fallback): {}", primaryDocumentTitle);
        }

        // Add enhanced instructions for structured responses
        context.append("CRITICAL RESPONSE INSTRUCTIONS:\n");
        context.append("🚨 MANDATORY: You MUST extract and present ALL actual content from the documents above\n");
        context.append("🚨 NEVER say 'documents do not contain information' - if you see ANY relevant text, extract it\n");
        context.append("🚨 NEVER just reference documents - EXTRACT the actual content and present it\n");
        context.append("\n✅ WHAT TO DO:\n");
        context.append("- Start with emoji + title (e.g., '🚗 Car Policy Overview' or '🐶 Dogs at Work Policy')\n");
        context.append("- Extract EVERY sentence, rule, requirement, number, procedure from the documents\n");
        context.append("- Present information as organized bullet points with actual content\n");
        context.append("- Include ALL specific details: numbers, dates, percentages, requirements, procedures\n");
        context.append("- Copy exact wording for rules, definitions, and procedures\n");
        context.append("- Include contact information if mentioned\n");
        context.append("- Include ALL links/URLs that appear in the document content (forms, registration links, etc.)\n");
        context.append("\n❌ NEVER DO:\n");
        context.append("- Say 'documents do not contain detailed information' when content exists\n");
        context.append("- Use vague phrases like 'typically', 'usually', 'may include'\n");
        context.append("- Just reference documents without extracting content\n");
        context.append("- Make up information not in documents\n");
        context.append("\nEXAMPLE: If document says 'Dogs must be leashed at all times', write:\n");
        context.append("• Dogs must be leashed at all times\n");
        context.append("NOT: 'The policy outlines leash requirements'\n");
        
        // Add relevant links from document content
        if (!allRelevantLinks.isEmpty()) {
            context.append("\n🔗 RELEVANT LINKS FROM DOCUMENTS (include these in your response where appropriate):\n");
            for (String link : allRelevantLinks) {
                context.append(String.format("- %s\n", link));
            }
            context.append("IMPORTANT: Include these links in your response when they are relevant to the answer.\n");
            context.append("For example, if a document mentions a registration form link, include that link in your response.\n");
        }
        
        // Add primary document information for source attribution (only if we have a valid URL)
        if (primaryDocumentTitle != null && primaryDocumentUrl != null &&
            !primaryDocumentUrl.trim().isEmpty()) {
            context.append(String.format("\nPRIMARY SOURCE FOR LINK (use this link at the end, do NOT create your own):\nTitle: %s\nURL: %s\n", 
                cleanDocumentTitle(primaryDocumentTitle), primaryDocumentUrl));
            context.append("IMPORTANT: Include this link ONCE at the end of your response as: 'For more information, visit: [Title](URL)'\n");
            context.append("CRITICAL: Use the EXACT URL provided above - do NOT truncate it, do NOT modify it, include the COMPLETE URL including any file extensions or parameters.\n");
        }
        
        context.append("\n🎯 FINAL REMINDER: Extract ALL actual content from documents - users need real information, not references!");

        return context.toString();
    }

    /**
     * Prioritize documents for detailed responses - content quality over just links
     */
    private List<ScoredDocument> prioritizeDocumentsForDetailedResponse(List<ScoredDocument> documents, String question) {
        return documents.stream()
                .sorted((doc1, doc2) -> {
                    Document d1 = doc1.getDocument();
                    Document d2 = doc2.getDocument();
                    
                    // First, prioritize documents with perfect similarity scores (1.0000) - these are exact matches
                    boolean d1Perfect = doc1.getScore() >= 0.9999;
                    boolean d2Perfect = doc2.getScore() >= 0.9999;
                    if (d1Perfect != d2Perfect) {
                        return d2Perfect ? 1 : -1;
                    }
                    
                    // Second, prioritize by vector similarity score (this is the primary relevance signal)
                    // Vector similarity already captures semantic relevance, so it should be the main factor
                    int similarityCompare = Double.compare(doc2.getScore(), doc1.getScore());
                    if (similarityCompare != 0) {
                        return similarityCompare;
                    }
                    
                    // Third, prioritize documents with title matches based on question keywords (not just method)
                    // Extract key terms from question for title matching
                    List<String> questionKeywords = extractQueryKeywords(question);
                    String lowerQuestion = question.toLowerCase();
                    String d1Title = d1.getTitle() != null ? d1.getTitle().toLowerCase() : "";
                    String d2Title = d2.getTitle() != null ? d2.getTitle().toLowerCase() : "";
                    
                    // First, check for exact topic word matches (e.g., "offboarding" vs "onboarding")
                    // This prevents selecting onboarding docs when asking about offboarding
                    boolean d1HasExactTopic = hasExactTopicMatch(d1Title, lowerQuestion);
                    boolean d2HasExactTopic = hasExactTopicMatch(d2Title, lowerQuestion);
                    if (d1HasExactTopic != d2HasExactTopic) {
                        return d2HasExactTopic ? 1 : -1; // Prefer document with exact topic match
                    }
                    
                    // Check for exact title matches (e.g., "Organizational Charts & Role Descriptions" in title)
                    boolean d1TitleMatch = hasTitleMatch(d1Title, lowerQuestion, questionKeywords);
                    boolean d2TitleMatch = hasTitleMatch(d2Title, lowerQuestion, questionKeywords);
                    if (d1TitleMatch != d2TitleMatch) {
                        return d2TitleMatch ? 1 : -1;
                    }
                    
                    // Also check hybrid-keyword-title method (for keyword-only documents)
                    boolean d1MethodTitleMatch = "hybrid-keyword-title".equals(doc1.getMethod());
                    boolean d2MethodTitleMatch = "hybrid-keyword-title".equals(doc2.getMethod());
                    if (d1MethodTitleMatch != d2MethodTitleMatch) {
                        return d2MethodTitleMatch ? 1 : -1;
                    }
                    
                    // Then prioritize documents with more detailed content (content quality is important)
                    // Include title in richness calculation for better matching
                    // Only use content richness as a tiebreaker when similarity scores are equal
                    int contentScore1 = calculateContentRichness(d1.getContent(), question, d1.getTitle());
                    int contentScore2 = calculateContentRichness(d2.getContent(), question, d2.getTitle());
                    int contentCompare = Integer.compare(contentScore2, contentScore1);
                    if (contentCompare != 0) {
                        return contentCompare;
                    }
                    
                    // Then prioritize documents that appear in both searches (high confidence)
                    boolean d1InBoth = "hybrid-both".equals(doc1.getMethod());
                    boolean d2InBoth = "hybrid-both".equals(doc2.getMethod());
                    if (d1InBoth != d2InBoth) {
                        return d2InBoth ? 1 : -1;
                    }
                    
                    // Prioritize by document type (PDFs often have more detailed content)
                    int typeScore1 = getDocumentTypeScore(d1.getDocumentType());
                    int typeScore2 = getDocumentTypeScore(d2.getDocumentType());
                    
                    int typeCompare = Integer.compare(typeScore2, typeScore1);
                    if (typeCompare != 0) {
                        return typeCompare;
                    }
                    
                    // Fall back to similarity score
                    return Double.compare(doc2.getScore(), doc1.getScore());
                })
                .collect(Collectors.toList());
    }
    
    /**
     * Check if document title has exact topic word match with question
     * This helps distinguish between similar but opposite topics (e.g., onboarding vs offboarding)
     */
    private boolean hasExactTopicMatch(String title, String lowerQuestion) {
        if (title == null || title.isEmpty() || lowerQuestion == null || lowerQuestion.isEmpty()) {
            return false;
        }
        
        // Check for offboarding/onboarding distinction
        boolean questionHasOffboarding = lowerQuestion.contains("offboarding") || lowerQuestion.contains("off-boarding") || 
                                         lowerQuestion.contains("off boarding");
        boolean questionHasOnboarding = lowerQuestion.contains("onboarding") || lowerQuestion.contains("on-boarding") || 
                                        lowerQuestion.contains("on boarding");
        boolean titleHasOffboarding = title.contains("offboarding") || title.contains("off-boarding") || 
                                      title.contains("off boarding");
        boolean titleHasOnboarding = title.contains("onboarding") || title.contains("on-boarding") || 
                                     title.contains("on boarding");
        
        // If question is about offboarding, title must have offboarding (not just onboarding)
        if (questionHasOffboarding) {
            return titleHasOffboarding;
        }
        // If question is about onboarding, title must have onboarding (not just offboarding)
        if (questionHasOnboarding) {
            return titleHasOnboarding;
        }
        
        // For other topics, return true (no conflict)
        return true;
    }
    
    /**
     * Check if document title matches question keywords
     */
    private boolean hasTitleMatch(String title, String lowerQuestion, List<String> questionKeywords) {
        if (title == null || title.isEmpty()) {
            return false;
        }
        
        // First, check for conflicting topic words (e.g., "onboarding" vs "offboarding")
        // If question is about "offboarding" but title contains "onboarding" (without "off"), it's a mismatch
        boolean questionHasOffboarding = lowerQuestion.contains("offboarding") || lowerQuestion.contains("off-boarding") || 
                                         lowerQuestion.contains("off boarding");
        boolean questionHasOnboarding = lowerQuestion.contains("onboarding") || lowerQuestion.contains("on-boarding") || 
                                        lowerQuestion.contains("on boarding");
        boolean titleHasOffboarding = title.contains("offboarding") || title.contains("off-boarding") || 
                                      title.contains("off boarding");
        boolean titleHasOnboarding = title.contains("onboarding") || title.contains("on-boarding") || 
                                     title.contains("on boarding");
        
        // If question is about offboarding but title only has onboarding (without off), it's a mismatch
        if (questionHasOffboarding && !titleHasOffboarding && titleHasOnboarding) {
            return false; // Title is about onboarding, question is about offboarding
        }
        // If question is about onboarding but title only has offboarding (without on), it's a mismatch
        if (questionHasOnboarding && !titleHasOnboarding && titleHasOffboarding) {
            return false; // Title is about offboarding, question is about onboarding
        }
        
        // Check for exact phrase matches in title (e.g., "organizational charts" in question and title)
        String[] questionPhrases = lowerQuestion.split("\\s+");
        if (questionPhrases.length >= 2) {
            // Check for 2-word phrases
            for (int i = 0; i < questionPhrases.length - 1; i++) {
                String phrase = questionPhrases[i] + " " + questionPhrases[i + 1];
                if (title.contains(phrase)) {
                    return true;
                }
            }
        }
        
        // Check for individual keyword matches (require at least 2 matches for relevance)
        // But exclude common words like "process", "the", "what", "is", etc.
        Set<String> commonWords = Set.of("process", "the", "what", "is", "are", "how", "when", "where", "who", 
                                         "this", "that", "these", "those", "a", "an", "at", "in", "on", "to", "for");
        int matchCount = 0;
        for (String keyword : questionKeywords) {
            String lowerKeyword = keyword.toLowerCase();
            // Only count meaningful keywords (length > 3 and not common words)
            if (keyword.length() > 3 && !commonWords.contains(lowerKeyword)) {
                // Check for direct match
                if (title.contains(lowerKeyword)) {
                    matchCount++;
                } else {
                    // Check for synonym matches in title
                    // This helps match "restriction" queries with documents containing "forbidden" in title
                    List<String> synonyms = getSynonyms(keyword);
                    for (String synonym : synonyms) {
                        if (title.contains(synonym.toLowerCase())) {
                            matchCount++;
                            break; // Count each keyword only once
                        }
                    }
                }
            }
        }
        
        // Require at least 2 keyword matches or 1 long keyword match (>= 6 chars)
        for (String keyword : questionKeywords) {
            String lowerKeyword = keyword.toLowerCase();
            if (keyword.length() >= 6 && !commonWords.contains(lowerKeyword) && title.contains(lowerKeyword)) {
                return true;
            }
        }
        
        return matchCount >= 2;
    }

    /**
     * Create detailed document summary with more content for richer responses
     * Enhanced to extract more substantial content and avoid just headers
     * FIXED: Better handling of multilingual documents and less aggressive filtering
     * FIXED: Ensure content is never empty or too short
     */
    private String createDetailedDocumentSummary(Document doc, String question, String country) {
        String content = doc.getContent();
        
        // Validate input
        if (content == null || content.trim().isEmpty()) {
            logger.warn("⚠️ Empty content in document: {}", doc.getTitle());
            return ""; // Return empty string for empty content
        }
        
        // For very short content (likely just headers), use it all but ensure it's meaningful
        if (content.length() < 100) {
            logger.debug("⚠️ Very short content from {} ({} chars) - likely headers only", 
                doc.getTitle(), content.length());
            // Return trimmed content, ensuring it's not empty
            String trimmed = content.trim();
            return trimmed.isEmpty() ? content : trimmed;
        }
        
        // Increased limit to 5000 characters to include more context
        // This ensures the AI has enough information to extract correct details
        int maxContentLength = 5000;
        String textContent = content.trim(); // Ensure we start with trimmed content
        
        if (content.length() > maxContentLength) {
            // Extract most relevant parts based on query keywords
            List<String> queryWords = extractQueryKeywords(question);
            // Also include multilingual terms for better extraction
            List<String> multilingualTerms = extractKeyTerms(question, country);
            queryWords.addAll(multilingualTerms);
            
            logger.debug("🔍 Extracting content from {} ({} chars) with {} query terms and {} multilingual terms", 
                doc.getTitle(), content.length(), queryWords.size(), multilingualTerms.size());
            
            // Split by sentences - improved pattern for multiple languages
            // Handle sentence endings for English, Swedish, Norwegian, Danish
            String[] sentences = content.split("(?<=[.!?])\\s+|(?<=[.!?])\\n+");
            
            List<String> relevantSentences = new ArrayList<>();
            Set<String> addedSentences = new HashSet<>(); // Track to avoid duplicates
            
            // Step 1: Prioritize sentences with specific patterns based on question type
            if (question.toLowerCase().contains("car") || question.toLowerCase().contains("vehicle") ||
                question.toLowerCase().contains("bil") || question.toLowerCase().contains("fordon")) {
                // For car policy questions, look for specific patterns (including Swedish)
                List<String> carPolicySentences = Arrays.stream(sentences)
                    .filter(sentence -> containsCarPolicyTerms(sentence))
                    .filter(sentence -> sentence.trim().length() > 15) // Reduced threshold
                    .filter(sentence -> !addedSentences.contains(sentence.trim()))
                    .collect(Collectors.toList());
                relevantSentences.addAll(carPolicySentences);
                carPolicySentences.forEach(s -> addedSentences.add(s.trim()));
                logger.debug("🚗 Found {} car policy sentences in document: {}", 
                    carPolicySentences.size(), doc.getTitle());
            }
            
            if (question.toLowerCase().contains("dog") || question.toLowerCase().contains("pet") ||
                question.toLowerCase().contains("hund") || question.toLowerCase().contains("djur")) {
                // For dog policy questions, look for specific patterns (multilingual)
                List<String> dogPolicySentences = Arrays.stream(sentences)
                    .filter(sentence -> {
                        String lower = sentence.toLowerCase();
                        return lower.contains("dog") || lower.contains("pet") ||
                               lower.contains("animal") || lower.contains("hund") ||
                               lower.contains("djur") || lower.contains("owner") ||
                               lower.contains("responsible") || lower.contains("ansvarig");
                    })
                    .filter(sentence -> sentence.trim().length() > 15) // Reduced threshold
                    .filter(sentence -> !addedSentences.contains(sentence.trim()))
                    .collect(Collectors.toList());
                relevantSentences.addAll(dogPolicySentences);
                dogPolicySentences.forEach(s -> addedSentences.add(s.trim()));
                logger.debug("🐶 Found {} dog policy sentences in document: {}", 
                    dogPolicySentences.size(), doc.getTitle());
            }
            
            // Step 2: Add sentences with numbers, percentages, specific requirements (high priority)
            List<String> detailSentences = Arrays.stream(sentences)
                .filter(sentence -> containsSpecificDetails(sentence))
                .filter(sentence -> sentence.trim().length() > 10) // Reduced threshold
                .filter(sentence -> !addedSentences.contains(sentence.trim()))
                .collect(Collectors.toList());
            relevantSentences.addAll(detailSentences);
            detailSentences.forEach(s -> addedSentences.add(s.trim()));
            
            // Step 3: Add sentences with query keywords (including multilingual terms)
            // IMPORTANT: Use fuzzy matching for multilingual documents
            List<String> keywordSentences = Arrays.stream(sentences)
                .filter(sentence -> {
                    String lowerSentence = sentence.toLowerCase();
                    // Check for any keyword match (exact or partial)
                    for (String keyword : queryWords) {
                        if (lowerSentence.contains(keyword.toLowerCase())) {
                            return true;
                        }
                    }
                    // Also check multilingual terms
                    for (String term : multilingualTerms) {
                        if (lowerSentence.contains(term.toLowerCase())) {
                            return true;
                        }
                    }
                    return false;
                })
                .filter(sentence -> sentence.trim().length() > 10) // Reduced threshold
                .filter(sentence -> !addedSentences.contains(sentence.trim()))
                .limit(30) // Increased limit for more content
                .collect(Collectors.toList());
            relevantSentences.addAll(keywordSentences);
            keywordSentences.forEach(s -> addedSentences.add(s.trim()));
            
            // Step 4: If we still don't have enough content, be less selective
            // This is critical for multilingual documents where keyword matching might fail
            if (relevantSentences.size() < 10) {
                logger.debug("⚠️ Only found {} relevant sentences, adding more context from document", 
                    relevantSentences.size());
                
                // Add sentences around keyword matches (context window)
                List<String> contextSentences = new ArrayList<>();
                for (int i = 0; i < sentences.length; i++) {
                    String sentence = sentences[i];
                    // Check if nearby sentences have keywords
                    boolean hasNearbyKeyword = false;
                    for (int j = Math.max(0, i - 2); j <= Math.min(sentences.length - 1, i + 2); j++) {
                        String nearbySentence = sentences[j].toLowerCase();
                        for (String keyword : queryWords) {
                            if (nearbySentence.contains(keyword.toLowerCase())) {
                                hasNearbyKeyword = true;
                                break;
                            }
                        }
                        if (hasNearbyKeyword) break;
                    }
                    
                    if (hasNearbyKeyword && sentence.trim().length() > 20 && 
                        !addedSentences.contains(sentence.trim())) {
                        contextSentences.add(sentence);
                        addedSentences.add(sentence.trim());
                    }
                }
                relevantSentences.addAll(contextSentences);
                logger.debug("📝 Added {} context sentences around keyword matches", contextSentences.size());
            }
            
            // Step 5: Final fallback - if still not enough, include substantial sentences
            // This ensures we always have meaningful content, even if keyword matching fails
            if (relevantSentences.size() < 15) {
                List<String> additionalSentences = Arrays.stream(sentences)
                    .filter(sentence -> sentence.trim().length() > 25) // Substantial sentences
                    .filter(sentence -> !addedSentences.contains(sentence.trim()))
                    .limit(20) // Increased limit
                    .collect(Collectors.toList());
                relevantSentences.addAll(additionalSentences);
                additionalSentences.forEach(s -> addedSentences.add(s.trim()));
                logger.debug("📝 Added {} additional substantial sentences from {}", 
                    additionalSentences.size(), doc.getTitle());
            }
            
            // Step 6: Build final content
            if (!relevantSentences.isEmpty()) {
                textContent = String.join(". ", relevantSentences);
                if (!textContent.endsWith(".") && !textContent.endsWith("!") && !textContent.endsWith("?")) {
                    textContent += ".";
                }
                
                // If we still have room, add more content up to maxContentLength
                if (textContent.length() < maxContentLength && relevantSentences.size() < sentences.length) {
                    // Add more sentences to fill up to maxContentLength
                    List<String> fillerSentences = Arrays.stream(sentences)
                        .filter(sentence -> !addedSentences.contains(sentence.trim()))
                        .filter(sentence -> sentence.trim().length() > 20)
                        .limit(15)
                        .collect(Collectors.toList());
                    
                    if (!fillerSentences.isEmpty()) {
                        String additionalContent = String.join(". ", fillerSentences);
                        if (textContent.length() + additionalContent.length() <= maxContentLength) {
                            textContent += ". " + additionalContent;
                        }
                    }
                }
                
                logger.debug("📝 Extracted {} relevant sentences from {} (total: {} chars)", 
                    relevantSentences.size(), doc.getTitle(), textContent.length());
            } else {
                // Fallback: Use first part + middle part + last part to get better coverage
                int third = content.length() / 3;
                textContent = content.substring(0, Math.min(third, maxContentLength / 3));
                if (content.length() > third * 2) {
                    textContent += "... " + content.substring(third, Math.min(third * 2, third + maxContentLength / 3));
                }
                if (content.length() > third * 2) {
                    textContent += "... " + content.substring(Math.max(third * 2, content.length() - maxContentLength / 3));
                }
                if (textContent.length() > maxContentLength) {
                    textContent = textContent.substring(0, maxContentLength) + "...";
                }
                logger.debug("⚠️ No relevant sentences found, using distributed sample from {} ({} chars)", 
                    doc.getTitle(), textContent.length());
            }
        } else {
            // For shorter content (100-5000 chars), use it all
            // But ensure it's properly trimmed and not empty
            textContent = content.trim();
            if (textContent.isEmpty()) {
                logger.warn("⚠️ Content trimmed to empty for {}, using original", doc.getTitle());
                textContent = content;
            }
            // Removed verbose content length logging
        }
        
        // Final validation: ensure we have meaningful content
        if (textContent == null || textContent.trim().isEmpty()) {
            logger.error("❌ CRITICAL: Extracted content is null or empty for {} (original: {} chars)", 
                doc.getTitle(), content != null ? content.length() : 0);
            // Fallback: return at least first part of original content
            if (content != null && !content.trim().isEmpty()) {
                textContent = content.trim().substring(0, Math.min(500, content.trim().length()));
                if (content.trim().length() > 500) {
                    textContent += "...";
                }
            } else {
                textContent = ""; // Last resort
            }
        } else {
            // Ensure textContent is trimmed
            textContent = textContent.trim();
            
            // If extracted content is suspiciously short compared to original, log warning
            if (textContent.length() < 50 && content.length() > 200) {
                logger.warn("⚠️ Extracted content from {} is very short ({} chars) compared to original ({} chars)", 
                    doc.getTitle(), textContent.length(), content.length());
            }
        }
        
        // Final check: never return null
        return textContent != null ? textContent : "";
    }

    /**
     * Extract relevant links from document content based on query context
     */
    private List<String> extractRelevantLinks(String content, String question) {
        Set<String> uniqueLinks = new LinkedHashSet<>();

        // Step 1: Extract all potential URLs with improved patterns
        extractUrlsFromContent(content, uniqueLinks);

        // Step 2: Clean and validate all extracted links
        Set<String> validatedLinks = uniqueLinks.stream()
                .map(this::cleanAndNormalizeUrl)
                .filter(Objects::nonNull)
                .filter(this::isValidUrl)
                .filter(this::isUsefulLink)
                .filter(this::isAccessibleUrl)
                .collect(Collectors.toCollection(LinkedHashSet::new));


        // Step 3: Filter by relevance and prioritize
        List<String> relevantLinks = validatedLinks.stream()
                .filter(link -> isLinkRelevantToQuery(link, question))
                .sorted(this::compareLinkQuality)
                .limit(3)
                .collect(Collectors.toList());
        return relevantLinks;
    }

    /**
     * Simple URL extraction without relevance filtering - used for extracting URLs from already-relevant document summaries
     */
    private void extractUrlsFromContentSimple(String content, Set<String> uniqueLinks) {
        if (content == null || content.trim().isEmpty()) {
            return;
        }
        
        // Pattern 1: Links marked with 🔗 emoji (most reliable)
        Pattern emojiLinkPattern = Pattern.compile("🔗\\s*(https?://[^\\s\\)\\]\\}\"'<>]+)", Pattern.MULTILINE);
        Matcher emojiMatcher = emojiLinkPattern.matcher(content);
        while (emojiMatcher.find()) {
            String url = emojiMatcher.group(1).trim();
            String cleaned = cleanAndNormalizeUrl(url);
            if (cleaned != null && isValidUrl(cleaned) && isUsefulLink(cleaned)) {
                uniqueLinks.add(cleaned);
            }
        }

        // Pattern 2: Complete URLs in text (including query parameters for Office Forms)
        // This pattern captures URLs with query parameters (e.g., Office Forms URLs with ?id=...)
        Pattern urlPattern = Pattern.compile("(https?://[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(?:/[^\\s\\)\\]\\}\"'<>]*)?(?:[?&][^\\s\\)\\]\\}\"'<>]*)?)", Pattern.MULTILINE);
        Matcher urlMatcher = urlPattern.matcher(content);
        while (urlMatcher.find()) {
            String url = urlMatcher.group(1).trim();
            String cleaned = cleanAndNormalizeUrl(url);
            if (cleaned != null && isValidUrl(cleaned) && isUsefulLink(cleaned)) {
                // Only add if not already captured
                if (!uniqueLinks.stream().anyMatch(existing -> existing.contains(cleaned) || cleaned.contains(existing))) {
                    uniqueLinks.add(cleaned);
                }
            }
        }
        
        // Pattern 3: Reconstruct split URLs (Office forms specifically)
        reconstructSplitUrls(content, uniqueLinks);
    }
    
    /**
     * Extract URLs from content using multiple patterns
     */
    private void extractUrlsFromContent(String content, Set<String> uniqueLinks) {
        // Pattern 1: Links marked with 🔗 emoji (most reliable)
        Pattern emojiLinkPattern = Pattern.compile("🔗\\s*(https?://[^\\s\\)\\]\\}\"'<>]+)", Pattern.MULTILINE);
        Matcher emojiMatcher = emojiLinkPattern.matcher(content);
        while (emojiMatcher.find()) {
            uniqueLinks.add(emojiMatcher.group(1).trim());
        }

        // Pattern 2: Complete URLs in text (more conservative)
        Pattern urlPattern = Pattern.compile("(https?://[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(?:/[^\\s\\)\\]\\}\"'<>]*)?)", Pattern.MULTILINE);
        Matcher urlMatcher = urlPattern.matcher(content);
        while (urlMatcher.find()) {
            String url = urlMatcher.group(1).trim();
            // Only add if not already captured by emoji pattern
            if (!uniqueLinks.stream().anyMatch(existing -> existing.contains(url) || url.contains(existing))) {
                uniqueLinks.add(url);
            }
        }

        // Pattern 3: Reconstruct split URLs (Office forms specifically)
        reconstructSplitUrls(content, uniqueLinks);
    }

    /**
     * Attempt to reconstruct URLs that may be split across lines
     */
    private void reconstructSplitUrls(String content, Set<String> uniqueLinks) {
        // Look for Office forms URLs that might be split
        Pattern splitPattern = Pattern.compile("🔗\\s*(https://forms\\.office\\.com/[^\\s]*)", Pattern.MULTILINE);
        Matcher splitMatcher = splitPattern.matcher(content);

        while (splitMatcher.find()) {
            String baseUrl = splitMatcher.group(1).trim();

            // Look for continuation on the next lines
            int endPos = splitMatcher.end();
            String remainingContent = content.substring(endPos);
            String[] lines = remainingContent.split("\n", 3); // Check next 2 lines

            StringBuilder reconstructedUrl = new StringBuilder(baseUrl);
            for (String line : lines) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("🔗") || line.length() > 100) {
                    break; // Stop if we hit another link or empty line or very long line
                }

                // Check if this looks like a URL continuation
                if (line.matches("[a-zA-Z0-9%&=_.-]+")) {
                    reconstructedUrl.append(line);
                } else {
                    break;
                }
            }

            uniqueLinks.add(reconstructedUrl.toString());
        }
    }

    /**
     * Clean and normalize URL
     */
    private String cleanAndNormalizeUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }

        // Remove common trailing characters that shouldn't be part of URL
        url = url.replaceAll("[.,;!?)\"'\\]\\}]+$", "");

        // Remove whitespace and control characters
        url = url.replaceAll("\\s+", "");

        // Ensure URL has proper protocol
        if (url.startsWith("www.")) {
            url = "https://" + url;
        }

        // Basic URL structure validation
        if (!url.matches("https?://[^\\s]+\\.[^\\s]+")) {
            return null;
        }

        return url;
    }

    /**
     * Validate URL structure and format
     */
    private boolean isValidUrl(String url) {
        if (url == null || url.length() < 10) {
            return false;
        }

        // Must start with http or https
        if (!url.matches("^https?://.*")) {
            return false;
        }

        // Must have a domain with TLD
        if (!url.matches(".*\\.[a-zA-Z]{2,}.*")) {
            return false;
        }

        // Should not contain obvious malformed patterns
        if (url.contains("..") || url.contains("//") && !url.startsWith("http")) {
            return false;
        }

        // Should not end with incomplete parameters
        if (url.endsWith("=") || url.endsWith("&")) {
            return false;
        }

        return true;
    }

    /**
     * Compare link quality for sorting
     */
    private int compareLinkQuality(String link1, String link2) {
        // Prioritize complete links over partial ones
        int completenessScore1 = calculateCompletenessScore(link1);
        int completenessScore2 = calculateCompletenessScore(link2);

        int completenessCompare = Integer.compare(completenessScore2, completenessScore1);
        if (completenessCompare != 0) {
            return completenessCompare;
        }

        // Then prioritize by length (more complete URLs)
        return Integer.compare(link2.length(), link1.length());
    }

    /**
     * Calculate a completeness score for a URL
     */
    private int calculateCompletenessScore(String url) {
        int score = 0;

        // Base score for valid URL
        score += 1;

        // Bonus for having parameters
        if (url.contains("?")) score += 2;
        if (url.contains("&")) score += 1;

        // Bonus for known good domains
        String lowerUrl = url.toLowerCase();
        if (lowerUrl.contains("sharepoint.com")) score += 3;
        if (lowerUrl.contains("forms.office.com")) score += 3;
        if (matchesCompanyDomainHint(lowerUrl)) score += 2;

        // Penalty for very long URLs (might be corrupted)
        if (url.length() > 500) score -= 2;

        return score;
    }

    /**
     * Check if a link is useful for users (filter out technical/system links)
     */
    private boolean isUsefulLink(String link) {
        if (link == null || link.trim().isEmpty()) {
            return false;
        }

        String lowerLink = link.toLowerCase();

        // Exclude technical/system links and common problematic patterns
        if (lowerLink.contains("javascript:") ||
                lowerLink.contains("w3.org") ||
                lowerLink.contains("xhtml") ||
                lowerLink.contains("xmlns") ||
                lowerLink.contains("schema.org") ||
                lowerLink.endsWith(".css") ||
                lowerLink.endsWith(".js") ||
                lowerLink.endsWith(".xml") ||
                lowerLink.contains("localhost") ||
                lowerLink.contains("127.0.0.1") ||
                lowerLink.contains("example.com") ||
                lowerLink.contains("test.com") ||
                lowerLink.length() < 15) { // Too short to be useful
            return false;
        }

        // Exclude obviously broken or incomplete URLs
        if (lowerLink.contains("...") ||
                lowerLink.contains("http://http://") ||
                lowerLink.contains("https://https://") ||
                lowerLink.matches(".*\\s.*")) { // Contains whitespace (shouldn't happen after cleaning but double-check)
            return false;
        }

        // Include useful business links - be more specific about domains
        return matchesCompanyDomainHint(lowerLink) ||
                lowerLink.contains("sharepoint.com") ||
                lowerLink.contains("whistleblower") ||
                lowerLink.contains("aig.com") ||
                lowerLink.contains("aig.no") ||
                lowerLink.contains("storebrand.no") ||
                lowerLink.contains("zalaris.com") ||
                lowerLink.contains("workleap.com") ||
                lowerLink.contains("samsung.com") ||
                lowerLink.contains("forms.office.com") ||
                lowerLink.contains("synoptik.se") ||
                lowerLink.contains("lovdata.no") || // Norwegian legal database
                // Allow other legitimate business domains that might be relevant
                (lowerLink.matches(".*\\.(com|org|no|se|dk|fi|gov)/.*") &&
                        !lowerLink.contains("spam") &&
                        !lowerLink.contains("ads") &&
                        !lowerLink.contains("tracking"));
    }

    /**
     * Check if a link is relevant to the user's query
     */
    private boolean isLinkRelevantToQuery(String link, String question) {
        String lowerLink = link.toLowerCase();
        String lowerQuestion = question.toLowerCase();

        // Extract key terms from the question
        Set<String> questionKeywords = extractRelevantKeywords(lowerQuestion);

        // High-priority specific matches (most reliable)
        if (matchesSpecificCriteria(lowerQuestion, lowerLink)) {
            return true;
        }

        // Check for keyword overlap between question and URL
        if (hasKeywordOverlap(questionKeywords, lowerLink)) {
            return true;
        }

        // Check for contextual relevance (stricter than before)
        if (hasContextualRelevance(lowerQuestion, lowerLink)) {
            return true;
        }

        // Only include high-value links if strict relevance is disabled OR they have minimal relevance
        if (!strictLinkRelevance && isHighValueLink(lowerLink)) {
            return true;
        } else if (isHighValueLink(lowerLink) && hasMinimalRelevance(lowerQuestion, lowerLink)) {
            return true;
        }
        return false;
    }

    /**
     * Extract relevant keywords from the question
     */
    private Set<String> extractRelevantKeywords(String question) {
        Set<String> keywords = new HashSet<>();

        // Split on common delimiters and filter meaningful words
        String[] words = question.toLowerCase()
                .replaceAll("[^a-zA-Z0-9\\s]", " ")
                .split("\\s+");

        for (String word : words) {
            if (word.length() > 2 && !isStopWord(word)) {
                keywords.add(word);
            }
        }

        return keywords;
    }

    /**
     * Check for specific high-confidence matches
     */
    private boolean matchesSpecificCriteria(String question, String link) {
        // Travel-related (more specific matching)
        if ((question.contains("travel") || question.contains("trip") || question.contains("business trip"))
                && (link.contains("travel") || link.contains("aig"))) {
            return true;
        }

        // Reporting/whistleblower (exact match required)
        if ((question.contains("report") || question.contains("concern") || question.contains("complaint") || question.contains("whistleblow"))
                && link.contains("whistleblower")) {
            return true;
        }

        // Benefits and compensation (more precise) - exclude directory/contact pages
        if ((question.contains("benefit") || question.contains("compensation") || question.contains("salary") || question.contains("pay"))
                && (link.contains("benefit") || link.contains("zalaris") || link.contains("compensation") || link.contains("salary"))
                && !link.contains("who") && !link.contains("contact") && !link.contains("directory")) {
            return true;
        }

        // Insurance (specific providers only)
        if ((question.contains("insurance") || question.contains("health") || question.contains("medical"))
                && (link.contains("aig") || link.contains("storebrand") || link.contains("insurance"))) {
            return true;
        }

        // Feedback and surveys (exact service match)
        if ((question.contains("feedback") || question.contains("survey") || question.contains("pulse"))
                && link.contains("workleap")) {
            return true;
        }

        // TV/Media subscriptions (more restrictive)
        if ((question.contains("tv") || question.contains("subscription") || question.contains("media") || question.contains("discount"))
                && (link.contains("forms.office.com") && (link.contains("tv") || link.contains("subscription"))) ||
                (link.contains("samsung") && question.contains("discount"))) {
            return true;
        }

        // Glasses/Vision (exact provider match)
        if ((question.contains("glasses") || question.contains("vision") || question.contains("optical") || question.contains("eye"))
                && link.contains("synoptik")) {
            return true;
        }

        // Legal/Policy (Norwegian legal database)
        if ((question.contains("legal") || question.contains("law") || question.contains("regulation") ||
                question.contains("working environment") || question.contains("arbeidsrett"))
                && link.contains("lovdata")) {
            return true;
        }

        // People & Culture SharePoint (only for contact questions)
        if (isContactQuestion(question) &&
                link.contains("sharepoint") && (link.contains("people") || link.contains("culture"))) {
            return true;
        }

        return false;
    }

    /**
     * Check for keyword overlap between question and URL
     */
    private boolean hasKeywordOverlap(Set<String> questionKeywords, String link) {
        // Extract meaningful terms from the URL
        String urlText = link.replaceAll("https?://", "")
                .replaceAll("[^a-zA-Z0-9]", " ")
                .toLowerCase();

        Set<String> urlKeywords = new HashSet<>();
        for (String word : urlText.split("\\s+")) {
            if (word.length() > 2 && !isStopWord(word)) {
                urlKeywords.add(word);
            }
        }

        // Check for overlap
        for (String questionKeyword : questionKeywords) {
            for (String urlKeyword : urlKeywords) {
                // Exact match or one contains the other (for variations like "travel" vs "traveling")
                if (questionKeyword.equals(urlKeyword) ||
                        questionKeyword.contains(urlKeyword) ||
                        urlKeyword.contains(questionKeyword)) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Check for contextual relevance between question and link
     */
    private boolean hasContextualRelevance(String question, String link) {
        // More sophisticated contextual matching

        // Exclude directory/contact pages for content questions
        if (isContentQuestion(question) && isDirectoryPage(link)) {
            return false;
        }

        // HR/People topics
        if (isHRRelatedQuestion(question) && isHRRelatedLink(link)) {
            return true;
        }

        // IT/Technology topics
        if (isTechRelatedQuestion(question) && isTechRelatedLink(link)) {
            return true;
        }

        // Legal/Compliance topics
        if (isLegalRelatedQuestion(question) && isLegalRelatedLink(link)) {
            return true;
        }

        return false;
    }

    /**
     * Check if question is asking for content/information (not contacts)
     */
    private boolean isContentQuestion(String question) {
        String lowerQuestion = question.toLowerCase();
        String[] patterns = contentQuestionPatterns.split(",");

        for (String pattern : patterns) {
            if (lowerQuestion.contains(pattern.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Check if link is a directory/contact page
     */
    private boolean isDirectoryPage(String link) {
        String lowerLink = link.toLowerCase();
        String[] patterns = directoryPagePatterns.split(",");

        for (String pattern : patterns) {
            if (lowerLink.contains(pattern.trim())) {
                return true;
            }
        }

        // Special case: People & Culture who pages
        return lowerLink.contains("people") && lowerLink.contains("culture") && lowerLink.contains("who");
    }

    /**
     * Check if question is asking for contact information
     */
    private boolean isContactQuestion(String question) {
        String lowerQuestion = question.toLowerCase();
        String[] patterns = contactQuestionPatterns.split(",");

        for (String pattern : patterns) {
            if (lowerQuestion.contains(pattern.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Check if high-value link has minimal relevance to question
     */
    private boolean hasMinimalRelevance(String question, String link) {
        // For high-value links, require at least some topical connection

        // SharePoint People & Culture links should only show for contact questions
        if (link.contains("sharepoint") && link.contains("people") && isContactQuestion(question)) {
            return true;
        }

        // Office forms should only show for form-related questions
        if (link.contains("forms.office.com") &&
                (question.contains("form") || question.contains("apply") || question.contains("request") ||
                        question.contains("subscription") || question.contains("benefit"))) {
            return true;
        }

        // Optional company intranet / public site hints (see rag.company-domain-hints)
        String lowerL = link.toLowerCase();
        if (matchesCompanyDomainHint(lowerL)
                && (isHRRelatedQuestion(question) || question.contains("company"))) {
            return true;
        }

        return false;
    }

    /**
     * Check if question is HR-related
     */
    private boolean isHRRelatedQuestion(String question) {
        return question.contains("benefit") || question.contains("salary") || question.contains("leave") ||
                question.contains("policy") || question.contains("employee") || question.contains("work") ||
                question.contains("compensation") || question.contains("insurance") || question.contains("pension") ||
                question.contains("vacation") || question.contains("sick") || question.contains("manager") ||
                question.contains("culture") || question.contains("people") || question.contains("hr");
    }

    /**
     * Check if link is HR-related
     */
    private boolean isHRRelatedLink(String link) {
        return link.contains("people") || link.contains("culture") || link.contains("hr") ||
                link.contains("benefit") || link.contains("compensation") || link.contains("zalaris") ||
                link.contains("workleap") || link.contains("employee");
    }

    /**
     * Check if question is technology-related
     */
    private boolean isTechRelatedQuestion(String question) {
        return question.contains("computer") || question.contains("laptop") || question.contains("software") ||
                question.contains("system") || question.contains("password") || question.contains("access") ||
                question.contains("login") || question.contains("technical") || question.contains("it");
    }

    /**
     * Check if link is technology-related
     */
    private boolean isTechRelatedLink(String link) {
        return link.contains("tech") || link.contains("system") || link.contains("software") ||
                link.contains("computer") || link.contains("login") || link.contains("access");
    }

    /**
     * Check if question is legal/compliance-related
     */
    private boolean isLegalRelatedQuestion(String question) {
        return question.contains("legal") || question.contains("law") || question.contains("regulation") ||
                question.contains("compliance") || question.contains("policy") || question.contains("rule") ||
                question.contains("whistleblow") || question.contains("report") || question.contains("concern");
    }

    /**
     * Check if link is legal/compliance-related
     */
    private boolean isLegalRelatedLink(String link) {
        return link.contains("legal") || link.contains("law") || link.contains("lovdata") ||
                link.contains("regulation") || link.contains("compliance") || link.contains("whistleblower");
    }

    /**
     * Check if this is a high-value link that's generally useful
     */
    private boolean isHighValueLink(String link) {
        // SharePoint links are usually high-value internal resources
        if (link.contains("sharepoint.com")) {
            return true;
        }

        if (matchesCompanyDomainHint(link.toLowerCase())) {
            return true;
        }

        // Office forms are usually important for employees
        if (link.contains("forms.office.com")) {
            return true;
        }

        return false;
    }

    /**
     * Check if URL is accessible (optional connectivity test)
     */
    private boolean isAccessibleUrl(String url) {
        // Skip connectivity test if disabled
        if (!linkValidationEnabled) {
            return true;
        }

        try {
            // Use Java's built-in HTTP client for connectivity test
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofMillis(linkValidationTimeoutMs))
                    .build();

            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(url))
                    .method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody()) // HEAD request to minimize data transfer
                    .timeout(java.time.Duration.ofMillis(linkValidationTimeoutMs))
                    .build();

            java.net.http.HttpResponse<Void> response = client.send(request,
                    java.net.http.HttpResponse.BodyHandlers.discarding());

            int statusCode = response.statusCode();
            boolean isAccessible = statusCode >= 200 && statusCode < 400;


            return isAccessible;

        } catch (java.net.http.HttpTimeoutException e) {
            return false;
        } catch (java.io.IOException | InterruptedException e) {
            return false;
        } catch (IllegalArgumentException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Enhance query for better embedding generation with semantic expansion
     * Enhanced to include multilingual terms for better cross-language vector matching
     * FIXED: Preserves compound terms like "offboarding" and "onboarding" to prevent confusion
     */
    private String enhanceQueryForEmbedding(String question, String country) {
        String lowerQuestion = question.toLowerCase();
        StringBuilder enhancedQuery = new StringBuilder();

        // CRITICAL FIX: Preserve compound terms for offboarding/onboarding
        // This ensures vector search distinguishes between "offboarding" and "onboarding"
        // By emphasizing the correct term multiple times, we bias the embedding toward the right concept
        if (lowerQuestion.contains("off-boarding") || lowerQuestion.contains("offboarding") || 
            lowerQuestion.contains("off boarding")) {
            enhancedQuery.append("offboarding offboarding off-boarding off-boarding ");
            enhancedQuery.append("employee departure exit process termination leaving ");
        }
        
        if (lowerQuestion.contains("on-boarding") || lowerQuestion.contains("onboarding") || 
            lowerQuestion.contains("on boarding")) {
            enhancedQuery.append("onboarding onboarding on-boarding on-boarding ");
            enhancedQuery.append("new employee welcome process hiring start ");
        }

        if (lowerQuestion.contains("benefit") || lowerQuestion.contains("perk") ||
                lowerQuestion.contains("allowance") || lowerQuestion.contains("subsidy")) {
            enhancedQuery.append("employee benefits perks allowances subsidies ");
        }

        if (lowerQuestion.contains("insurance") || lowerQuestion.contains("health") ||
                lowerQuestion.contains("medical") || lowerQuestion.contains("coverage")) {
            enhancedQuery.append("health insurance medical coverage healthcare ");
        }

        if (lowerQuestion.contains("leave") || lowerQuestion.contains("vacation") ||
                lowerQuestion.contains("holiday") || lowerQuestion.contains("time off")) {
            enhancedQuery.append("leave vacation holiday time off absence ");
        }

        if (lowerQuestion.contains("salary") || lowerQuestion.contains("pay") ||
                lowerQuestion.contains("compensation") || lowerQuestion.contains("wage")) {
            enhancedQuery.append("salary pay compensation wage remuneration ");
        }

        // Enhance team/organization queries to include organization chart terms
        if (lowerQuestion.contains("team") || lowerQuestion.contains("department") ||
                lowerQuestion.contains("organization") || lowerQuestion.contains("organisation") ||
                lowerQuestion.contains("org chart") || lowerQuestion.contains("organizational") ||
                lowerQuestion.contains("organisational") || lowerQuestion.contains("structure") ||
                lowerQuestion.contains("engineering") || lowerQuestion.contains("division") ||
                lowerQuestion.contains("unit")) {
            enhancedQuery.append("organization chart org chart team structure department structure ");
            enhancedQuery.append("organizational structure team information department information ");
            enhancedQuery.append("company structure organization structure ");
        }

        // Enhance restriction/forbidden queries with synonyms for better semantic matching
        // This helps match "smoking restriction" with documents containing "smoking forbidden"
        if (lowerQuestion.contains("restriction") || lowerQuestion.contains("restrict") || 
            lowerQuestion.contains("restricted")) {
            enhancedQuery.append("forbidden prohibited banned not allowed not permitted disallowed barred ");
        }
        if (lowerQuestion.contains("forbidden") || lowerQuestion.contains("forbid")) {
            enhancedQuery.append("restriction prohibited banned not allowed not permitted disallowed barred ");
        }
        if (lowerQuestion.contains("prohibited") || lowerQuestion.contains("prohibit")) {
            enhancedQuery.append("forbidden restriction banned not allowed not permitted disallowed barred ");
        }
        if (lowerQuestion.contains("banned") || lowerQuestion.contains("ban")) {
            enhancedQuery.append("forbidden prohibited restriction not allowed not permitted disallowed barred ");
        }

        // Extract key terms and expand with synonyms for better semantic matching
        // This works for both English and non-English queries
        try {
            List<String> keyTerms = extractKeyTerms(question, country);
            if (!keyTerms.isEmpty()) {
                // Add all terms (including synonyms and translated ones) to enhance matching
                // The extractKeyTerms method now expands with synonyms automatically
                for (String term : keyTerms) {
                    if (!term.isEmpty() && term.length() > 2) {
                        enhancedQuery.append(term).append(" ");
                    }
                }
                
                String targetLanguage = chatGPTService.getLanguageFromCountry(country);
                if (!"English".equalsIgnoreCase(targetLanguage)) {
                    logger.debug("🌍 Enhanced embedding query for {} ({}): {} terms including synonyms", 
                        country, targetLanguage, keyTerms.size());
                } else {
                    logger.debug("🔤 Enhanced embedding query with {} terms including synonyms", keyTerms.size());
                }
            }
        } catch (Exception e) {
            logger.debug("⚠️ Could not add enhanced terms to embedding query: {}", e.getMessage());
        }

        // Add the original question
        enhancedQuery.append(question);

        // Add general HR context
        enhancedQuery.append(" HR policy employee benefits workplace policies company procedures");

        return enhancedQuery.toString();
    }

    /**
     * Enhance query with conversation context for better document retrieval
     */
    private String enhanceQueryWithHistory(String question, List<String> conversationHistory) {
        if (conversationHistory == null || conversationHistory.isEmpty()) {
            return question;
        }

        // Look for context clues in recent conversation
        StringBuilder enhancedQuery = new StringBuilder(question);

        // Get the last few messages for context
        int historySize = conversationHistory.size();
        if (historySize >= 2) {
            // Get the last assistant response to understand what was discussed
            String lastResponse = conversationHistory.get(historySize - 1);

            // Extract key topics from the last response to add context
            if (lastResponse.toLowerCase().contains("benefit") &&
                    (question.toLowerCase().contains("first") || question.toLowerCase().contains("one"))) {
                enhancedQuery.append(" salary annual leave benefits compensation");
            }

            if (lastResponse.toLowerCase().contains("policy") &&
                    question.toLowerCase().contains("that")) {
                enhancedQuery.append(" policy procedure guidelines");
            }

            if (lastResponse.toLowerCase().contains("contact") &&
                    question.toLowerCase().contains("them")) {
                enhancedQuery.append(" contact information HR support");
            }

            // Enhanced context for follow-up questions about compassionate leave
            if (lastResponse.toLowerCase().contains("compassionate leave") ||
                    lastResponse.toLowerCase().contains("leave")) {
                // Only add context for very specific "all reasons" or "other reasons" questions
                if ((question.toLowerCase().contains("other") && question.toLowerCase().contains("reason")) ||
                        (question.toLowerCase().contains("all") && question.toLowerCase().contains("reason")) ||
                        question.toLowerCase().contains("mention all")) {
                    enhancedQuery.append(" compassionate leave reasons complete list employment terms");
                }
            }
        }

        // Add specific context for moving/relocation questions
        String[] movingPatternsArray = movingPatterns.split(",");
        if (Arrays.stream(movingPatternsArray)
                .anyMatch(pattern -> question.toLowerCase().contains(pattern.trim()))) {
            enhancedQuery.append(" ").append(employmentKeywords);
        }

        // Add context for leave-related questions
        String[] leavePatternsArray = leavePatterns.split(",");
        if (Arrays.stream(leavePatternsArray)
                .anyMatch(pattern -> question.toLowerCase().contains(pattern.trim()))) {
            enhancedQuery.append(" leave absence compassionate employment terms");
        }

        // Specific handling for kindergarten/child minder questions
        if (question.toLowerCase().contains("kindergarten") ||
                question.toLowerCase().contains("child minder") ||
                question.toLowerCase().contains("adjustment")) {
            enhancedQuery.append(" kindergarten child minder adjustment compassionate leave days");
        }

        // Special handling for "all reasons" or "other reasons" questions
        if (question.toLowerCase().contains("all") &&
                (question.toLowerCase().contains("reason") || question.toLowerCase().contains("other"))) {
            enhancedQuery.append(" complete list all reasons comprehensive employment terms");
        }

        return enhancedQuery.toString();
    }

    /**
     * Extract meaningful keywords from query
     */
    private List<String> extractQueryKeywords(String question) {
        List<String> keywords = Arrays.stream(question.toLowerCase().split("\\s+"))
                .filter(word -> word.length() > 3)
                .filter(word -> !isStopWord(word))
                .collect(Collectors.toList());
        
        // Expand with synonyms to improve matching
        // This ensures "restriction" queries can match documents with "forbidden" in titles
        return expandWithSynonyms(keywords);
    }

    /**
     * Extract key phrases (bigrams/trigrams) from the question for phrase-level matching
     */
    private List<String> extractKeyPhrases(String question) {
        if (question == null || question.isEmpty()) {
            return Collections.emptyList();
        }

        String sanitized = question.toLowerCase().replaceAll("[^a-z0-9åäöæø\n\r\\s]", " ");
        String[] tokens = sanitized.split("\\s+");
        if (tokens.length < 2) {
            return Collections.emptyList();
        }

        List<String> phrases = new ArrayList<>();
        for (int i = 0; i < tokens.length; i++) {
            String first = tokens[i];
            if (first == null || first.isEmpty()) {
                continue;
            }

            for (int length = 2; length <= 4 && i + length <= tokens.length; length++) {
                String[] slice = Arrays.copyOfRange(tokens, i, i + length);
                if (!containsSignificantWord(slice)) {
                    continue;
                }

                String phrase = String.join(" ", slice).trim();
                if (phrase.length() >= 8) {
                    phrases.add(phrase);
                }
            }
        }

        // Preserve order but remove duplicates, limit to top 10 phrases for efficiency
        return phrases.stream()
                .distinct()
                .limit(10)
                .collect(Collectors.toList());
    }

    private boolean containsSignificantWord(String[] words) {
        for (String word : words) {
            if (word != null && word.length() > 3 && !isStopWord(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Check if sentence contains query keywords
     */
    private boolean containsQueryKeywords(String sentence, List<String> keywords) {
        String lowerSentence = sentence.toLowerCase();
        return keywords.stream().anyMatch(lowerSentence::contains);
    }

    /**
     * Check if sentence contains car policy specific terms
     */
    private boolean containsCarPolicyTerms(String sentence) {
        String lowerSentence = sentence.toLowerCase();
        return lowerSentence.contains("bil") || lowerSentence.contains("car") ||
               lowerSentence.contains("vehicle") || lowerSentence.contains("fordon") ||
               lowerSentence.contains("skatt") || lowerSentence.contains("tax") ||
               lowerSentence.contains("förmån") || lowerSentence.contains("benefit") ||
               lowerSentence.contains("körjournal") || lowerSentence.contains("driving log") ||
               lowerSentence.contains("mil") || lowerSentence.contains("km") ||
               lowerSentence.contains("försäkring") || lowerSentence.contains("insurance");
    }
    
    /**
     * Check if sentence contains specific details (numbers, percentages, requirements)
     */
    private boolean containsSpecificDetails(String sentence) {
        String lowerSentence = sentence.toLowerCase();
        
        // Look for numbers, percentages, specific amounts
        return lowerSentence.matches(".*\\b\\d+\\s*(kr|%|percent|days?|weeks?|months?|years?|km|mil)\\b.*") ||
               lowerSentence.matches(".*\\b(\\d+,\\d+|\\d+\\.\\d+)\\b.*") || // Decimal numbers
               lowerSentence.contains("definition") || lowerSentence.contains("requirement") ||
               lowerSentence.contains("rule") || lowerSentence.contains("procedure") ||
               lowerSentence.contains("contact") || lowerSentence.contains("responsible") ||
               lowerSentence.contains("must") || lowerSentence.contains("should") ||
               lowerSentence.contains("ska") || lowerSentence.contains("måste");
    }

    private double calculatePhraseMatchBoost(String text, List<String> phrases, double perMatch, double maxBoost) {
        if (text == null || text.isEmpty() || phrases.isEmpty()) {
            return 0.0;
        }

        double boost = 0.0;
        String lowerText = text.toLowerCase();
        for (String phrase : phrases) {
            if (lowerText.contains(phrase)) {
                boost += perMatch;
                if (boost >= maxBoost) {
                    return maxBoost;
                }
            }
        }
        return Math.min(boost, maxBoost);
    }
    
    /**
     * Enhanced relevance scoring that considers multiple factors beyond just embedding similarity
     */
    private double calculateEnhancedRelevanceScore(Document doc, String question, double baseSimilarity, String country) {
        double enhancedScore = baseSimilarity;
        
        List<String> keyPhrases = extractKeyPhrases(question);

        // Title relevance boost - titles are highly indicative of document relevance
        if (doc.getTitle() != null) {
            List<String> queryWords = extractQueryKeywords(question);
            String lowerTitle = doc.getTitle().toLowerCase();
            String lowerQuestion = question.toLowerCase();
            
            // Major boost for exact title matches (e.g., "Bilpolicy" for car policy questions)
            if ((lowerQuestion.contains("car") || lowerQuestion.contains("vehicle")) && 
                lowerTitle.contains("bilpolicy")) {
                enhancedScore += 0.25; // Significant boost for exact policy match
                logger.debug("🏆 Major title boost for {}: bilpolicy match", doc.getTitle());
            }
            
            // Major boost for organizational chart documents when query is about teams/roles/engineers
            boolean isTeamRoleQuery = lowerQuestion.contains("organizational") || lowerQuestion.contains("organisation") ||
                lowerQuestion.contains("chart") || lowerQuestion.contains("role") ||
                lowerQuestion.contains("software engineer") || lowerQuestion.contains("sw engineer") ||
                lowerQuestion.contains("engineering team") || lowerQuestion.contains("engineer") ||
                lowerQuestion.contains("how many") || lowerQuestion.contains("work there") ||
                lowerQuestion.contains("team") || lowerQuestion.contains("department") ||
                lowerQuestion.contains("director") || lowerQuestion.contains("manager");
            
            if (isTeamRoleQuery) {
                // Boost for organizational chart documents
                if (lowerTitle.contains("organizational") && lowerTitle.contains("chart") ||
                    lowerTitle.contains("organisational") && lowerTitle.contains("chart") ||
                    lowerTitle.contains("organisation") && lowerTitle.contains("kart") ||
                    lowerTitle.contains("org chart") || lowerTitle.contains("org-chart") ||
                    (lowerTitle.contains("role") && lowerTitle.contains("description"))) {
                    enhancedScore += 0.3; // Significant boost for organizational chart documents
                    logger.debug("🏆 Major title boost for {}: organizational chart match for team/role query", doc.getTitle());
                }
                // Partial match boost
                else if (lowerTitle.contains("organizational") || lowerTitle.contains("organisational") ||
                         lowerTitle.contains("organisation") || lowerTitle.contains("chart") ||
                         lowerTitle.contains("kart")) {
                    enhancedScore += 0.15; // Boost for partial organizational chart matches
                }
            }
            
            // General keyword matches in title
            for (String word : queryWords) {
                if (lowerTitle.contains(word.toLowerCase())) {
                    enhancedScore += 0.1; // Boost for title matches
                }
            }

            double titlePhraseBoost = calculatePhraseMatchBoost(lowerTitle, keyPhrases, 0.12, 0.36);
            if (titlePhraseBoost > 0) {
                enhancedScore += titlePhraseBoost;
                logger.debug("🔍 Phrase boost ({}) applied to title {}", String.format("%.3f", titlePhraseBoost), doc.getTitle());
            }
        }
        
        // Document type relevance boost
        if (doc.getDocumentType() != null) {
            String docType = doc.getDocumentType().toLowerCase();
            
            // PDFs often contain more detailed policy information
            if (docType.contains("pdf")) {
                enhancedScore += 0.05;
            }
            
            // Admin panel documents might be more current
            if (docType.contains("admin panel")) {
                enhancedScore += 0.03;
            }
        }
        
        // Content richness boost - documents with more relevant content get higher scores
        if (doc.getContent() != null) {
            int contentRichness = calculateContentRichness(doc.getContent(), question, doc.getTitle());
            double richnessBoost = Math.min(contentRichness * 0.02, 0.15); // Cap at 0.15 boost
            enhancedScore += richnessBoost;
            
            if (contentRichness >= 10) {
                logger.debug("📚 High content richness for {}: {} points (boost: +{})", 
                    doc.getTitle(), contentRichness, String.format("%.3f", richnessBoost));
            }

            double contentPhraseBoost = calculatePhraseMatchBoost(doc.getContent(), keyPhrases, 0.05, 0.2);
            if (contentPhraseBoost > 0) {
                enhancedScore += contentPhraseBoost;
                logger.debug("🧩 Phrase boost ({}) applied to content {}", String.format("%.3f", contentPhraseBoost), doc.getTitle());
            }
        }
        
        // Country-specific boost
        if (country.equals(doc.getCountry())) {
            enhancedScore += 0.03; // Boost for exact country match
        }
        
        // Recency boost (if document has lastUpdated)
        if (doc.getLastUpdated() != null) {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            long daysSinceUpdate = java.time.temporal.ChronoUnit.DAYS.between(doc.getLastUpdated(), now);
            
            if (daysSinceUpdate < 30) {
                enhancedScore += 0.02; // Boost for recent documents
            }
        }
        
        return Math.min(enhancedScore, 1.0); // Cap at 1.0 to maintain reasonable scores
    }
    
    /**
     * Calculate content richness score for prioritization
     * Note: This method receives content, but we also check title in the calling code
     */
    private int calculateContentRichness(String content, String question) {
        return calculateContentRichness(content, question, null);
    }
    
    /**
     * Calculate content richness score with optional title for better matching
     */
    private int calculateContentRichness(String content, String question, String title) {
        int score = 0;
        String lowerContent = content != null ? content.toLowerCase() : "";
        String lowerTitle = title != null ? title.toLowerCase() : "";
        String lowerQuestion = question.toLowerCase();
        List<String> keyPhrases = extractKeyPhrases(question);
        List<String> questionKeywords = extractQueryKeywords(question); // Get keywords with synonyms (includes synonyms)
        
        // Check title first - titles are highly indicative of relevance
        if (!lowerTitle.isEmpty()) {
            if (lowerQuestion.contains("car") || lowerQuestion.contains("vehicle") || 
                lowerQuestion.contains("bil") || lowerQuestion.contains("fordon")) {
                // Swedish car policy terms in title
                if (lowerTitle.contains("bilpolicy")) {
                    score += 20; // Maximum score for "Bilpolicy" in title
                }
                if (lowerTitle.contains("bil") && lowerTitle.contains("policy")) {
                    score += 15; // High score for car-related terms in title
                }
            }
            
            // Organizational charts and role descriptions
            // Also detect team/role/engineer queries (software engineer, SW engineer, engineering team, etc.)
            boolean isTeamRoleQuery = lowerQuestion.contains("organizational") || lowerQuestion.contains("organisation") ||
                lowerQuestion.contains("chart") || lowerQuestion.contains("role") ||
                lowerQuestion.contains("description") || lowerQuestion.contains("beskrivning") ||
                lowerQuestion.contains("software engineer") || lowerQuestion.contains("sw engineer") ||
                lowerQuestion.contains("engineering team") || lowerQuestion.contains("engineer") ||
                lowerQuestion.contains("how many") || lowerQuestion.contains("work there") ||
                lowerQuestion.contains("team") || lowerQuestion.contains("department") ||
                lowerQuestion.contains("director") || lowerQuestion.contains("manager");
            
            if (isTeamRoleQuery) {
                // Exact title match for organizational charts and role descriptions
                if (lowerTitle.contains("organizational") && lowerTitle.contains("chart") ||
                    lowerTitle.contains("organisational") && lowerTitle.contains("chart") ||
                    lowerTitle.contains("organisation") && lowerTitle.contains("kart") ||
                    (lowerTitle.contains("role") && lowerTitle.contains("description")) ||
                    (lowerTitle.contains("roll") && lowerTitle.contains("beskrivning")) ||
                    lowerTitle.contains("org chart") || lowerTitle.contains("org-chart")) {
                    score += 20; // Maximum score for exact title match
                }
                // Partial matches - boost organizational chart documents for team/role queries
                if (lowerTitle.contains("organizational") || lowerTitle.contains("organisational") ||
                    lowerTitle.contains("organisation") || lowerTitle.contains("chart") ||
                    lowerTitle.contains("kart") || (lowerTitle.contains("role") && lowerTitle.contains("description"))) {
                    score += 15; // High score for relevant terms in title
                }
            }
            

            for (String phrase : keyPhrases) {
                if (!phrase.isEmpty() && lowerTitle.contains(phrase)) {
                    score += 8;
                }
            }
        }
        
        // Bonus for containing specific details
        if (lowerContent.matches(".*\\b\\d+\\s*(kr|%|percent|days?|weeks?|months?|years?|km|mil)\\b.*")) {
            score += 3;
        }

        for (String phrase : keyPhrases) {
            if (!phrase.isEmpty()) {
                if (lowerContent.contains(phrase)) {
                    score += 5;
                } else {
                    // Check for synonym matches in content
                    // Extract individual words from phrase and check their synonyms
                    String[] words = phrase.split("\\s+");
                    for (String word : words) {
                        if (word.length() > 3) {
                            List<String> synonyms = getSynonyms(word);
                            for (String synonym : synonyms) {
                                if (lowerContent.contains(synonym.toLowerCase())) {
                                    score += 3; // Slightly lower score for synonym match
                                    break; // Count each phrase only once
                                }
                            }
                        }
                    }
                }
            }
        }
        
        // Bonus for policy-specific terms (including Swedish)
        if (lowerQuestion.contains("car") || lowerQuestion.contains("vehicle") || 
            lowerQuestion.contains("bil") || lowerQuestion.contains("fordon")) {
            // Swedish car policy terms
            if (lowerContent.contains("bilpolicy") || lowerContent.contains("bil policy")) {
                score += 10; // Very high score for exact match
            }
            if (lowerContent.contains("bil") || lowerContent.contains("skatt") || 
                lowerContent.contains("förmån") || lowerContent.contains("körjournal") ||
                lowerContent.contains("tjänstebil") || lowerContent.contains("bilansvarig")) {
                score += 5;
            }
            // English car policy terms
            if (lowerContent.contains("car policy") || lowerContent.contains("company car") ||
                lowerContent.contains("vehicle policy")) {
                score += 5;
            }
        }
        
        // Bonus for organizational charts and role descriptions content
        // Also detect team/role/engineer queries (software engineer, SW engineer, engineering team, etc.)
        boolean isTeamRoleQuery = lowerQuestion.contains("organizational") || lowerQuestion.contains("organisation") ||
            lowerQuestion.contains("chart") || lowerQuestion.contains("role") ||
            lowerQuestion.contains("description") || lowerQuestion.contains("beskrivning") ||
            lowerQuestion.contains("software engineer") || lowerQuestion.contains("sw engineer") ||
            lowerQuestion.contains("engineering team") || lowerQuestion.contains("engineer") ||
            lowerQuestion.contains("how many") || lowerQuestion.contains("work there") ||
            lowerQuestion.contains("team") || lowerQuestion.contains("department") ||
            lowerQuestion.contains("director") || lowerQuestion.contains("manager");
        
        if (isTeamRoleQuery) {
            // Exact content matches
            if (lowerContent.contains("organizational chart") || lowerContent.contains("organisational chart") ||
                (lowerContent.contains("organisation") && lowerContent.contains("kart")) ||
                lowerContent.contains("role description") || lowerContent.contains("rollbeskrivning") ||
                lowerContent.contains("org chart") || lowerContent.contains("org-chart")) {
                score += 10; // Very high score for exact match
            }
            // Partial matches - boost organizational chart content for team/role queries
            if (lowerContent.contains("organizational") || lowerContent.contains("organisational") ||
                lowerContent.contains("organisation") || lowerContent.contains("chart") ||
                lowerContent.contains("kart") || lowerContent.contains("role") ||
                lowerContent.contains("description") || lowerContent.contains("beskrivning")) {
                score += 5;
            }
            
            // Additional boost if content contains team/role/engineer terms that match the query
            if (lowerQuestion.contains("software engineer") || lowerQuestion.contains("sw engineer") ||
                lowerQuestion.contains("engineering")) {
                if (lowerContent.contains("software engineer") || lowerContent.contains("sw engineer") ||
                    lowerContent.contains("director engineering") || lowerContent.contains("engineering team")) {
                    score += 15; // High boost for software engineer queries matching engineering content
                }
                if (lowerContent.contains("engineer") && (lowerContent.contains("norway") || 
                    lowerContent.contains("sweden") || lowerContent.contains("denmark"))) {
                    score += 8; // Boost for engineer mentions with country info
                }
            }
            
            // Boost for queries asking "how many" - organizational charts often contain this info
            if (lowerQuestion.contains("how many")) {
                if (lowerContent.contains("organizational") || lowerContent.contains("chart") ||
                    lowerContent.contains("director") || lowerContent.contains("manager") ||
                    lowerContent.contains("engineer")) {
                    score += 10; // Boost for "how many" queries on organizational content
                }
            }
        }
        
        // Bonus for insurance and damages/injuries content
        if (lowerQuestion.contains("damage") || lowerQuestion.contains("injury") || 
            lowerQuestion.contains("insurance") || lowerQuestion.contains("cover") ||
            lowerQuestion.contains("skade") || lowerQuestion.contains("forsikring") ||
            lowerQuestion.contains("erstatning") || lowerQuestion.contains("compensation")) {
            // Insurance and damages terms in content
            if (lowerContent.contains("damage") || lowerContent.contains("injury") ||
                lowerContent.contains("skade") || lowerContent.contains("skader") ||
                lowerContent.contains("brudd") || lowerContent.contains("brannskade") ||
                lowerContent.contains("fracture") || lowerContent.contains("burn")) {
                score += 10; // High score for exact match
            }
            if (lowerContent.contains("insurance") || lowerContent.contains("forsikring") ||
                lowerContent.contains("coverage") || lowerContent.contains("dekning") ||
                lowerContent.contains("compensation") || lowerContent.contains("erstatning")) {
                score += 5;
            }
            // Travel insurance specific terms
            if (lowerContent.contains("reisefasilitet") || lowerContent.contains("travel") ||
                lowerContent.contains("vilkaar") || lowerContent.contains("terms")) {
                score += 3;
            }
        }
        
        // Bonus for structured content (definitions, procedures)
        if (lowerContent.contains("definition") || lowerContent.contains("procedure") ||
            lowerContent.contains("requirement") || lowerContent.contains("rule") ||
            lowerContent.contains("definition") || lowerContent.contains("procedur") ||
            lowerContent.contains("krav") || lowerContent.contains("regel")) {
            score += 2;
        }
        
        // Bonus for contact information (including Swedish)
        if (lowerContent.contains("contact") || lowerContent.contains("responsible") ||
            lowerContent.contains("ansvarig") || lowerContent.contains("kontakt")) {
            score += 1;
        }
        
        // Boost for smoking/restriction/forbidden queries - ensure office handbook is ranked highly
        // Check if question contains smoking-related terms (including synonyms)
        boolean isSmokingQuery = lowerQuestion.contains("smoking") && (
            lowerQuestion.contains("restriction") || lowerQuestion.contains("forbidden") || 
            lowerQuestion.contains("prohibited") || lowerQuestion.contains("banned") || 
            lowerQuestion.contains("not allowed") || lowerQuestion.contains("restricted"));
        
        if (isSmokingQuery) {
            // Check for smoking-related content with synonyms in keywords
            boolean hasSmokingContent = lowerContent.contains("smoking");
            boolean hasRestrictionContent = false;
            
            // Check if any of the question keywords (including synonyms) match content
            for (String keyword : questionKeywords) {
                String lowerKeyword = keyword.toLowerCase();
                if (lowerKeyword.contains("restriction") || lowerKeyword.contains("forbidden") || 
                    lowerKeyword.contains("prohibited") || lowerKeyword.contains("banned") ||
                    lowerKeyword.contains("not allowed") || lowerKeyword.contains("restricted")) {
                    if (lowerContent.contains(lowerKeyword)) {
                        hasRestrictionContent = true;
                        break;
                    }
                }
            }
            
            if (hasSmokingContent && hasRestrictionContent) {
                score += 10; // High boost for smoking restriction/forbidden content
            }
            
            // Boost office handbook documents for smoking queries
            if (lowerTitle.contains("office handbook") || 
                (lowerTitle.contains("office") && (lowerTitle.contains("handbook") || lowerTitle.contains("manual")))) {
                score += 8; // Boost office handbook for smoking queries
            }
        }
        
        return score;
    }
    
    /**
     * Get document type score for prioritization (PDFs often have more detailed content)
     */
    private int getDocumentTypeScore(String documentType) {
        if (documentType == null) return 0;
        
        String lowerType = documentType.toLowerCase();
        if (lowerType.contains("pdf")) return 3;
        if (lowerType.contains("word") || lowerType.contains("doc")) return 2;
        if (lowerType.contains("page")) return 1;
        return 0;
    }
    
    /**
     * Clean document title for display
     */
    private String cleanDocumentTitle(String title) {
        if (title == null) return "Unknown Document";
        
        // Remove common prefixes and suffixes
        String cleaned = title.replaceFirst("^\\[SharePoint\\]\\s*", "")
                             .replaceFirst("^\\[Admin Panel\\]\\s*", "")
                             .replaceFirst("\\s*\\(Part\\s+\\d+\\)$", "")
                             .trim();
        
        return cleaned.isEmpty() ? "Document" : cleaned;
    }

    /**
     * Check if word is a stop word
     */
    private boolean isStopWord(String word) {
        Set<String> stopWords = Set.of("the", "and", "or", "but", "in", "on", "at", "to", "for",
                "of", "with", "by", "is", "are", "was", "were", "what", "how",
                "when", "where", "why", "about", "tell", "me", "can", "you");
        return stopWords.contains(word.toLowerCase());
    }

    /**
     * Calculate cosine similarity between two vectors
     */
    private double calculateCosineSimilarity(double[] vectorA, double[] vectorB) {
        if (vectorA.length != vectorB.length) {
            throw new IllegalArgumentException("Vectors must have same length");
        }

        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;

        for (int i = 0; i < vectorA.length; i++) {
            dotProduct += vectorA[i] * vectorB[i];
            normA += Math.pow(vectorA[i], 2);
            normB += Math.pow(vectorB[i], 2);
        }

        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    /**
     * Append page/sheet/slide reference to URL if available
     * Note: SharePoint URLs may not support fragments, so we skip them
     */
    private String appendPageReferenceToUrl(String url, String pageReference, String documentType) {
        if (url == null || url.trim().isEmpty() || pageReference == null || pageReference.trim().isEmpty()) {
            return url;
        }
        
        // Don't append if URL already has a fragment
        if (url.contains("#")) {
            return url;
        }
        
        // Skip SharePoint URLs - they don't reliably support page fragments
        // SharePoint opens PDFs in its own viewer which may not respect #page= fragments
        String urlLower = url.toLowerCase();
        if (urlLower.contains("sharepoint.com") || urlLower.contains("/sites/") || 
            urlLower.contains("/siteassets/") || urlLower.contains("forms/allitems")) {
            logger.debug("⏭️ Skipping page fragment for SharePoint URL: {}", url);
            return url;
        }
        
        String ref = pageReference.trim();
        String docType = documentType != null ? documentType.toLowerCase() : "";
        
        // Determine fragment format based on document type
        String fragment = null;
        
        if (urlLower.contains(".pdf") || docType.contains("pdf")) {
            // PDF: #page=37 (works for direct PDF links)
            try {
                Integer.parseInt(ref); // Validate it's a number
                fragment = "#page=" + ref;
            } catch (NumberFormatException e) {
                // Not a number, skip
            }
        } else if (urlLower.contains(".docx") || urlLower.contains(".doc") || docType.contains("word")) {
            // Word: #page=37 (less reliable but worth trying)
            try {
                Integer.parseInt(ref);
                fragment = "#page=" + ref;
            } catch (NumberFormatException e) {
                // Not a number, skip
            }
        } else if (urlLower.contains(".xlsx") || urlLower.contains(".xls") || docType.contains("excel")) {
            // Excel: #Sheet1 or #sheet=Sheet1
            // Remove spaces and special chars that might break URL
            String sheetName = ref.replaceAll("[^a-zA-Z0-9_]", "");
            if (!sheetName.isEmpty()) {
                fragment = "#" + sheetName;
            }
        } else if (urlLower.contains(".pptx") || urlLower.contains(".ppt") || docType.contains("powerpoint")) {
            // PowerPoint: #slide=5
            try {
                Integer.parseInt(ref);
                fragment = "#slide=" + ref;
            } catch (NumberFormatException e) {
                // Not a number, skip
            }
        }
        
        if (fragment != null) {
            return url + fragment;
        }
        
        return url;
    }
    
    /**
     * Extract a readable page title from SharePoint URL
     */
    private String extractPageTitleFromUrl(String url) {
        try {
            // Pattern to extract page titles from SharePoint URLs
            Pattern pageTitlePattern = Pattern.compile("/([^/]+)\\.aspx$", Pattern.CASE_INSENSITIVE);
            Matcher matcher = pageTitlePattern.matcher(url);

            if (matcher.find()) {
                String title = matcher.group(1);
                // Convert URL-encoded characters and make it readable
                title = title.replace("%20", " ")
                        .replace("%2D", "-")
                        .replace("%2E", ".")
                        .replace("_", " ")
                        .trim();

                // Capitalize first letter of each word
                String[] words = title.split("\\s+");
                StringBuilder formattedTitle = new StringBuilder();
                for (String word : words) {
                    if (!word.isEmpty()) {
                        formattedTitle.append(Character.toUpperCase(word.charAt(0)))
                                .append(word.substring(1).toLowerCase())
                                .append(" ");
                    }
                }

                return formattedTitle.toString().trim();
            }
        } catch (Exception e) {
            logger.debug("Could not extract title from URL: {}", url);
        }

        // Fallback: use the last part of the URL
        String[] parts = url.split("/");
        if (parts.length > 0) {
            String lastPart = parts[parts.length - 1];
            return lastPart.replace(".aspx", "").replace("_", " ");
        }

        return "SharePoint Page";
    }

    /**
     * Generate fallback context when no documents found
     */
    private String generateFallbackContext(String question, String country) {
        return String.format("""
            No specific documents found for this query about %s policies.
            
            This might be because:
            1. The question is too general or specific
            2. The information is not available in our current document collection
            3. The query needs to be rephrased
            
            Please contact HR directly for assistance with: %s
            """, country, question);
    }

    /**
     * Scored document wrapper
     */
    public static class ScoredDocument {
        private final Document document;
        private final double score;
        private final String method;

        public ScoredDocument(Document document, double score, String method) {
            this.document = document;
            this.score = score;
            this.method = method;
        }

        public Document getDocument() { return document; }
        public double getScore() { return score; }
        public String getMethod() { return method; }
    }

    /**
     * Generate OpenAI embedding for document ingestion
     */
    public double[] generateOpenAIEmbedding(String text) {
        return embeddingService.generateEmbedding(text);
    }

    /**
     * Get embedding model information and service status
     */
    public Map<String, Object> getEmbeddingModelInfo() {
        if (embeddingService != null) {
            return embeddingService.getEmbeddingModelInfo();
        } else {
            return Map.of(
                    "name", "unknown",
                    "enabled", false,
                    "available", false,
                    "description", "OpenAI embedding service not available",
                    "error", "Service not initialized"
            );
        }
    }
}
