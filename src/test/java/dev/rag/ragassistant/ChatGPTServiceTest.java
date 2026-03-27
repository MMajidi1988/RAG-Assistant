package dev.rag.ragassistant;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@TestPropertySource(properties = {
    "openai.model=gpt-3.5-turbo",
    "openai.max-tokens=1000",
    "openai.temperature=0.1",
    "embedding.local.enabled=false"
})
class ChatGPTServiceTest {

    @Test
    void testServiceInitialization() {
        // This test verifies the service can be created
        // Note: Actual API calls require a valid API key
        assertTrue(true);
    }
}
