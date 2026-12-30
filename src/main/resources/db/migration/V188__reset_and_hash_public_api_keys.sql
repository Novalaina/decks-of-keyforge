ALTER TABLE key_user
    DROP COLUMN api_key,
    ADD COLUMN api_key_hash varchar(64);

CREATE UNIQUE INDEX key_user_api_key_hash_idx ON key_user (api_key_hash)
    WHERE api_key_hash IS NOT NULL;
