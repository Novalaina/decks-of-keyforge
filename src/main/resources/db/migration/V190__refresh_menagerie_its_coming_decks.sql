ALTER TABLE import_refresh_deck_id
    ADD COLUMN refresh_existing BOOLEAN NOT NULL DEFAULT FALSE;

-- Some Menagerie 2024 decks list It's Coming... under its printed card number 305, which it shares with Veylan
-- Analyst, instead of DoK's 999. Queue every deck with a Menagerie 2024 #305 card to be refreshed from the Master Vault.
INSERT INTO import_refresh_deck_id (deck_keyforge_id, refresh_existing)
SELECT d.keyforge_id, TRUE
FROM deck d
WHERE d.card_ids LIKE '%"cardNumber":"305"%'
  AND EXISTS (SELECT 1
              FROM jsonb_each((d.card_ids::jsonb) -> 'cardIds') house_cards,
                   jsonb_array_elements(house_cards.value) card
              WHERE card ->> 'expansion' = '722'
                AND card ->> 'cardNumber' = '305')
ON CONFLICT (deck_keyforge_id) DO UPDATE
    SET refresh_existing         = TRUE,
        processing_failed        = FALSE,
        processing_failed_reason = NULL;
