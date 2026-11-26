import catalog.recommendations.*
import java.time.LocalDate
import kotlin.test.*

class PeriodWindowTest {
    @Test fun calendarBoundaries() {
        val end = LocalDate.parse("2023-12-31")
        for(kind in PeriodKind.entries) {
            assertEquals(end.plusDays(1),PeriodWindow.current(kind,end).next)
            assertEquals(end.plusDays(1),PeriodWindow.current(kind,end.plusDays(1)).start)
        }
        assertEquals(LocalDate.parse("2024-03-01"),PeriodWindow.current(PeriodKind.MONTH,LocalDate.parse("2024-02-29")).next)
        assertEquals(LocalDate.parse("2023-12-25"),PeriodWindow.current(PeriodKind.WEEK,end).start)
    }
}
