ALTER TABLE alliance_deck
    ADD COLUMN prophecies_deck_id VARCHAR(255);

-- Existing Alliances store the chosen Prophecy source as the final part of their uniqueness key.
UPDATE alliance_deck
SET prophecies_deck_id = substring(houses_unique_id FROM '&[(]propheciesDeckId=([^)]*)[)]$')
WHERE expansion = 886;

CREATE INDEX alliance_deck_prophecies_deck_id_idx ON alliance_deck (prophecies_deck_id)
    WHERE prophecies_deck_id IS NOT NULL;

INSERT INTO import_refresh_deck_id (deck_keyforge_id, refresh_existing)
SELECT keyforge_id, TRUE
FROM deck
WHERE expansion = 886
ON CONFLICT (deck_keyforge_id) DO UPDATE
    SET refresh_existing         = TRUE,
        processing_failed        = FALSE,
        processing_failed_reason = NULL;
