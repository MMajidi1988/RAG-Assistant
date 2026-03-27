package dev.rag.ragassistant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security configuration for the RAG Assistant application.
 * 
 * Security Rules:
 * - Chat endpoints (/api/chat/**) are publicly accessible
 * - Admin endpoints (/api/admin/**) require Basic Authentication
 * - Static resources and health checks are publicly accessible
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Value("${security.admin.username:}")
    private String adminUsername;

    @Value("${security.admin.password:}")
    private String adminPassword;

    @Value("${security.admin.realm:RAG Assistant Admin}")
    private String realmName;

    /**
     * Configure HTTP security rules
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                // Public endpoints - no authentication required
                .requestMatchers("/").permitAll()  // Main chat interface
                .requestMatchers("/api/chat/**").permitAll()
                .requestMatchers("/api/feedback").permitAll()
                .requestMatchers("/test", "/test-conversation").permitAll()  // Test endpoints
                .requestMatchers("/actuator/health").permitAll()
                .requestMatchers("/static/**").permitAll()
                .requestMatchers("/css/**", "/js/**", "/images/**").permitAll()
                
                // Admin endpoints - require authentication
                .requestMatchers("/admin/**").authenticated()
                .requestMatchers("/api/admin/**").authenticated()
                
                // All other requests are denied
                .anyRequest().denyAll()
            )
            .httpBasic(basic -> basic
                .realmName(realmName)
            )
            .csrf(csrf -> csrf.disable()) // Disable CSRF for API endpoints
            .headers(headers -> headers
                .frameOptions().deny() // Prevent clickjacking
            );
        
        return http.build();
    }

    /**
     * Configure user details service with admin credentials from configuration
     */
    @Bean
    public UserDetailsService userDetailsService() {
        String user = adminUsername != null ? adminUsername.trim() : "";
        String pass = adminPassword != null ? adminPassword.trim() : "";
        if (user.isEmpty() || pass.isEmpty()) {
            log.warn("Admin Basic Auth is disabled: set non-empty security.admin.username and security.admin.password (e.g. ADMIN_USERNAME / ADMIN_PASSWORD).");
            return new InMemoryUserDetailsManager();
        }
        UserDetails admin = User.builder()
            .username(user)
            .password(passwordEncoder().encode(pass))
            .roles("ADMIN")
            .build();
        return new InMemoryUserDetailsManager(admin);
    }

    /**
     * Password encoder for secure password storage
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
