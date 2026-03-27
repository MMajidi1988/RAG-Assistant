package dev.rag.ragassistant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
public interface DocumentRepository extends JpaRepository<Document, Long> {
    
    // Find documents by country and document type
    List<Document> findByCountryAndDocumentType(String country, String documentType);
    
    // Find documents by country
    List<Document> findByCountry(String country);
    
    // Find all chunks by source URL
    List<Document> findBySourceUrl(String sourceUrl);
    
    // Find by source URL and chunk index (for updates)
    Document findBySourceUrlAndChunkIndex(String sourceUrl, Integer chunkIndex);
    
    // Count chunks by source URL
    @Query("SELECT COUNT(d) FROM Document d WHERE d.sourceUrl = :sourceUrl")
    long countChunksBySourceUrl(@Param("sourceUrl") String sourceUrl);
    
    // Count documents by source URL (for resume embedding)
    long countBySourceUrl(String sourceUrl);
    
    // Delete all chunks for a specific document and return count
    @Modifying
    @Transactional
    long deleteBySourceUrl(String sourceUrl);
    
    // Count documents with embeddings (for monitoring re-embedding progress)
    @Query("SELECT COUNT(d) FROM Document d WHERE d.embedding IS NOT NULL")
    long countByEmbeddingIsNotNull();
    
    // Find documents by document type
    List<Document> findByDocumentType(String documentType);
    
    // Find documents by content containing text (case insensitive)
    List<Document> findByContentContainingIgnoreCase(String content);
    
    // Keyword search for hybrid search - find by content and country
    @Query("SELECT d FROM Document d WHERE LOWER(d.content) LIKE LOWER(CONCAT('%', :keyword, '%')) AND (d.country = :country OR d.country = 'General')")
    List<Document> findByContentContainingAndCountryIn(@Param("keyword") String keyword, @Param("country") String country);
    
    // Full-text keyword search with multiple terms - searches both title and content
    // Documents with matches in title are more relevant than content-only matches
    @Query(value = """
        SELECT d.*, 
            CASE 
                WHEN LOWER(d.title) LIKE LOWER(CONCAT('%', :term1, '%')) THEN 1
                WHEN LOWER(d.title) LIKE LOWER(CONCAT('%', :term2, '%')) THEN 1
                WHEN LOWER(d.title) LIKE LOWER(CONCAT('%', :term3, '%')) THEN 1
                ELSE 2
            END AS title_match_priority
        FROM documents d 
        WHERE (d.country = :country OR d.country = 'General')
        AND (
            LOWER(d.title) LIKE LOWER(CONCAT('%', :term1, '%'))
            OR LOWER(d.content) LIKE LOWER(CONCAT('%', :term1, '%'))
            OR LOWER(d.title) LIKE LOWER(CONCAT('%', :term2, '%'))
            OR LOWER(d.content) LIKE LOWER(CONCAT('%', :term2, '%'))
            OR LOWER(d.title) LIKE LOWER(CONCAT('%', :term3, '%'))
            OR LOWER(d.content) LIKE LOWER(CONCAT('%', :term3, '%'))
        )
        ORDER BY title_match_priority, d.id
        LIMIT 20
        """, nativeQuery = true)
    List<Document> findByKeywordSearch(@Param("country") String country, 
                                       @Param("term1") String term1,
                                       @Param("term2") String term2,
                                       @Param("term3") String term3);
    
    // Find documents by source URL containing pattern
    List<Document> findBySourceUrlContaining(String urlPattern);
    
    // Get documents for similarity calculation (optimized for text-embedding-3-large)
    // For Norway/Sweden/Denmark: returns country-specific + General content
    // For Finland: returns ONLY General content
    @Query(value = """
        SELECT d.* FROM documents d 
        WHERE d.embedding IS NOT NULL 
        AND (
            CASE 
                WHEN :country = 'Finland' THEN d.country = 'General'
                ELSE (d.country = :country OR d.country = 'General')
            END
        )
        """, nativeQuery = true)
    List<Document> findDocumentsForSimilarity(@Param("country") String country);
    
    // Find the most recently updated document to determine last re-embed time
    @Query("SELECT MAX(d.lastUpdated) FROM Document d")
    java.time.LocalDateTime findMostRecentUpdateTime();
    
    // Get unique documents metadata only (no content/embedding to save memory)
    @Query(value = "SELECT DISTINCT source_url, title, document_type, country, last_updated FROM documents ORDER BY last_updated DESC", nativeQuery = true)
    java.util.List<Object[]> findUniqueDocumentsMetadata();

    
}