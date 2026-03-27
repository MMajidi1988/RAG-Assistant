-- RAG Assistant database schema — text-embedding-3-large + gpt-4o
-- This script creates all necessary tables for the optimized HR chatbot system
-- Designed for high-quality embeddings and efficient vector search

-- Enable the vector extension for PostgreSQL (required for embeddings)
CREATE EXTENSION IF NOT EXISTS vector;

-- Create documents table to store document chunks and embeddings
CREATE TABLE IF NOT EXISTS documents (
    id BIGSERIAL PRIMARY KEY,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    source_url TEXT,
    country TEXT,
    document_type TEXT,
    chunk_number INTEGER,
    total_chunks INTEGER,
    checksum TEXT,
    embedding TEXT, -- OpenAI text-embedding-3-large (3072 dimensions) stored as JSON
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    file_size BIGINT,
    file_path TEXT,
    page_reference VARCHAR(100) NULL,
    processing_status TEXT DEFAULT 'processed'
);

COMMENT ON COLUMN documents.page_reference IS
    'Page number (PDF/Word), sheet name (Excel), or slide number (PowerPoint) for direct document navigation';

CREATE INDEX IF NOT EXISTS idx_documents_page_reference
ON documents(page_reference)
WHERE page_reference IS NOT NULL;

-- Create conversations table to store chat history
CREATE TABLE IF NOT EXISTS conversations (
    id BIGSERIAL PRIMARY KEY,
    session_id TEXT,
    user_question TEXT NOT NULL,
    ai_response TEXT NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    feedback_rating INTEGER,
    feedback_comment TEXT
);

-- Create feedback table for user ratings
CREATE TABLE IF NOT EXISTS feedback (
    id BIGSERIAL PRIMARY KEY,
    conversation_id BIGINT REFERENCES conversations(id),
    rating INTEGER NOT NULL CHECK (rating >= 1 AND rating <= 5),
    comment TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Create document_processing_log table for tracking ingestion
CREATE TABLE IF NOT EXISTS document_processing_log (
    id BIGSERIAL PRIMARY KEY,
    filename TEXT NOT NULL,
    status TEXT NOT NULL, -- 'processing', 'completed', 'failed'
    chunks_created INTEGER DEFAULT 0,
    error_message TEXT,
    processing_time_ms BIGINT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Create indexes for better performance
CREATE INDEX IF NOT EXISTS idx_documents_country ON documents(country);
CREATE INDEX IF NOT EXISTS idx_documents_type ON documents(document_type);
CREATE INDEX IF NOT EXISTS idx_documents_created_at ON documents(created_at);
CREATE INDEX IF NOT EXISTS idx_conversations_session_id ON conversations(session_id);
CREATE INDEX IF NOT EXISTS idx_conversations_created_at ON conversations(created_at);

-- Create index for embedding existence (JSON storage)
CREATE INDEX IF NOT EXISTS idx_documents_embedding ON documents(embedding) WHERE embedding IS NOT NULL;

-- Add comments for documentation
COMMENT ON TABLE documents IS 'Stores document chunks and their OpenAI embeddings for RAG system';
COMMENT ON TABLE conversations IS 'Stores chat conversation history between users and AI';
COMMENT ON TABLE feedback IS 'Stores user feedback and ratings for AI responses';
COMMENT ON TABLE document_processing_log IS 'Tracks document ingestion and processing status';
COMMENT ON COLUMN documents.embedding IS 'OpenAI text-embedding-3-large embeddings (3072 dimensions) stored as JSON';

-- Create a function to update the updated_at timestamp
CREATE OR REPLACE FUNCTION update_updated_at_column()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ language 'plpgsql';

-- Create triggers to automatically update updated_at
CREATE TRIGGER update_documents_updated_at BEFORE UPDATE ON documents FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();
CREATE TRIGGER update_document_processing_log_updated_at BEFORE UPDATE ON document_processing_log FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Insert initial data for testing
INSERT INTO document_processing_log (filename, status, chunks_created) 
VALUES ('Clean database initialized for text-embedding-3-large + gpt-4o', 'completed', 0)
ON CONFLICT DO NOTHING;



