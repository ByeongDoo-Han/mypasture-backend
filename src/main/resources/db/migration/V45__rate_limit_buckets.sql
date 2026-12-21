CREATE TABLE rate_limit_buckets (
    bucket_key VARCHAR(200) PRIMARY KEY,
    request_count BIGINT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_rate_limit_buckets_expires_at ON rate_limit_buckets(expires_at);
