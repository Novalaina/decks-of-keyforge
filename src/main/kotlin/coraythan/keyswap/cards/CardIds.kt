package coraythan.keyswap.cards

import coraythan.keyswap.House
import coraythan.keyswap.cards.extrainfo.CardNumberSetPairOld
import coraythan.keyswap.expansions.Expansion
import coraythan.keyswap.generatets.GenerateTs

data class CardIds(
    val cardIds: Map<House, List<CardNumberSetPairOld>>
) {
    companion object {
        fun fromCards(cards: List<Pair<House, CardNumberSetPairOld>>): CardIds =
            CardIds(cards.groupBy({ it.first }, { it.second }))
    }
}

@GenerateTs
data class CardNumberSetPair(
    val expansion: Expansion,
    val cardNumber: String,
)
