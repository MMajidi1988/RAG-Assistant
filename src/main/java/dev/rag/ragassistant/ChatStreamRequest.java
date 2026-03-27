package dev.rag.ragassistant;

import java.util.List;

public class ChatStreamRequest {
    private String question;
    private String country;
    private List<String> conversationHistory;
    private String sessionId;

    // Default constructor
    public ChatStreamRequest() {
    }

    // Constructor with all fields
    public ChatStreamRequest(String question, String country, List<String> conversationHistory, String sessionId) {
        this.question = question;
        this.country = country;
        this.conversationHistory = conversationHistory;
        this.sessionId = sessionId;
    }

    // Getters and setters
    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getCountry() {
        return country;
    }

    public void setCountry(String country) {
        this.country = country;
    }

    public List<String> getConversationHistory() {
        return conversationHistory;
    }

    public void setConversationHistory(List<String> conversationHistory) {
        this.conversationHistory = conversationHistory;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }
}


