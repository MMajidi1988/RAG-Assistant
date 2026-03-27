package dev.rag.ragassistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.transaction.annotation.Transactional;

@Controller
public class ChatController {

    private static final Logger logger = LoggerFactory.getLogger(ChatController.class);

    @Autowired
    private AIService aiService;

    @Autowired
    private RagAnalyticsService ragAnalyticsService;
    
    @Autowired
    private ConversationRepository conversationRepository;
    
    @Autowired
    private FeedbackRepository feedbackRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @GetMapping("/")
    public String chatInterface() {
        return "chat";
    }

    @PostMapping("/api/chat")
    @ResponseBody
    @Transactional
    public Map<String, Object> chat(
            @RequestParam String question,
            @RequestParam String country,
            @RequestParam(defaultValue = "[]") String conversationHistory,
            @RequestParam(defaultValue = "anonymous") String sessionId) {

        logger.info("ChatController received question: '{}' for country: '{}'", question, country);

        // Parse conversation history
        List<String> history = parseConversationHistory(conversationHistory);
        
        String aiResponse = formatLinks(aiService.getChatResponse(question, country, history));

        logger.info("ChatController got response: '{}'", aiResponse);

        // Store conversation in database
        Conversation conversation = new Conversation(question, aiResponse, sessionId);
        conversation = conversationRepository.save(conversation);
        logger.info("💾 Saved conversation with ID: {}", conversation.getId());

        // Log the conversation for QA / analytics
        ragAnalyticsService.logConversation(sessionId, question, aiResponse, country);

        Map<String, Object> result = new HashMap<>();
        result.put("answer", aiResponse);
        result.put("country", country);
        result.put("sessionId", sessionId);
        result.put("conversationId", conversation.getId());

        return result;
    }

    @PostMapping("/api/chat/stream")
    @Transactional
    public SseEmitter chatStream(@RequestBody ChatStreamRequest request) {

        String question = request.getQuestion();
        String country = request.getCountry();
        List<String> history = request.getConversationHistory() != null ? request.getConversationHistory() : new ArrayList<>();
        String sessionId = request.getSessionId();

        logger.info("ChatController received streaming question: '{}' for country: '{}'", question, country);

        SseEmitter emitter = new SseEmitter(120000L); // 2 minute timeout
        
        CompletableFuture.runAsync(() -> {
            boolean emitterActive = true;
            
            try {
                // Get the AI response (English only)
                String response = formatLinks(aiService.getChatResponse(question, country, history));

                // Store conversation in database
                Conversation conversation = new Conversation(question, response, sessionId);
                conversation = conversationRepository.save(conversation);
                final Long conversationId = conversation.getId();
                logger.info("💾 Saved streaming conversation with ID: {}", conversationId);

                // Log the conversation
                ragAnalyticsService.logConversation(sessionId, question, response, country);

                // Send initial event
                try {
                    emitter.send(SseEmitter.event()
                        .name("start")
                        .data("{\"status\":\"started\"}"));
                } catch (Exception e) {
                    logger.warn("Emitter already completed during start: {}", e.getMessage());
                    emitterActive = false;
                    return;
                }

                // Stream the response while preserving HTML tags
                // Split by spaces but keep HTML anchor tags intact
                List<String> chunks = splitPreservingHtml(response);
                StringBuilder currentText = new StringBuilder();
                
                // Log if we found HTML tags for debugging (use INFO level so it shows up)
                boolean hasHtmlTags = response.contains("<a ") && response.contains("</a>");
                if (hasHtmlTags) {
                    logger.info("🔗 Found HTML anchor tags in response ({} chunks), preserving during streaming", chunks.size());
                    // Log a sample to verify the HTML is there
                    for (int j = 0; j < chunks.size(); j++) {
                        if (chunks.get(j).contains("<a ") && chunks.get(j).contains("</a>")) {
                            logger.info("🔗 HTML tag found at chunk index {}: {}", j, chunks.get(j).substring(0, Math.min(150, chunks.get(j).length())));
                            break;
                        }
                    }
                }
                
                for (int i = 0; i < chunks.size() && emitterActive; i++) {
                    String chunk = chunks.get(i);
                    currentText.append(chunk);
                    
                    // Log HTML tag chunks for debugging
                    if (chunk.contains("<a ") && chunk.contains("</a>")) {
                        logger.info("🔗 Streaming HTML tag chunk #{}: {}", i, chunk.substring(0, Math.min(150, chunk.length())));
                    }
                    
                    // Send chunk only if emitter is still active
                    try {
                        String jsonData = "{\"content\":\"" + escapeJson(chunk) + "\"}";
                        emitter.send(SseEmitter.event()
                            .name("chunk")
                            .data(jsonData));
                        
                        // Reduced delay for faster streaming
                        Thread.sleep(25);
                    } catch (Exception e) {
                        logger.warn("Error sending chunk or emitter already completed: {}", e.getMessage());
                        emitterActive = false;
                        break;
                    }
                }
                
                // Send completion event
                if (emitterActive) {
                    try {
                        emitter.send(SseEmitter.event()
                            .name("complete")
                            .data("{\"status\":\"completed\",\"country\":\"" + country + "\",\"sessionId\":\"" + sessionId + "\",\"conversationId\":" + conversationId + "}"));
                        
                        emitter.complete();
                    } catch (Exception e) {
                        logger.warn("Error completing stream or emitter already completed: {}", e.getMessage());
                        emitterActive = false;
                    }
                }

            } catch (Exception e) {
                logger.error("Error in streaming response: {}", e.getMessage(), e);
                if (emitterActive) {
                    try {
                        emitter.send(SseEmitter.event()
                            .name("error")
                            .data("{\"error\":\"Internal server error\"}"));
                        emitter.completeWithError(e);
                    } catch (Exception sendException) {
                        logger.error("Error sending error event: {}", sendException.getMessage());
                    }
                }
            }
        });

        // Handle client disconnect
        emitter.onCompletion(() -> logger.info("SSE completed for session: {}", sessionId));
        emitter.onTimeout(() -> logger.warn("SSE timeout for session: {}", sessionId));
        emitter.onError((ex) -> logger.error("SSE error for session: {}: {}", sessionId, ex.getMessage()));

        return emitter;
    }

    private String escapeJson(String input) {
        if (input == null) return "";
        return input.replace("\\", "\\\\")
                   .replace("\"", "\\\"")
                   .replace("\n", "\\n")
                   .replace("\r", "\\r")
                   .replace("\t", "\\t");
    }

    /**
     * Split text by spaces while preserving HTML anchor tags as complete units
     */
    private List<String> splitPreservingHtml(String text) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        
        // Pattern to match HTML anchor tags - more robust pattern
        // This pattern handles tags that may span multiple lines and have various attributes
        Pattern htmlTagPattern = Pattern.compile("<a\\s+[^>]*href\\s*=\\s*[\"'][^\"']*[\"'][^>]*>.*?</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        
        // Find all HTML tags and their positions
        List<int[]> tagPositions = new ArrayList<>();
        Matcher tagMatcher = htmlTagPattern.matcher(text);
        while (tagMatcher.find()) {
            tagPositions.add(new int[]{tagMatcher.start(), tagMatcher.end()});
            logger.debug("🔍 Found HTML tag at position {}-{}: {}", tagMatcher.start(), tagMatcher.end(), 
                text.substring(tagMatcher.start(), Math.min(tagMatcher.end(), tagMatcher.start() + 100)));
        }
        
        // If no HTML tags found with the strict pattern, try a more lenient pattern
        if (tagPositions.isEmpty()) {
            Pattern lenientPattern = Pattern.compile("<a[^>]*>.*?</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
            Matcher lenientMatcher = lenientPattern.matcher(text);
            while (lenientMatcher.find()) {
                tagPositions.add(new int[]{lenientMatcher.start(), lenientMatcher.end()});
                logger.debug("🔍 Found HTML tag (lenient) at position {}-{}", lenientMatcher.start(), lenientMatcher.end());
            }
        }
        
        // If no HTML tags, use simple word splitting
        if (tagPositions.isEmpty()) {
            logger.debug("⚠️ No HTML tags found in response, using simple word splitting");
            String[] words = text.split(" ");
            for (String word : words) {
                if (!word.isEmpty()) {
                    chunks.add(word + " ");
                }
            }
            return chunks;
        }
        
        logger.info("✅ Found {} HTML tag(s) in response, will preserve during splitting", tagPositions.size());
        
        // Split text while preserving HTML tags
        int lastIndex = 0;
        for (int[] pos : tagPositions) {
            // Add text before the tag
            if (pos[0] > lastIndex) {
                String beforeTag = text.substring(lastIndex, pos[0]);
                String[] words = beforeTag.split(" ");
                for (String word : words) {
                    if (!word.isEmpty()) {
                        chunks.add(word + " ");
                    }
                }
            }
            
            // Add the complete HTML tag as a single chunk
            String htmlTag = text.substring(pos[0], pos[1]);
            chunks.add(htmlTag);
            
            lastIndex = pos[1];
        }
        
        // Add remaining text after the last tag
        if (lastIndex < text.length()) {
            String afterTag = text.substring(lastIndex);
            String[] words = afterTag.split(" ");
            for (String word : words) {
                if (!word.isEmpty()) {
                    chunks.add(word + " ");
                }
            }
        }
        
        return chunks;
    }

    private List<String> parseConversationHistory(String historyJson) {
        try {
            if (historyJson == null || historyJson.trim().isEmpty() || historyJson.equals("[]")) {
                logger.debug("🔍 Debug - Empty conversation history received");
                return new ArrayList<>();
            }
            
            // Parse JSON array of strings
            List<String> history = objectMapper.readValue(historyJson, new TypeReference<List<String>>() {});
            logger.debug("Parsed conversation history with {} entries", history.size());
            return history;
            
        } catch (Exception e) {
            logger.warn("Failed to parse conversation history JSON '{}': {}", historyJson, e.getMessage());
            return new ArrayList<>();
        }
    }

    private String formatLinks(String response) {
        if (response == null || response.isEmpty()) {
            return response;
        }

        // Pattern to find markdown link start: [text](
        // We manually parse to handle URLs with parentheses correctly
        Pattern linkStartPattern = Pattern.compile("\\[(.+?)\\]\\(");
        Matcher startMatcher = linkStartPattern.matcher(response);
        StringBuffer formattedResponse = new StringBuffer();
        int lastEnd = 0;

        while (startMatcher.find()) {
            // Add text before this link
            formattedResponse.append(response.substring(lastEnd, startMatcher.start()));
            
            String linkText = startMatcher.group(1);
            int urlStart = startMatcher.end(); // Position after "("
            
            // Find the URL by looking for the closing parenthesis
            // Since URLs can contain parentheses, we need to find the LAST closing parenthesis
            // that's followed by whitespace, punctuation, or end of string
            int urlEnd = urlStart;
            int parenCount = 0;
            boolean foundUrlEnd = false;
            
            for (int i = urlStart; i < response.length(); i++) {
                char c = response.charAt(i);
                if (c == '(') {
                    parenCount++;
                } else if (c == ')') {
                    if (parenCount == 0) {
                        // This is the closing parenthesis of the markdown link
                        // Check if it's followed by whitespace, punctuation, or end
                        if (i + 1 >= response.length() || 
                            Character.isWhitespace(response.charAt(i + 1)) ||
                            ".,;:!?".indexOf(response.charAt(i + 1)) >= 0) {
                            urlEnd = i;
                            foundUrlEnd = true;
                            break;
                        }
                    } else {
                        parenCount--;
                    }
                }
            }
            
            if (!foundUrlEnd) {
                // Fallback: if we didn't find a proper end, use the rest of the string
                // or look for the next whitespace/punctuation
                for (int i = urlStart; i < response.length(); i++) {
                    char c = response.charAt(i);
                    if (c == ')' && (i + 1 >= response.length() || 
                        Character.isWhitespace(response.charAt(i + 1)) ||
                        ".,;:!?".indexOf(response.charAt(i + 1)) >= 0)) {
                        urlEnd = i;
                        foundUrlEnd = true;
                        break;
                    }
                }
                if (!foundUrlEnd) {
                    urlEnd = response.length();
                }
            }
            
            String linkUrl = response.substring(urlStart, urlEnd);
            
            // Clean up URL: remove any trailing ".pdf)" that might have been incorrectly included
            if (linkUrl.endsWith(".pdf)")) {
                linkUrl = linkUrl.substring(0, linkUrl.length() - 5);
            }
            
            // Create HTML link
            String replacement = String.format("<a href=\"%s\" target=\"_blank\" rel=\"noopener noreferrer\">%s</a>", 
                linkUrl, linkText);
            formattedResponse.append(replacement);
            
            lastEnd = urlEnd + 1; // Position after the closing ")"
        }
        
        // Add remaining text
        formattedResponse.append(response.substring(lastEnd));
        
        String result = formattedResponse.toString();
        
        // Additional cleanup: remove any trailing ".pdf)" that might have been left after link conversion
        result = result.replaceAll("(</a>)\\.pdf\\)", "$1");
        
        return result;
    }

    @PostMapping("/api/feedback")
    @ResponseBody
    public Map<String, Object> submitFeedback(
            @RequestParam String rating,
            @RequestParam(required = false) String comment,
            @RequestParam Long conversationId,
            @RequestParam String sessionId) {

        logger.info("Feedback received - Session: {}, Rating: {}, Comment: '{}'", sessionId, rating, comment);

        // Store feedback in database
        Feedback feedback = new Feedback(conversationId, rating, comment);
        feedback = feedbackRepository.save(feedback);
        logger.info("💬 Saved feedback with ID: {} for conversation: {}", feedback.getId(), conversationId);

        // Log feedback for QA / analytics
        ragAnalyticsService.logFeedback(sessionId, rating, comment, "", "");

        Map<String, Object> result = new HashMap<>();
        result.put("status", "success");
        result.put("message", "Feedback submitted successfully");

        return result;
    }

    // Keep the old /chat endpoint for testing
    @GetMapping("/test")
    public String testEndpoint(
            @RequestParam String question,
            @RequestParam(defaultValue = "Norway") String country) {

        String aiResponse = aiService.getChatResponse(question, country); // English only

        return "<h3>🤗 Test Response</h3>" +
                "<p><strong>Question:</strong> " + question + "</p>" +
                "<p><strong>Answer:</strong> " + aiResponse + "</p>" +
                "<br><a href='/'>← Back to Chat</a>";
    }

    // Test conversation history enhancement
    @GetMapping("/test-conversation")
    public String testConversationHistory(
            @RequestParam String question1,
            @RequestParam String question2,
            @RequestParam(defaultValue = "Norway") String country) {

        // Simulate conversation history
        List<String> conversationHistory = new ArrayList<>();
        conversationHistory.add(question1);
        conversationHistory.add("Sample response to first question");
        
        String response1 = aiService.getChatResponse(question1, country, new ArrayList<>());
        String response2 = aiService.getChatResponse(question2, country, conversationHistory);

        return "<h3>🧪 Conversation History Test</h3>" +
                "<p><strong>First Question:</strong> " + question1 + "</p>" +
                "<p><strong>First Response:</strong> " + response1 + "</p>" +
                "<hr>" +
                "<p><strong>Second Question:</strong> " + question2 + "</p>" +
                "<p><strong>Second Response:</strong> " + response2 + "</p>" +
                "<br><a href='/'>← Back to Chat</a>";
    }
}
