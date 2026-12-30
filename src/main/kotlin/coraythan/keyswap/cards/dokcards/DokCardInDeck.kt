package coraythan.keyswap.cards.dokcards

import com.fasterxml.jackson.annotation.JsonIgnore
import coraythan.keyswap.House
import coraythan.keyswap.cards.Rarity
import coraythan.keyswap.cards.extrainfo.ExtraCardInfo
import coraythan.keyswap.decks.models.GenericDeck
import coraythan.keyswap.decks.models.SimpleCard
import coraythan.keyswap.decks.models.TokenInfo
import coraythan.keyswap.expansions.Expansion
import coraythan.keyswap.generatets.GenerateTs
import coraythan.keyswap.generatets.TsIgnore

@GenerateTs
data class DokCardInDeck(

    val card: DokCard,
    val extraCardInfo: ExtraCardInfo,
    val house: House,
    val rarity: Rarity,
    val maverick: Boolean = false,
    val anomaly: Boolean = false,
    val legacy: Boolean = false,
    val bonusAember: Int = 0,
    val bonusCapture: Int = 0,
    val bonusDamage: Int = 0,
    val bonusDraw: Int = 0,
    val bonusDiscard: Int = 0,
    val bonusPower: Int = 0,
    val bonusHouses: Set<House> = emptySet(),
    @TsIgnore
    @get:JsonIgnore
    val sort: Int? = null,
) : Comparable<DokCardInDeck> {
    constructor(deck: GenericDeck, card: ExtraCardInfo, cardHouse: House, cardExpansion: Expansion, sort: Int?) : this(
        card = card.dokCard,
        extraCardInfo = card,
        house = cardHouse,
        rarity = card.dokCard.expansions.firstOrNull { it.expansion == cardExpansion }?.rarity ?: Rarity.Common,
        anomaly = cardExpansion === Expansion.ANOMALY_EXPANSION,
        maverick = card.dokCard.houses.isNotEmpty() && !card.dokCard.houses.contains(
            cardHouse
        ),
        legacy = deck.expansionEnum != cardExpansion && card.dokCard.expansions.none { it.expansion == deck.expansionEnum },
        sort = sort,
    )

    override fun compareTo(other: DokCardInDeck): Int {
        if (house != other.house) return house.compareTo(other.house)
        if (house == House.Prophecy) {
            println("Comparing prophecy cards: ${this.card.cardTitle} with sort $sort vs ${other.card.cardTitle} with sort ${other.sort}")
            val bySort = nullsLast<Int>().compare(sort, other.sort)
            if (bySort != 0) return bySort
        }
        if (card.cardType != other.card.cardType) return card.cardType.compareTo(other.card.cardType)
        return card.cardTitle.compareTo(other.card.cardTitle)
    }

    @TsIgnore
    val allHouses: Set<House> = setOf(
        house,
    ).plus(bonusHouses)

    val pipEnhanced: Boolean
        get() = bonusAember > 0 || bonusCapture > 0 || bonusDamage > 0 || bonusDraw > 0 || bonusDiscard > 0 || bonusPower > 0

    val enhanced: Boolean
        get() = bonusAember > 0 || bonusCapture > 0 || bonusDamage > 0 || bonusDraw > 0 || bonusDiscard > 0
                || bonusPower > 0 || bonusHouses.isNotEmpty()

    val totalAmber: Int
        get() = this.bonusAember + this.card.amber
    val totalPower: Int
        get() = this.bonusPower + this.card.power

    fun toTokenInfo() = TokenInfo(
        name = card.cardTitle,
        nameUrl = cardUrlFull(card.cardTitle, house),
        house = house,
    )

    fun toSimpleCard(house: House): SimpleCard {
        val imageHouse = if (maverick) {
            card.houses.firstOrNull() ?: house
        } else {
            house
        }
        return SimpleCard(
            cardTitle = card.cardTitle,
            cardTitleUrl = cardUrlFull(card.cardTitle, imageHouse, anomaly),
            rarity = rarity,
            maverick = maverick,
            anomaly = anomaly,
            enhanced = enhanced,
            legacy = legacy,
            bonusDraw = bonusDraw,
            bonusCapture = bonusCapture,
            bonusAember = bonusAember,
            bonusDamage = bonusDamage,
            bonusDiscard = bonusDiscard,
            bonusPower = bonusPower,
            bonusHouses = bonusHouses,
        )
    }

}
