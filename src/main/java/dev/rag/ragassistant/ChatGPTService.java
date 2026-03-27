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
import java.util.ArrayList;
import jakarta.annotation.PostConstruct;

@Service
public class ChatGPTService {

    private static final Logger logger = LoggerFactory.getLogger(ChatGPTService.class);

    @Value("${openai.api.key:}")
    private String apiKey;

    @Value("${openai.model:gpt-4}")
    private String model;

    @Value("${openai.max-tokens:2000}")
    private Integer maxTokens;

    @Value("${openai.temperature:0.1}")
    private Double temperature;

    @Value("${openai.timeout-seconds:60}")
    private Integer timeoutSeconds;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String openaiApiUrl = "https://api.openai.com/v1/chat/completions";

    public ChatGPTService() {
        this.restTemplate = new RestTemplate();
        this.objectMapper = new ObjectMapper();
        logger.info("Initializing ChatGPT Service");
    }
    
    @PostConstruct
    public void init() {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            logger.error("❌ OpenAI API key not configured. Please set OPENAI_API_KEY environment variable or configure openai.api.key in application-local.properties");
            logger.error("   Configuration priority: Environment variables > application-local.properties > application.properties > application.yml");
        } else {
            logger.info("✅ OpenAI API key configured (length: {} characters)", apiKey.length());
        }
    }

    /**
     * Generate response using ChatGPT
     */
    public String generateResponse(String systemPrompt, String userPrompt) {
        try {
            if (apiKey == null || apiKey.trim().isEmpty()) {
                logger.error("❌ OpenAI API key not configured");
                return null;
            }

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", model);
            requestBody.put("max_tokens", maxTokens);
            requestBody.put("temperature", temperature);

            List<Map<String, String>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt));
            messages.add(Map.of("role", "user", "content", userPrompt));
            requestBody.put("messages", messages);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);

            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);

            logger.info("🤖 Sending request to ChatGPT (model: {}, maxTokens: {}, temp: {})", 
                       model, maxTokens, temperature);

            ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                openaiApiUrl, entity, JsonNode.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode responseBody = response.getBody();
                JsonNode choices = responseBody.get("choices");
                
                if (choices != null && choices.isArray() && choices.size() > 0) {
                    JsonNode firstChoice = choices.get(0);
                    JsonNode message = firstChoice.get("message");
                    
                    if (message != null && message.has("content")) {
                        String generatedResponse = message.get("content").asText();
                        
                        if (generatedResponse != null && !generatedResponse.trim().isEmpty()) {
                            logger.info("✅ ChatGPT response generated successfully, length: {} characters", 
                                       generatedResponse.length());
                            return generatedResponse.trim();
                        }
                    }
                }
            }

            logger.warn("⚠️ ChatGPT returned empty or invalid response");
            return null;

        } catch (Exception e) {
            logger.error("❌ Error calling ChatGPT: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * Check if ChatGPT service is available
     */
    public boolean isAvailable() {
        return apiKey != null && !apiKey.trim().isEmpty();
    }

    /**
     * Get service status information
     */
    public String getServiceStatus() {
        if (isAvailable()) {
            return String.format("✅ ChatGPT Service Available (Model: %s, Max Tokens: %d)", 
                               model, maxTokens);
        } else {
            return "❌ ChatGPT Service Unavailable - Check API key configuration";
        }
    }

    /**
     * Translate response to target language using ChatGPT
     */
    public String translateResponse(String englishResponse, String targetLanguage) {
        if (targetLanguage == null || targetLanguage.equalsIgnoreCase("english")) {
            return englishResponse;
        }

        try {
            String translationPrompt = String.format(
                "Translate the following HR response from English to %s. " +
                "Maintain the professional tone, formatting, and any special characters (emojis, bullets, etc.). " +
                "Keep technical terms and company names unchanged. " +
                "Preserve the structure of contact information if present.\n\n" +
                "Text to translate:\n%s",
                targetLanguage, englishResponse
            );

            String translatedResponse = generateResponse(
                "You are a professional translator specializing in HR and business documents. " +
                "Provide accurate, natural translations that maintain the original meaning and tone.",
                translationPrompt
            );

            if (translatedResponse != null && !translatedResponse.trim().isEmpty()) {
                logger.info("✅ Response translated to {} successfully", targetLanguage);
                return translatedResponse.trim();
            }

            logger.warn("⚠️ Translation failed, returning English response");
            return englishResponse;

        } catch (Exception e) {
            logger.error("❌ Translation error: {}", e.getMessage());
            return englishResponse;
        }
    }

    /**
     * Translate question from source language to English
     */
    public String translateQuestionToEnglish(String question, String sourceLanguage) {
        if (sourceLanguage == null || sourceLanguage.equalsIgnoreCase("english")) {
            return question;
        }

        try {
            String translationPrompt = String.format(
                "Translate the following question from %s to English. " +
                "Provide only the English translation, nothing else. " +
                "Keep the meaning accurate and natural.\n\n" +
                "Question to translate:\n%s",
                sourceLanguage, question
            );

            String translatedQuestion = generateResponse(
                "You are a professional translator. Provide only the English translation, nothing else.",
                translationPrompt
            );

            if (translatedQuestion != null && !translatedQuestion.trim().isEmpty()) {
                logger.info("✅ Question translated to English successfully");
                return translatedQuestion.trim();
            }

            logger.warn("⚠️ Question translation failed, returning original question");
            return question;

        } catch (Exception e) {
            logger.error("❌ Question translation error: {}", e.getMessage());
            return question;
        }
    }

    /**
     * Get language from country
     */
    public String getLanguageFromCountry(String country) {
        if (country == null) return "English";
        
        switch (country.toLowerCase()) {
            case "norway":
                return "Norwegian";
            case "sweden":
                return "Swedish";
            case "denmark":
                return "Danish";
            default:
                return "English";
        }
    }
    
    /**
     * Translate keywords/terms from English to target language for search expansion
     * Returns a list of translated terms (may include multiple variations)
     */
    public List<String> translateKeywordsForSearch(String keywords, String targetLanguage) {
        if (targetLanguage == null || targetLanguage.equalsIgnoreCase("english")) {
            return List.of(keywords);
        }
        
        try {
            String translationPrompt = String.format(
                "Translate the following HR/business keywords from English to %s. " +
                "Provide the most common translation(s) used in HR documents. " +
                "If there are compound terms (like 'car policy'), also provide the compound form (like 'bilpolicy'). " +
                "Return ONLY the translated terms, one per line, no explanations. " +
                "Include variations if relevant (e.g., 'bil', 'bilen', 'bilpolicy' for 'car policy').\n\n" +
                "Keywords to translate: %s",
                targetLanguage, keywords
            );
            
            String translated = generateResponse(
                "You are a professional translator specializing in HR and business terminology. " +
                "Provide accurate translations commonly used in corporate documents.",
                translationPrompt
            );
            
            if (translated != null && !translated.trim().isEmpty()) {
                List<String> results = new ArrayList<>();
                results.add(keywords); // Always include original
                
                // Parse the response - could be multiple lines
                String[] lines = translated.split("\\n");
                for (String line : lines) {
                    line = line.trim();
                    if (!line.isEmpty() && !line.equalsIgnoreCase(keywords)) {
                        results.add(line);
                    }
                }
                
                logger.debug("✅ Translated keywords '{}' to {}: {}", keywords, targetLanguage, results);
                return results;
            }
            
            return List.of(keywords);
            
        } catch (Exception e) {
            logger.warn("⚠️ Keyword translation failed for '{}' to {}: {}", keywords, targetLanguage, e.getMessage());
            return List.of(keywords);
        }
    }
}
