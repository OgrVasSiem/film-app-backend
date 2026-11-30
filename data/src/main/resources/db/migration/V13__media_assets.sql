CREATE TABLE IF NOT EXISTS public.media_assets (
    path text PRIMARY KEY,
    mime_type text NOT NULL CHECK (mime_type IN ('image/jpeg','image/png','image/webp')),
    data bytea NOT NULL CHECK (octet_length(data)>0)
);
