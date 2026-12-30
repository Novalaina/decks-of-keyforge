CREATE TABLE IF NOT EXISTS data_export
(
    id          UUID         NOT NULL,
    object_key  VARCHAR(500) NOT NULL,
    created     TIMESTAMP    NOT NULL,
    sas_version INT4         NOT NULL,
    deck_count  INT8         NOT NULL,
    card_count  INT4         NOT NULL,
    size_bytes  INT8         NOT NULL,

    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS data_export_created_idx ON data_export (created DESC);

ALTER TABLE key_user
    ADD COLUMN data_export_link           TEXT,
    ADD COLUMN data_export_link_generated TIMESTAMP,
    ADD COLUMN data_export_link_export_id UUID;
