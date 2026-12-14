-- Server-managed order of the catalog showcase sections (FOR_YOU, SINGLE, DAY, HOLIDAY, MONTH, EDITORIAL).
-- Missing keys keep their built-in order after the configured ones.
CREATE TABLE public.section_order (
    content_type text NOT NULL CHECK (content_type IN ('films','series')),
    key text NOT NULL CHECK (key IN ('FOR_YOU','SINGLE','DAY','HOLIDAY','MONTH','EDITORIAL')),
    position integer NOT NULL,
    PRIMARY KEY (content_type, key)
);
