package dev.rag.ragassistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

@Service
public class RagAnalyticsService {

    private static final Logger logger = LoggerFactory.getLogger(RagAnalyticsService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public void logConversation(String sessionId, String question, String answer, String country) {
        try {
            Map<String, Object> conversationData = new HashMap<>();
            conversationData.put("timestamp", LocalDateTime.now().format(formatter));
            conversationData.put("sessionId", sessionId);
            conversationData.put("country", country);
            conversationData.put("question", question);
            conversationData.put("answer", answer);
            conversationData.put("type", "CONVERSATION");

            // Log to application log
            logger.info("CONVERSATION: {}", objectMapper.writeValueAsString(conversationData));

            // Also write to dedicated CSV file for analytics / review
            writeToCSV("conversations", conversationData);

        } catch (Exception e) {
            logger.error("Error logging conversation: {}", e.getMessage());
        }
    }

    public void logFeedback(String sessionId, String rating, String comment, String answer, String country) {
        try {
            Map<String, Object> feedbackData = new HashMap<>();
            feedbackData.put("timestamp", LocalDateTime.now().format(formatter));
            feedbackData.put("sessionId", sessionId);
            feedbackData.put("country", country);
            feedbackData.put("rating", rating);
            feedbackData.put("comment", comment != null ? comment : "");
            feedbackData.put("answer", answer);
            feedbackData.put("type", "FEEDBACK");

            // Log to application log
            logger.info("FEEDBACK: {}", objectMapper.writeValueAsString(feedbackData));

            // Also write to dedicated CSV file for analytics / review
            writeToCSV("feedback", feedbackData);

        } catch (Exception e) {
            logger.error("Error logging feedback: {}", e.getMessage());
        }
    }

    private void writeToCSV(String type, Map<String, Object> data) {
        try {
            String fileName = String.format("logs/rag-%s-%s.csv", type, 
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM")));
            
            java.io.File file = new java.io.File(fileName);
            boolean isNewFile = !file.exists();
            
            // Create directory if it doesn't exist
            file.getParentFile().mkdirs();
            
            try (FileWriter writer = new FileWriter(file, true)) {
                // Write header if new file
                if (isNewFile) {
                    if ("conversations".equals(type)) {
                        writer.append("Timestamp,Session ID,Country,Question,Answer\n");
                    } else {
                        writer.append("Timestamp,Session ID,Country,Rating,Comment,Answer\n");
                    }
                }
                
                // Write data
                writer.append(String.format("\"%s\",\"%s\",\"%s\",", 
                    data.get("timestamp"), data.get("sessionId"), data.get("country")));
                
                if ("conversations".equals(type)) {
                    writer.append(String.format("\"%s\",\"%s\"\n", 
                        escapeCsv((String) data.get("question")), 
                        escapeCsv((String) data.get("answer"))));
                } else {
                    writer.append(String.format("\"%s\",\"%s\",\"%s\"\n", 
                        data.get("rating"), 
                        escapeCsv((String) data.get("comment")), 
                        escapeCsv((String) data.get("answer"))));
                }
            }
            
        } catch (IOException e) {
            logger.error("Error writing to CSV: {}", e.getMessage());
        }
    }

    private String escapeCsv(String value) {
        if (value == null) return "";
        return value.replace("\"", "\"\"").replace("\n", " ").replace("\r", " ");
    }

    public void generateDailyReport() {
        logger.info("=== DAILY RAG ASSISTANT REPORT ===");
        logger.info("Report generated at: {}", LocalDateTime.now().format(formatter));
        logger.info("Log files location: logs/");
        logger.info("Conversations: logs/rag-conversations-{}.csv", 
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM")));
        logger.info("Feedback: logs/rag-feedback-{}.csv", 
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM")));
        logger.info("===============================");
    }
} 