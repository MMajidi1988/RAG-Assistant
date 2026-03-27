package dev.rag.ragassistant;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "documents")
public class Document {
    
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    
    @Column(nullable = false, length = 2048)
    private String sourceUrl;
    
    @Column(nullable = false, length = 1000)
    private String title;
    
    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;
    
    @Column(nullable = false, columnDefinition = "TEXT")
    private String embedding; // JSON array of floats stored as text
    
    @Column(nullable = false, length = 100)
    private String country;
    
    @Column(nullable = false, length = 100)
    private String documentType; // "policy", "faq", "procedure", etc.
    
    @Column(nullable = false)
    private LocalDateTime lastUpdated;
    
    @Column(nullable = false)
    private Integer chunkIndex; // For splitting large documents
    
    @Column(nullable = false, length = 500)
    private String checksum; // To detect content changes
    
    @Column(nullable = true, length = 100)
    private String pageReference; // Page number (PDF/Word), sheet name (Excel), or slide number (PowerPoint)
    
    // Constructors
    public Document() {}
    
    public Document(String sourceUrl, String title, String content, String embedding, 
                   String country, String documentType, Integer chunkIndex, String checksum) {
        this.sourceUrl = sourceUrl;
        this.title = title;
        this.content = content;
        this.embedding = embedding;
        this.country = country;
        this.documentType = documentType;
        this.chunkIndex = chunkIndex;
        this.checksum = checksum;
        this.lastUpdated = LocalDateTime.now();
    }
    
    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    
    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }
    
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    
    public String getEmbedding() { return embedding; }
    public void setEmbedding(String embedding) { this.embedding = embedding; }
    
    public String getCountry() { return country; }
    public void setCountry(String country) { this.country = country; }
    
    public String getDocumentType() { return documentType; }
    public void setDocumentType(String documentType) { this.documentType = documentType; }
    
    public LocalDateTime getLastUpdated() { return lastUpdated; }
    public void setLastUpdated(LocalDateTime lastUpdated) { this.lastUpdated = lastUpdated; }
    
    public Integer getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(Integer chunkIndex) { this.chunkIndex = chunkIndex; }
    
    public String getChecksum() { return checksum; }
    public void setChecksum(String checksum) { this.checksum = checksum; }
    
    public String getPageReference() { return pageReference; }
    public void setPageReference(String pageReference) { this.pageReference = pageReference; }
    
    // Equals and HashCode methods for proper Set operations
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        
        Document document = (Document) o;
        
        // Use sourceUrl and chunkIndex as unique identifiers
        if (sourceUrl != null ? !sourceUrl.equals(document.sourceUrl) : document.sourceUrl != null) return false;
        return chunkIndex != null ? chunkIndex.equals(document.chunkIndex) : document.chunkIndex == null;
    }
    
    @Override
    public int hashCode() {
        int result = sourceUrl != null ? sourceUrl.hashCode() : 0;
        result = 31 * result + (chunkIndex != null ? chunkIndex.hashCode() : 0);
        return result;
    }
    
    @Override
    public String toString() {
        return "Document{" +
                "id=" + id +
                ", title='" + title + '\'' +
                ", country='" + country + '\'' +
                ", chunkIndex=" + chunkIndex +
                ", sourceUrl='" + sourceUrl + '\'' +
                '}';
    }
} 