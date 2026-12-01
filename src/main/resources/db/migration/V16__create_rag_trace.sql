CREATE TABLE rag_trace (
    assistant_message_id BIGINT PRIMARY KEY REFERENCES chat_message(id) ON DELETE CASCADE,
    trace JSONB NOT NULL CHECK (jsonb_typeof(trace) = 'object')
);
