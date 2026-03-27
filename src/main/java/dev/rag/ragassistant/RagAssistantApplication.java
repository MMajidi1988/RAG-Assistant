package dev.rag.ragassistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Properties;

@SpringBootApplication
@EnableCaching
public class RagAssistantApplication {

	public static void main(String[] args) {
		SpringApplication app = new SpringApplication(RagAssistantApplication.class);
		
		// Add initializer to load application-local.properties with proper priority
		app.addInitializers(new ApplicationContextInitializer<ConfigurableApplicationContext>() {
			@Override
			public void initialize(ConfigurableApplicationContext applicationContext) {
				ConfigurableEnvironment environment = applicationContext.getEnvironment();
				try {
					ClassPathResource resource = new ClassPathResource("application-local.properties");
					if (resource.exists()) {
						Properties props = new Properties();
						try (var inputStream = resource.getInputStream()) {
							props.load(inputStream);
						}
						// Add as a property source with higher priority than application.yml
						// but lower than environment variables
						PropertiesPropertySource propertySource = new PropertiesPropertySource(
							"application-local", props);
						// Insert after system environment but before application config files
						// This gives it priority over application.yml but not over env vars
						if (environment.getPropertySources().contains("systemEnvironment")) {
							environment.getPropertySources().addAfter("systemEnvironment", propertySource);
						} else {
							// Fallback: add before application config
							environment.getPropertySources().addFirst(propertySource);
						}
						System.out.println("✅ Loaded application-local.properties with " + props.size() + " properties");
					} else {
						System.out.println("ℹ️  application-local.properties not found, using defaults and environment variables");
					}
				} catch (IOException e) {
					System.out.println("ℹ️  Could not load application-local.properties: " + e.getMessage());
				}
			}
		});
		
		app.run(args);
	}

}
