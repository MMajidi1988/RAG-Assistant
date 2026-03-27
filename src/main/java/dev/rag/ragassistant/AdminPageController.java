package dev.rag.ragassistant;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/admin")
public class AdminPageController {

    @GetMapping("")
    public String adminHome() {
        return "admin";
    }

    @GetMapping("/documents")
    public String documentsPage() {
        return "documents";
    }

    @GetMapping("/manual-knowledge")
    public String manualKnowledgePage() {
        return "manual-knowledge";
    }
}



