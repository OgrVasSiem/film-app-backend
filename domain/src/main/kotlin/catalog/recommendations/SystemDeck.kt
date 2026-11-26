package catalog.recommendations

import catalog.film.CatalogCard
import java.time.LocalDate
import java.time.ZoneId

enum class PeriodKind { DAY, WEEK, MONTH }

data class PeriodWindow(val kind: PeriodKind, val start: LocalDate, val next: LocalDate) {
    companion object {
        val zone: ZoneId = ZoneId.of(System.getenv("CATALOG_TIME_ZONE") ?: "Europe/Moscow")
        fun current(kind: PeriodKind, date: LocalDate = LocalDate.now(zone)): PeriodWindow {
            val start = when (kind) {
                PeriodKind.DAY -> date
                PeriodKind.WEEK -> date.with(java.time.DayOfWeek.MONDAY)
                PeriodKind.MONTH -> date.withDayOfMonth(1)
            }
            val next = when (kind) {
                PeriodKind.WEEK -> start.plusWeeks(1)
                PeriodKind.MONTH -> start.plusMonths(1)
                PeriodKind.DAY -> date.plusDays(1)
            }
            return PeriodWindow(kind,start,next)
        }
    }
}

data class SystemItem(val position: Long,val card: CatalogCard)
data class SystemPage(val total: Long,val items: List<SystemItem>)
interface SystemStore {
    suspend fun catalogVersion(viewer: Long,premium: Boolean): String
    suspend fun periodPage(viewer: Long, premium: Boolean, window: PeriodWindow, after: Long, limit: Int): SystemPage
    suspend fun detail(viewer: Long, id: Long): CatalogCard?
}
