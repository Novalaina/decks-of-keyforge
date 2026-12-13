ALTER TABLE import_skipped_deck
    RENAME TO import_refresh_deck_id;

ALTER TABLE import_refresh_deck_id
    ADD COLUMN processing_failed BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE import_refresh_deck_id
    ADD COLUMN processing_failed_reason TEXT;

ALTER TABLE import_refresh_deck_id
    DROP CONSTRAINT import_skipped_deck_pkey,
    DROP CONSTRAINT import_skipped_deck_deck_keyforge_id_uk,
    DROP COLUMN id,
    ADD PRIMARY KEY (deck_keyforge_id);

CREATE INDEX import_refresh_deck_id_processing_failed_idx ON import_refresh_deck_id (processing_failed);
