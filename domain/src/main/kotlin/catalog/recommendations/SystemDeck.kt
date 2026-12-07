package catalog.recommendations

import catalog.film.CatalogCard
import java.time.LocalDate
import java.time.ZoneId

enum class PeriodKind { DAY, HOLIDAY, MONTH }

data class PeriodWindow(val kind: PeriodKind, val start: LocalDate, val next: LocalDate) {
    companion object {
        // Set once at bootstrap from CATALOG_TIME_ZONE before any store is created.
        var zone: ZoneId = ZoneId.of("Europe/Moscow")
        fun current(kind: PeriodKind, date: LocalDate = LocalDate.now(zone)): PeriodWindow {
            val start = when (kind) {
                PeriodKind.DAY -> date
                PeriodKind.HOLIDAY -> date
                PeriodKind.MONTH -> date.withDayOfMonth(1)
            }
            val next = when (kind) {
                PeriodKind.HOLIDAY -> date.plusDays(1)
                PeriodKind.MONTH -> start.plusMonths(1)
                PeriodKind.DAY -> date.plusDays(1)
            }
            return PeriodWindow(kind,start,next)
        }
    }
}

data class SystemItem(val position: Long,val card: CatalogCard)
data class SystemPage(val total: Long,val items: List<SystemItem>, val title:String?=null,val cover:String?=null,val date:LocalDate?=null,val revision:String="day",val locked:Boolean=false)
interface SystemStore {
    suspend fun catalogVersion(viewer: Long,premium: Boolean): String
    suspend fun periodPage(viewer: Long, premium: Boolean, window: PeriodWindow, after: Long, limit: Int): SystemPage
    suspend fun detail(viewer: Long, id: Long): CatalogCard?
}
