package database.recommendations

import database.jdbc.exec
import database.jdbc.read
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import kotlin.math.roundToInt
import kotlin.random.Random

internal data class DeckWindow(
    val starts: Instant,
    val members: List<Long>,
    val paid: Boolean,
    val onboarding: Boolean,
    val rewardAvailable: Boolean = false,
)

private const val FREE_DECK = 20
private const val PAID_DECK = 25
private const val TRAINING_DECK = 10

private data class SavedDeck(val starts: Instant, val members: List<Long>, val training: Boolean, val adUnlock: Boolean)

private fun ResultSet.tasteCard() = EveningCard(
    getLong("id"), getObject("poiskkino_id") as Long?, words("genres"), words("actors"), directorSet(),
    getObject("release_year") as Int?, "", getDouble("rating_kp"), getLong("votes_kp"), 0
)

// Правила окна: фиксированный состав до исчерпания, учебная колода только по явному open.
// Таймера ожидания больше нет: free открывает следующую колоду за rewarded-рекламу (ad_unlock),
// premium пополняет колоду мгновенно, пока кандидаты не закончатся.
internal fun Connection.personalDeckWindow(viewer: Long, open: Boolean, random: Random): DeckWindow {
    val (paid, now) = read("SELECT premium, clock_timestamp() FROM public.accounts WHERE id=? FOR UPDATE", viewer) {
        it.getBoolean(1) to it.getTimestamp(2).toInstant()
    }.single()
    val deck = read(
        "SELECT starts,members,training,ad_unlock FROM public.personal_decks " +
            "WHERE account_id=? AND catalog=current_schema() AND premium=?", viewer, paid
    ) { row ->
        SavedDeck(
            row.getTimestamp("starts").toInstant(),
            (row.getArray("members").array as Array<*>).map { (it as Number).toLong() },
            row.getBoolean("training"),
            row.getBoolean("ad_unlock"),
        )
    }.singleOrNull()

    val members = deck?.members.orEmpty()
    val cardsLeft = members.isNotEmpty() &&
        read("SELECT public.personal_cards_left(?,?,?)", viewer, members.toTypedArray(), paid) { it.getBoolean(1) }.single()
    if (cardsLeft) {
        return DeckWindow(deck!!.starts, members, paid, deck.training)
    }
    return rebuildDeck(viewer, paid, open, random, now, deck, exhaustedPrevious = members.isNotEmpty())
}

private fun Connection.rebuildDeck(
    viewer: Long, paid: Boolean, open: Boolean, random: Random, now: Instant,
    deck: SavedDeck?, exhaustedPrevious: Boolean,
): DeckWindow {
    val fresh = read("SELECT NOT EXISTS(SELECT 1 FROM film_library WHERE account_id=? AND positive)", viewer) {
        it.getBoolean(1)
    }.single()
    val members: List<Long>
    val training: Boolean
    if (fresh) {
        // Reading the starter deck is not a taste signal: without an explicit open it stays hidden.
        // Учебные колоды рекламной блокировкой не облагаются.
        if (!open) return DeckWindow(Instant.EPOCH, emptyList(), paid, anyCandidate(viewer, paid))
        members = trainingSelection(tasteCandidates(viewer, paid), random)
        training = members.isNotEmpty()
    } else {
        if (!paid && exhaustedPrevious && !(deck?.adUnlock ?: false)) {
            // Колода исчерпана, реклама не просмотрена: состав не пересобирается.
            // Undo решения вернёт cardsLeft и снова откроет эти же карточки.
            return DeckWindow(deck!!.starts, deck.members, paid, false, anyCandidate(viewer, paid))
        }
        members = tasteSelection(tasteCandidates(viewer, paid), tasteOpinions(viewer), if (paid) PAID_DECK else FREE_DECK, random)
        training = false
    }
    val starts = if (members.isNotEmpty()) now else Instant.EPOCH
    // Рекламный кредит сгорает, только если колода действительно выдала карточки.
    val unlockLeft = (deck?.adUnlock ?: false) && members.isEmpty()
    if (members.isNotEmpty() || deck != null) {
        exec(
            """INSERT INTO public.personal_decks(account_id,catalog,premium,starts,members,refresh_at,training,ad_unlock)
               VALUES(?,current_schema(),?,?,?,NULL,?,?)
               ON CONFLICT ON CONSTRAINT personal_decks_pkey DO UPDATE
               SET starts=excluded.starts,members=excluded.members,refresh_at=NULL,training=excluded.training,ad_unlock=excluded.ad_unlock""",
            viewer, paid, Timestamp.from(starts), members.toTypedArray(), training, unlockLeft
        )
    }
    return DeckWindow(starts, members, paid, training)
}

private fun Connection.anyCandidate(viewer: Long, paid: Boolean): Boolean = read(
    """SELECT 1 FROM films f WHERE coalesce(f.poiskkino_id,-f.id) NOT IN (
           SELECT coalesce(chosen.poiskkino_id,-chosen.id) FROM film_library l
           JOIN films chosen ON chosen.id=l.film_id WHERE l.account_id=?
       ) AND EXISTS (
           SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
           WHERE pf.film_id=f.id AND (NOT p.premium OR ?)) LIMIT 1""", viewer, paid
) { true }.isNotEmpty()

// Разблокировка следующей free-колоды после rewarded-рекламы. Идемпотентно: флаг просто взводится.
internal fun Connection.unlockDeckReward(viewer: Long) {
    exec(
        "UPDATE public.personal_decks SET ad_unlock=true " +
            "WHERE account_id=? AND catalog=current_schema() AND NOT premium AND cardinality(members)>0", viewer
    )
}

private fun Connection.tasteCandidates(viewer: Long, paid: Boolean): List<EveningCard> = read(
    """SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id)) f.id,f.poiskkino_id,f.genres,f.actors,f.director,
           f.release_year,f.rating_kp,f.votes_kp
       FROM films f
       WHERE coalesce(f.poiskkino_id,-f.id) NOT IN (
           SELECT coalesce(chosen.poiskkino_id,-chosen.id) FROM film_library l
           JOIN films chosen ON chosen.id=l.film_id WHERE l.account_id=?
       ) AND EXISTS (
           SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
           WHERE pf.film_id=f.id AND (NOT p.premium OR ?))
       ORDER BY coalesce(f.poiskkino_id,-f.id),f.id""", viewer, paid
) { it.tasteCard() }

private fun Connection.tasteOpinions(viewer: Long): List<Opinion> = read(
    """SELECT f.id,f.poiskkino_id,f.genres,f.actors,f.director,f.release_year,
           CASE WHEN r.rating <> 6 THEN (r.rating-6)*0.625
                WHEN l.status='WONT_WATCH' THEN -1 WHEN l.status='LATER' THEN 0.35
                WHEN l.positive OR l.status='WILL_WATCH' THEN 1 ELSE 0 END signal
       FROM (SELECT film_id,status,positive FROM film_library WHERE account_id=?) l
       FULL JOIN (SELECT film_id,rating FROM film_ratings WHERE account_id=?) r USING(film_id)
       JOIN films f ON f.id=coalesce(l.film_id,r.film_id)""", viewer, viewer
) { row ->
    Opinion(
        EveningCard(
            row.getLong("id"), row.getObject("poiskkino_id") as Long?, row.words("genres"), row.words("actors"),
            row.directorSet(), row.getObject("release_year") as Int?, "", 0.0, 0, 0
        ),
        row.getDouble("signal"),
    )
}.filter { it.signal != 0.0 }.distinctBy { it.card.key }

// Учебная колода: случайные, но качественные и по возможности разные по жанрам карточки,
// чтобы первые свайпы быстрее раскрывали вкус.
internal fun trainingSelection(cards: List<EveningCard>, random: Random): List<Long> {
    val pool = cards.distinctBy { it.key }.toMutableList()
    val picked = mutableListOf<EveningCard>()
    while (picked.size < TRAINING_DECK && pool.isNotEmpty()) {
        val best = pool.maxByOrNull { card ->
            0.5 * quality(card) + 0.5 * random.nextDouble() -
                0.3 * (picked.maxOfOrNull { similarity(card, it) } ?: 0.0)
        }!!
        pool.remove(best)
        picked += best
    }
    return picked.map { it.id }
}

// Обычная колода: ~20% слотов исследования (случайные лидеры качества — против пузыря жанров),
// остальные — вкус (сходство с мнениями) + качество + шум, с MMR-штрафом за похожесть на уже выбранные.
internal fun tasteSelection(cards: List<EveningCard>, opinions: List<Opinion>, size: Int, random: Random): List<Long> {
    val pool = cards.distinctBy { it.key }.toMutableList()
    if (pool.isEmpty() || size <= 0) return emptyList()
    val explore = (size * 0.2).roundToInt().coerceAtMost(pool.size)
    val picked = pool.sortedByDescending { quality(it) + 0.15 * random.nextDouble() }.take(explore).toMutableList()
    pool.removeAll(picked.toSet())
    val taste = pool.associate { it.key to preference(it, opinions).first }
    while (picked.size < size && pool.isNotEmpty()) {
        val best = pool.maxByOrNull { card ->
            0.65 * taste.getValue(card.key) + 0.20 * quality(card) + 0.15 * random.nextDouble() -
                0.5 * (picked.maxOfOrNull { similarity(card, it) } ?: 0.0)
        }!!
        pool.remove(best)
        picked += best
    }
    return picked.map { it.id }
}
