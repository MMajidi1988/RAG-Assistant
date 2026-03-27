# RAG Assistant

A **retrieval-augmented** Q&A assistant over your documents: optional SharePoint / Microsoft Graph ingestion, OpenAI embeddings + chat, and a web UI. Configure it for HR, IT policies, or any knowledge base you index.

**Before publishing:** If this project ever contained real Azure or API secrets (even in local-only files), rotate those credentials in Azure AD and OpenAI—treat any previously committed values as compromised.

## 📋 Overview

This application can fetch content from SharePoint (or use uploaded files), embed it with OpenAI, and answer questions with source links. Architecture is a single embedding pipeline with a clean codebase.

### Key Features

- **Real-time Content**: Fetches content directly from SharePoint API
- **RAG Technology**: Uses Retrieval-Augmented Generation for accurate responses
- **Source Links**: Returns answers with actual SharePoint page links
- **Admin Panel**: Web-based admin interface for system management
- **Simple Maintenance**: Single endpoint for re-embedding content
- **Clean Architecture**: Simplified codebase without legacy complexity

## 🚀 Quick Start

### Prerequisites

- **Java 21** (see `build.gradle` toolchain; Java 17+ may work if you align the toolchain)
- **PostgreSQL** running locally (or remote) — you must create a database named **`rag_assistant`** (see below)
- **OpenAI API key** (for chat and embeddings)
- Optional: Azure AD + SharePoint if you use Microsoft Graph ingestion

### Installation

1. **Get the project** (clone or unzip) and open a terminal in the project root.

2. **Install and start PostgreSQL**, then **create the database** (the app connects to `jdbc:postgresql://…/rag_assistant` — if that database does not exist, startup fails with `database "rag_assistant" does not exist`).

   ```bash
   # Example (psql), connected as a superuser:
   # CREATE DATABASE rag_assistant;
   ```

   On Windows you can use **pgAdmin**: Databases → right‑click → Create → Database → name `rag_assistant`.

3. **Configure local secrets** — the committed `application.yml` has **no** working DB password or API keys. You **must** add either:

   - **`src/main/resources/application-local.properties`** (recommended): copy from `application-local.example.properties` and fill in real values, **or**
   - **Environment variables** (same information; Spring maps e.g. `DB_URL` → `spring.datasource.url` if you use the env-based style).

   **Minimum for a local run:**

   | Property (in `application-local.properties`) | Purpose |
   |-----------------------------------------------|--------|
   | `spring.datasource.url` | JDBC URL, e.g. `jdbc:postgresql://localhost:5432/rag_assistant` |
   | `spring.datasource.username` / `spring.datasource.password` | PostgreSQL user (e.g. `postgres`) and password |
   | `openai.api.key` | OpenAI API key |
   | `security.admin.username` / `security.admin.password` | Both **non-empty** — Basic Auth for `/admin` and `/api/admin` |

   Optional (SharePoint / Graph): `azure.client-id`, `azure.tenant-id`, `azure.client-secret`, `sharepoint.base-url`, `sharepoint.site-url`.

   > **Note:** The password in your properties file must match the password **stored in PostgreSQL** for that user. Setting a password only in the app does not change the database.

4. **Build** (optional check):

   ```bash
   ./gradlew build
   # Windows: gradlew.bat build
   ```

5. **Run**

   ```bash
   ./gradlew bootRun
   # Windows: .\gradlew.bat bootRun
   ```

   Open `http://localhost:8080` (unless you changed `server.port`).

**If startup fails:** missing or empty `spring.datasource.url` → configure Step 3; `database "rag_assistant" does not exist` → create the database (Step 2); `password authentication failed` → fix PostgreSQL user password or use the same password in `application-local.properties`; OpenAI errors → set `openai.api.key`.

## 📚 API Documentation

### Chat Endpoints

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/chat` | POST | Send a message to the chatbot |

**Example Request:**
```json
{
  "message": "What is the vacation policy?",
  "conversationId": "optional-conversation-id"
}
```

### Admin Endpoints

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/admin/health` | GET | Health check endpoint |
| `/api/admin/sharepoint/test` | GET | Test SharePoint connection |
| `/api/admin/stats` | GET | Get system statistics |
| `/api/admin/documents` | GET | List all embedded documents |
| `/api/admin/re-embed` | POST | Re-embed all content from SharePoint |

**Example: Re-embed all content**
```bash
curl -X POST "http://localhost:8080/api/admin/re-embed"
```

### Web interfaces

Paths are fixed; the **host and port** depend on your environment. By default Spring Boot serves on port **8080** (`server.port` in `application.yml` or the `SERVER_PORT` env var). For a typical local run, open `http://localhost:8080` plus the path below.

| Path | Page |
|------|------|
| `/` | Chat UI |
| `/admin` | Admin home |
| `/admin/documents` | Embedded documents |
| `/admin/manual-knowledge` | Manual knowledge (admin UI) |

In production, use your real origin (for example `https://chat.example.com`) with the same paths, or whatever URL your reverse proxy maps to this app.

## ⚙️ Configuration

### Application Properties

The main configuration is in `src/main/resources/application.yml`:

```yaml
spring:
  datasource:
    url: ${DB_URL}
    username: ${DB_USERNAME}
    password: ${DB_PASSWORD}

security:
  admin:
    username: ${ADMIN_USERNAME}
    password: ${ADMIN_PASSWORD}

azure:
  client-id: ${AZURE_CLIENT_ID}
  tenant-id: ${AZURE_TENANT_ID}
  client-secret: ${AZURE_CLIENT_SECRET}

sharepoint:
  base-url: ${SHAREPOINT_BASE_URL}
  site-url: ${SHAREPOINT_SITE_URL}

openai:
  api:
    key: ${OPENAI_API_KEY}
```

### Database

The application uses **PostgreSQL**. Schema is managed via JPA (`ddl-auto`) and `src/main/resources/db-schema.sql` as reference; there is no committed database password.

## 🏗️ Architecture

### System Components

1. **SharePointService**: Handles all SharePoint API interactions
2. **RAGService**: Manages retrieval and generation of responses
3. **OpenAIEmbeddingService**: Generates embeddings for content chunks
4. **ChatGPTService**: Handles chat completion requests
5. **GuardrailService**: Validates and filters responses
6. **AdminController**: Provides admin API endpoints

### How It Works

1. **Content Fetching**: SharePointService fetches content from SharePoint
2. **Chunking**: Content is split into searchable pieces
3. **Embedding**: Each chunk is converted to an embedding vector
4. **Storage**: Chunks with metadata are stored in the database
5. **Retrieval**: User queries are matched against stored embeddings
6. **Generation**: RAG combines retrieved context with LLM to generate answers
7. **Response**: Answers include source links to original SharePoint pages

## 🧪 Testing

Run the test suite:
```bash
./gradlew test
```

Run specific tests:
```bash
./gradlew test --tests ChatGPTServiceTest
```

## 📝 Development

### Project Structure

```
rag-assistant/
├── src/
│   ├── main/
│   │   ├── java/dev/rag/ragassistant/
│   │   │   ├── AdminController.java
│   │   │   ├── AIService.java
│   │   │   ├── ChatController.java
│   │   │   ├── SharePointService.java
│   │   │   └── ...
│   │   └── resources/
│   │       ├── application.yml
│   │       ├── templates/
│   │       └── static/
│   └── test/
│       └── java/dev/rag/ragassistant/
└── build.gradle
```

### Building

```bash
# Build the project
./gradlew build

# Build without tests
./gradlew build -x test

# Create JAR file
./gradlew bootJar
```

## 🔧 Maintenance

### Re-embedding Content

When SharePoint content is updated, re-embed all content:

```bash
curl -X POST "http://localhost:8080/api/admin/re-embed"
```

This will:
1. Fetch all content from SharePoint
2. Re-chunk the content
3. Generate new embeddings
4. Update the database

### Monitoring

Check system health:
```bash
curl http://localhost:8080/api/admin/health
```

View system statistics:
```bash
curl http://localhost:8080/api/admin/stats
```

## 🧹 Clean checkout (before you `git push`)

- Do **not** commit: `build/`, `.gradle/`, `.idea/`, `bin/`, `application-local.properties`, `sharepoint_tokens.json`, or `.env` files.
- After clone, run `./gradlew clean` (or `gradlew.bat clean` on Windows) to ensure no stale outputs.
- Optional: rename the project folder to `rag-assistant` so it matches Gradle’s `rootProject.name`.

## 🔒 Security

- **Never commit** `sharepoint_tokens.json` or other sensitive files
- Use environment variables for API keys and secrets
- The `.gitignore` file is configured to exclude sensitive data

## 🤝 Contributing

1. Create a feature branch
2. Make your changes
3. Run tests to ensure everything works
4. Submit a pull request

## 📄 License

[Add your license information here]

## 🆘 Support

For issues or questions:
1. Check the admin health endpoint: `GET /api/admin/health`
2. Test SharePoint connection: `GET /api/admin/sharepoint/test`
3. Review system stats: `GET /api/admin/stats`
4. Re-embed if needed: `POST /api/admin/re-embed`

---

**Built with Spring Boot, OpenAI, and SharePoint Integration**