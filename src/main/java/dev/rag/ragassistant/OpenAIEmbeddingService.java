package dev.rag.ragassistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.List;
import jakarta.annotation.PostConstruct;

@Service
public class OpenAIEmbeddingService {
    
    private static final Logger logger = LoggerFactory.getLogger(OpenAIEmbeddingService.class);
    
    @Value("${openai.api.key:}")
    private String apiKey;
    
    @Value("${openai.embedding.model:text-embedding-3-large}")
    private String embeddingModel;
    
    @Value("${openai.embedding.timeout-seconds:30}")
    private Integer timeoutSeconds;
    
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String openaiApiUrl = "https://api.openai.com/v1/embeddings";
    
    public OpenAIEmbeddingService() {
        this.restTemplate = new RestTemplate();
        this.objectMapper = new ObjectMapper();
    }
    
    @PostConstruct
    public void init() {
        logger.info("Initializing OpenAI Embedding Service with model: {}", embeddingModel);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            logger.error("❌ OpenAI API key not configured for embeddings. Please set OPENAI_API_KEY environment variable or configure openai.api.key in application-local.properties");
            logger.error("   Configuration priority: Environment variables > application-local.properties > application.properties > application.yml");
        } else {
            logger.info("✅ OpenAI API key configured for embeddings (length: {} characters)", apiKey.length());
        }
    }
    
    /**
     * Generate embeddings using OpenAI's text-embedding-3-large model
     * This model provides superior semantic understanding with 3072 dimensions
     */
    public double[] generateEmbedding(String text) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            logger.error("❌ OpenAI API key not configured for embeddings");
            return null;
        }
        
        try {
            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", embeddingModel);
            requestBody.put("input", text);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);
            
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);
            
            logger.debug("🔍 Generating OpenAI embedding for text ({} chars) using model: {}", 
                       text.length(), embeddingModel);
            
            ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                openaiApiUrl, entity, JsonNode.class);
            
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode responseBody = response.getBody();
                JsonNode data = responseBody.get("data");
                
                if (data != null && data.isArray() && data.size() > 0) {
                    JsonNode firstEmbedding = data.get(0);
                    JsonNode embedding = firstEmbedding.get("embedding");
                    
                    if (embedding != null && embedding.isArray()) {
                        double[] result = new double[embedding.size()];
                        for (int i = 0; i < embedding.size(); i++) {
                            result[i] = embedding.get(i).asDouble();
                        }
                        
                        logger.debug("✅ Generated OpenAI embedding with {} dimensions", result.length);
                        return result;
                    }
                }
            }
            
            logger.warn("No embedding received from OpenAI API");
            return null;
            
        } catch (Exception e) {
            logger.error("Error generating OpenAI embedding: {}", e.getMessage());
            return null;
        }
    }
    
    /**
     * Check if OpenAI embedding service is available
     */
    public boolean isAvailable() {
        return apiKey != null && !apiKey.trim().isEmpty();
    }
    
    /**
     * Get embedding model information
     */
    public Map<String, Object> getEmbeddingModelInfo() {
        return Map.of(
            "name", embeddingModel,
            "enabled", isAvailable(),
            "available", isAvailable(),
            "description", "OpenAI text-embedding-3-large model with superior semantic understanding",
            "dimensions", 3072,
            "provider", "OpenAI",
            "cost_per_1k_tokens", "0.00013" // $0.00013 per 1K tokens
        );
    }
    
    /**
     * Batch generate embeddings for multiple texts
     */
    public List<double[]> generateBatchEmbeddings(List<String> texts) {
        if (!isAvailable()) {
            logger.warn("OpenAI embedding service not available for batch processing");
            return null;
        }
        
        try {
            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", embeddingModel);
            requestBody.put("input", texts);
            
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);
            
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);
            
            logger.debug("🔍 Generating batch embeddings for {} texts using model: {}", 
                       texts.size(), embeddingModel);
            
            ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                openaiApiUrl, entity, JsonNode.class);
            
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode responseBody = response.getBody();
                JsonNode data = responseBody.get("data");
                
                if (data != null && data.isArray()) {
                    List<double[]> results = new java.util.ArrayList<>();
                    
                    for (JsonNode embeddingData : data) {
                        JsonNode embedding = embeddingData.get("embedding");
                        if (embedding != null && embedding.isArray()) {
                            double[] result = new double[embedding.size()];
                            for (int i = 0; i < embedding.size(); i++) {
                                result[i] = embedding.get(i).asDouble();
                            }
                            results.add(result);
                        }
                    }
                    
                    logger.debug("✅ Generated batch embeddings for {} texts", results.size());
                    return results;
                }
            }
            
            logger.warn("No batch embeddings received from OpenAI API");
            return null;
            
        } catch (Exception e) {
            logger.error("Error generating batch OpenAI embeddings: {}", e.getMessage());
            return null;
        }
    }
}


