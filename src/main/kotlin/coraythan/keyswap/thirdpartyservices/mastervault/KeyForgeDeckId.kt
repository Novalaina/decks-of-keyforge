package coraythan.keyswap.thirdpartyservices.mastervault

data class KeyForgeExploreDecksResponse(
    val data: List<KeyForgeDeckId>,

    // This always comes back as 50. We can only see the most recent 50 ever.
    // val count: Int
)

/**
 * For requests where we only care about the deck ID.
 */
data class KeyForgeDeckId(
    val id: String
)
