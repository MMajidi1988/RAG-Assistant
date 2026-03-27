package dev.rag.ragassistant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ConversationRepository extends JpaRepository<Conversation, Long> {
    long countByTimestampAfter(java.time.LocalDateTime timestamp);
    java.util.List<Conversation> findTop20ByOrderByTimestampDesc();
    org.springframework.data.domain.Page<Conversation> findAllByOrderByTimestampDesc(org.springframework.data.domain.Pageable pageable);
}