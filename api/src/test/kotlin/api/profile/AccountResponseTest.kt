package api.profile

import catalog.auth.Account
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class AccountResponseTest {
    @Test
    fun activeDaysArePartOfEveryAccountResponse() {
        val account = Account(1, "rex", premium = false, passwordProtected = false, streakDays = 2,
            activeDays = listOf("2026-12-01", "2026-12-07"), totalDays = 9)
        val json = Json.parseToJsonElement(Json.encodeToString(AccountResponse.serializer(), account.response())).jsonObject
        assertEquals(listOf("2026-12-01", "2026-12-07"), json.getValue("activeDays").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(2, json.getValue("streakDays").jsonPrimitive.int)
        assertEquals(9, json.getValue("totalDays").jsonPrimitive.int)

        val empty = Json.parseToJsonElement(Json.encodeToString(AccountResponse.serializer(), account.copy(activeDays = emptyList()).response())).jsonObject
        assertEquals(emptyList(), empty.getValue("activeDays").jsonArray.map { it.jsonPrimitive.content })
    }
}
