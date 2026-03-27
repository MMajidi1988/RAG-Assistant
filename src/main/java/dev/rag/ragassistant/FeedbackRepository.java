package dev.rag.ragassistant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface FeedbackRepository extends JpaRepository<Feedback, Long> {
    long countByRating(String rating);
    long countByRatingIgnoreCase(String rating);
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(f) FROM Feedback f WHERE LOWER(f.rating) IN :ratings")
    long countByRatingInLower(@org.springframework.data.repository.query.Param("ratings") java.util.Collection<String> ratings);
    java.util.List<Feedback> findTop20ByOrderByTimestampDesc();
    java.util.List<Feedback> findByConversationIdInOrderByTimestampDesc(java.util.Collection<Long> conversationIds);
}