package dev.rag.ragassistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Service for analyzing query intent and providing consistent multilingual query processing
 */
@Service
public class QueryIntentService {
    
    private static final Logger logger = LoggerFactory.getLogger(QueryIntentService.class);
    
    /**
     * Get all intent mappings for query classification
     */
    public Map<String, Object> getAllIntentMappings() {
        logger.info("Retrieving all query intent mappings");
        
        Map<String, Object> intentMappings = new HashMap<>();
        
        // HR Category Mappings
        Map<String, List<String>> hrCategories = new HashMap<>();
        hrCategories.put("salary_compensation", Arrays.asList(
            "salary", "pay", "wage", "compensation", "bonus", "raise", "payroll", 
            "lön", "lønn", "palkka", "kompensation", "bonus", "löneförhöjning"
        ));
        
        hrCategories.put("benefits", Arrays.asList(
            "benefits", "pension", "insurance", "health", "vacation", "holiday",
            "subscription", "tv", "discount", "employee benefit", "perk", "allowance",
            "health insurance", "medical", "therapy", "physical therapy", "coverage", "healthcare",
            "treatment", "doctor", "hospital", "clinic", "physiotherapy", "rehabilitation",
            "förmåner", "pensjon", "forsikring", "helse", "ferie", "semester", "prenumeration", "rabatt",
            "hälsoförsäkring", "sjukförsäkring", "medicinsk", "terapi", "fysioterapi", "behandling",
            "etuudet", "eläke", "vakuutus", "terveys", "loma", "tilaus", "alennus",
            "terveysvakuutus", "lääketieteellinen", "hoito", "fysioterapia", "kuntoutus"
        ));
        
        hrCategories.put("employment", Arrays.asList(
            "contract", "employment", "hiring", "termination", "resignation", "notice",
            "kontrakt", "anställning", "uppsägning", "ansättning", "oppsigelse",
            "työsopimus", "työsuhde", "irtisanominen", "palkkaaminen"
        ));
        
        hrCategories.put("time_off", Arrays.asList(
            "vacation", "holiday", "sick leave", "parental leave", "time off", "absence",
            "semester", "sjukfrånvaro", "föräldraledighet", "ferie", "sykefravær", "foreldrepermisjon",
            "loma", "sairausloma", "vanhempainvapaa", "poissaolo"
        ));
        
        hrCategories.put("training_development", Arrays.asList(
            "training", "course", "development", "learning", "skill", "education",
            "utbildning", "kurs", "utveckling", "lärande", "kompetens", "opplæring",
            "koulutus", "kehitys", "oppiminen", "taito"
        ));
        
        hrCategories.put("policies_procedures", Arrays.asList(
            "policy", "procedure", "rule", "guideline", "handbook", "process",
            "policy", "procedur", "regel", "riktlinje", "handbok", "prosess",
            "käytäntö", "menettely", "sääntö", "ohje", "käsikirja"
        ));
        
        hrCategories.put("workplace_culture", Arrays.asList(
            "culture", "environment", "workplace", "team", "collaboration", "values",
            "kultur", "miljö", "arbetsplats", "team", "samarbete", "värderingar",
            "kulttuuri", "ympäristö", "työpaikka", "tiimi", "yhteistyö", "arvot"
        ));
        
        // Country Mappings
        Map<String, List<String>> countryMappings = new HashMap<>();
        countryMappings.put("Sweden", Arrays.asList("sweden", "swedish", "sverige", "svensk", "se", "sek"));
        countryMappings.put("Norway", Arrays.asList("norway", "norwegian", "norge", "norsk", "no", "nok"));
        countryMappings.put("Denmark", Arrays.asList("denmark", "danish", "danmark", "dansk", "dk", "dkk"));
        countryMappings.put("Finland", Arrays.asList("finland", "finnish", "suomi", "suomalainen", "fi", "eur"));
        countryMappings.put("General", Arrays.asList("general", "global", "international", "company"));
        
        // Priority Mappings (higher priority = more important to answer accurately)
        Map<String, Integer> priorityMappings = new HashMap<>();
        priorityMappings.put("salary_compensation", 10);
        priorityMappings.put("benefits", 9);
        priorityMappings.put("employment", 9);
        priorityMappings.put("time_off", 8);
        priorityMappings.put("policies_procedures", 7);
        priorityMappings.put("training_development", 6);
        priorityMappings.put("workplace_culture", 5);
        
        // Language Detection Patterns
        Map<String, List<String>> languagePatterns = new HashMap<>();
        languagePatterns.put("Swedish", Arrays.asList("är", "och", "det", "att", "en", "av", "för", "till", "med", "på"));
        languagePatterns.put("Norwegian", Arrays.asList("er", "og", "det", "at", "en", "av", "for", "til", "med", "på"));
        languagePatterns.put("Danish", Arrays.asList("er", "og", "det", "at", "en", "af", "for", "til", "med", "på"));
        languagePatterns.put("Finnish", Arrays.asList("on", "ja", "se", "että", "ei", "ole", "kun", "tai", "kuin", "jos"));
        languagePatterns.put("English", Arrays.asList("is", "and", "the", "that", "a", "of", "for", "to", "with", "on"));
        
        // Urgency Indicators
        Map<String, List<String>> urgencyIndicators = new HashMap<>();
        urgencyIndicators.put("high", Arrays.asList(
            "urgent", "emergency", "asap", "immediately", "deadline", "critical",
            "brådskande", "akut", "genast", "omedelbart", "deadline", "kritisk",
            "haster", "øyeblikkelig", "straks", "viktig", "kritisk",
            "kiireellinen", "hätätapaus", "välittömästi", "tärkeä", "kriittinen"
        ));
        urgencyIndicators.put("medium", Arrays.asList(
            "soon", "quick", "fast", "today", "this week",
            "snart", "snabb", "idag", "denna vecka",
            "snart", "raskt", "i dag", "denne uken",
            "pian", "nopea", "tänään", "tällä viikolla"
        ));
        urgencyIndicators.put("low", Arrays.asList(
            "later", "eventually", "when possible", "no rush",
            "senare", "så småningom", "när det passar", "inte bråttom",
            "senere", "etter hvert", "når det passer", "ikke hastverk",
            "myöhemmin", "lopulta", "kun mahdollista", "ei kiire"
        ));
        
        // Build the complete mapping structure
        intentMappings.put("categories", hrCategories);
        intentMappings.put("countries", countryMappings);
        intentMappings.put("priorities", priorityMappings);
        intentMappings.put("languages", languagePatterns);
        intentMappings.put("urgency", urgencyIndicators);
        
        // Metadata
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("version", "1.0");
        metadata.put("last_updated", java.time.Instant.now().toString());
        metadata.put("total_categories", hrCategories.size());
        metadata.put("supported_languages", languagePatterns.keySet());
        metadata.put("supported_countries", countryMappings.keySet());
        
        intentMappings.put("metadata", metadata);
        
        logger.info("Retrieved {} intent categories and {} country mappings", 
                   hrCategories.size(), countryMappings.size());
        
        return intentMappings;
    }
    
    /**
     * Analyze query intent and return classification
     */
    public Map<String, Object> analyzeQuery(String query, String country) {
        logger.debug("Analyzing query intent: '{}' for country: '{}'", query, country);
        
        Map<String, Object> analysis = new HashMap<>();
        String queryLower = query.toLowerCase();
        
        Map<String, Object> intentMappings = getAllIntentMappings();
        
        @SuppressWarnings("unchecked")
        Map<String, List<String>> categories = (Map<String, List<String>>) intentMappings.get("categories");
        
        @SuppressWarnings("unchecked")
        Map<String, List<String>> urgencyIndicators = (Map<String, List<String>>) intentMappings.get("urgency");
        
        @SuppressWarnings("unchecked")
        Map<String, Integer> priorities = (Map<String, Integer>) intentMappings.get("priorities");
        
        // Detect primary category
        String primaryCategory = "general";
        int maxMatches = 0;
        
        for (Map.Entry<String, List<String>> entry : categories.entrySet()) {
            int matches = 0;
            for (String keyword : entry.getValue()) {
                if (queryLower.contains(keyword.toLowerCase())) {
                    matches++;
                }
            }
            if (matches > maxMatches) {
                maxMatches = matches;
                primaryCategory = entry.getKey();
            }
        }
        
        // Detect urgency
        String urgencyLevel = "low";
        for (Map.Entry<String, List<String>> entry : urgencyIndicators.entrySet()) {
            for (String indicator : entry.getValue()) {
                if (queryLower.contains(indicator.toLowerCase())) {
                    urgencyLevel = entry.getKey();
                    break;
                }
            }
            if (!urgencyLevel.equals("low")) break;
        }
        
        // Build analysis result
        analysis.put("primary_category", primaryCategory);
        analysis.put("priority_score", priorities.getOrDefault(primaryCategory, 5));
        analysis.put("urgency_level", urgencyLevel);
        analysis.put("keyword_matches", maxMatches);
        analysis.put("country", country);
        analysis.put("query_length", query.length());
        analysis.put("timestamp", java.time.Instant.now().toString());
        
        return analysis;
    }
}
