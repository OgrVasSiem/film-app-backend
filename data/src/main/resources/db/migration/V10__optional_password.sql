ALTER TABLE accounts ALTER COLUMN password_hash DROP NOT NULL;
ALTER TABLE accounts ADD CONSTRAINT premium_requires_password CHECK (NOT premium OR password_hash IS NOT NULL);
CREATE SEQUENCE dinosaur_login_number START WITH 10000;
