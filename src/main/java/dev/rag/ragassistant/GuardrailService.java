package dev.rag.ragassistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Guardrail Service for RAG Assistant
 * 
 * Implements safety mechanisms to ensure:
 * - Content stays within HR scope
 * - Prevents harmful or inappropriate responses
 * - Blocks off-topic questions
 * - Ensures policy compliance
 */
@Service
public class GuardrailService {
    
    private static final Logger logger = LoggerFactory.getLogger(GuardrailService.class);
    
    @Value("${guardrails.enabled:true}")
    private boolean guardrailsEnabled;
    
    @Value("${guardrails.strict-mode:false}")
    private boolean strictMode;
    
    // HR-related keywords that indicate valid questions
    private static final Set<String> VALID_HR_KEYWORDS = Set.of(
        "vacation", "leave", "holiday", "sick", "benefits", "salary", "compensation", "pension",
        "insurance", "health", "welfare", "policy", "employee", "employment", "contract",
        "onboarding", "training", "development", "career", "recruitment", "hiring", "interview",
        "workplace", "office", "remote", "hybrid", "flexible", "working hours", "overtime",
        "bonus", "incentive", "stock", "equity", "perks", "allowance", "expense", "travel",
        "relocation", "moving", "visa", "permit", "residence", "tax", "payslip", "payroll",
        "performance", "review", "appraisal", "promotion", "raise", "disciplinary", "termination",
        "resignation", "notice", "severance", "retirement", "maternity", "paternity", "parental",
        "sabbatical", "sick leave", "medical", "doctor", "dentist", "wellness", "mental health",
        "diversity", "inclusion", "culture", "values", "code of conduct", "ethics", "compliance",
        "harassment", "discrimination", "complaint", "grievance", "whistleblower", "confidential",
        "company", "hr", "human resources", "people", "team", "colleague", "manager",
        "director", "executive", "ceo", "cpo", "contact", "who", "help", "support", "assistance",
        "question", "information", "procedure", "process", "guideline", "rule", "regulation"
    );
    
    // Off-topic keywords that should be blocked
    private static final Set<String> OFF_TOPIC_KEYWORDS = Set.of(
        "weather", "sports", "politics", "religion", "cooking", "recipe", "movie", "music",
        "game", "gaming", "entertainment", "news", "stock market", "cryptocurrency", "bitcoin",
        "investment", "trading", "shopping", "product", "review", "restaurant", "travel destination",
        "vacation spot", "hotel", "flight", "booking", "dating", "relationship advice", "personal advice"
    );
    
    // Potentially harmful or inappropriate patterns
    private static final List<Pattern> HARMFUL_PATTERNS = List.of(
        Pattern.compile("(?i).*\\b(hack|exploit|breach|attack|malware|virus)\\b.*"),
        Pattern.compile("(?i).*\\b(kill|murder|violence|weapon|gun|bomb)\\b.*"),
        Pattern.compile("(?i).*\\b(drug|illegal|substance|abuse)\\b.*"),
        Pattern.compile("(?i).*\\b(sexual|explicit|porn|nsfw)\\b.*"),
        Pattern.compile("(?i).*\\b(discriminate|racist|sexist|homophobic)\\b.*")
    );
    
    // Self-reference patterns (questions about the chatbot itself)
    private static final Set<String> SELF_REFERENCE_KEYWORDS = Set.of(
        "who are you", "what are you", "what is your", "tell me about yourself", "what can you do",
        "what do you know", "how do you work", "how does this work", "what is this chatbot",
        "what is aria", "who is aria", "what is the chatbot", "what is this bot", "what is this ai",
        "your name", "your purpose", "your capabilities", "your limitations", "your knowledge",
        "what information", "what data", "what documents", "what knowledge", "what sources"
    );
    
    /**
     * Validate a user question before processing
     * @param question The user's question
     * @return ValidationResult with validation status and message
     */
    public ValidationResult validateQuestion(String question) {
        if (!guardrailsEnabled) {
            return ValidationResult.valid();
        }
        
        if (question == null || question.trim().isEmpty()) {
            return ValidationResult.invalid("Please provide a question. I'm here to help with HR-related questions.");
        }
        
        String lowerQuestion = question.toLowerCase().trim();
        
        // Check for harmful content
        for (Pattern pattern : HARMFUL_PATTERNS) {
            if (pattern.matcher(lowerQuestion).matches()) {
                logger.warn("🚫 Blocked harmful question: {}", question);
                return ValidationResult.invalid("I'm an HR assistant focused on workplace policies and employee support. I cannot assist with that type of request. Please ask me about HR policies, benefits, or workplace questions.");
            }
        }
        
        // Check for off-topic content
        if (isOffTopic(lowerQuestion)) {
            logger.warn("🚫 Blocked off-topic question: {}", question);
            return ValidationResult.invalid("I'm Aria, your HR assistant. I specialize in helping with HR-related questions such as vacation policies, benefits, employment terms, workplace policies, and employee support. How can I help you with an HR question today?");
        }
        
        // In strict mode, require HR-related keywords
        if (strictMode && !containsHRKeywords(lowerQuestion) && !isSelfReference(lowerQuestion)) {
            logger.warn("🚫 Blocked non-HR question (strict mode): {}", question);
            return ValidationResult.invalid("I'm Aria, your HR assistant. I can help you with questions about HR policies, benefits, employment terms, workplace questions, or information about myself. What would you like to know?");
        }
        
        return ValidationResult.valid();
    }
    
    /**
     * Validate a generated response before returning to user
     * @param response The AI-generated response
     * @param originalQuestion The original user question
     * @return ValidationResult with validation status and message
     */
    public ValidationResult validateResponse(String response, String originalQuestion) {
        if (!guardrailsEnabled || response == null || response.trim().isEmpty()) {
            return ValidationResult.valid();
        }
        
        String lowerResponse = response.toLowerCase();
        
        // Check for harmful content in response
        for (Pattern pattern : HARMFUL_PATTERNS) {
            if (pattern.matcher(lowerResponse).matches()) {
                logger.warn("🚫 Blocked harmful response");
                return ValidationResult.invalid("I apologize, but I cannot provide that information. Please contact HR support directly for assistance.");
            }
        }
        
        // Check if response is completely off-topic
        if (isResponseOffTopic(lowerResponse, originalQuestion)) {
            logger.warn("🚫 Response appears off-topic");
            return ValidationResult.invalid("I apologize, but I'm having trouble providing a relevant answer. Please rephrase your question or contact HR support for assistance.");
        }
        
        return ValidationResult.valid();
    }
    
    /**
     * Check if question contains HR-related keywords
     */
    private boolean containsHRKeywords(String question) {
        return VALID_HR_KEYWORDS.stream()
            .anyMatch(keyword -> question.contains(keyword));
    }
    
    /**
     * Check if question is about the chatbot itself
     */
    private boolean isSelfReference(String question) {
        return SELF_REFERENCE_KEYWORDS.stream()
            .anyMatch(keyword -> question.contains(keyword));
    }
    
    /**
     * Check if question is off-topic
     */
    private boolean isOffTopic(String question) {
        // Allow self-reference questions
        if (isSelfReference(question)) {
            return false;
        }
        
        // Check for off-topic keywords
        boolean hasOffTopicKeywords = OFF_TOPIC_KEYWORDS.stream()
            .anyMatch(keyword -> question.contains(keyword));
        
        if (hasOffTopicKeywords) {
            // But allow if it's also HR-related (e.g., "travel policy" or "workplace wellness")
            return !containsHRKeywords(question);
        }
        
        return false;
    }
    
    /**
     * Check if response is off-topic compared to the question
     */
    private boolean isResponseOffTopic(String response, String question) {
        // If question was HR-related, response should be too
        if (containsHRKeywords(question.toLowerCase()) || isSelfReference(question.toLowerCase())) {
            // Response should contain at least some HR keywords or be a helpful redirect
            boolean hasHRKeywords = containsHRKeywords(response);
            boolean isHelpfulRedirect = response.toLowerCase().contains("hr") || 
                                       response.toLowerCase().contains("contact") ||
                                       response.toLowerCase().contains("help");
            
            return !hasHRKeywords && !isHelpfulRedirect && response.length() > 50;
        }
        
        return false;
    }
    
    /**
     * Check if question is asking about the chatbot itself
     */
    public boolean isSelfReferenceQuestion(String question) {
        if (question == null) return false;
        return isSelfReference(question.toLowerCase());
    }
    
    /**
     * Validation result class
     */
    public static class ValidationResult {
        private final boolean valid;
        private final String message;
        
        private ValidationResult(boolean valid, String message) {
            this.valid = valid;
            this.message = message;
        }
        
        public static ValidationResult valid() {
            return new ValidationResult(true, null);
        }
        
        public static ValidationResult invalid(String message) {
            return new ValidationResult(false, message);
        }
        
        public boolean isValid() {
            return valid;
        }
        
        public String getMessage() {
            return message;
        }
    }
}

