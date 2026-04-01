package no.skatt.mva;

import no.skatt.mva.application.service.PeriodInitialiser;
import no.skatt.mva.application.service.PeriodInitialiser.HolidayCalendar;
import no.skatt.mva.domain.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for Norwegian MVA filing period and deadline calculation.
 *
 * Expected deadlines are taken from the Skatteetaten filing calendar
 * at https://www.skatteetaten.no/bedrift-og-organisasjon/avgifter/mva/frister/
 */
class PeriodInitialiserTest {

    private PeriodInitialiser initialiser;
    private HolidayCalendar   norway2024;

    @BeforeEach
    void setUp() {
        initialiser = new PeriodInitialiser();
        // Norwegian public holidays 2024 (relevant for deadline calculations)
        norway2024 = date -> Set.of(
                LocalDate.of(2024, 1, 1),   // New Year
                LocalDate.of(2024, 3, 28),  // Maundy Thursday
                LocalDate.of(2024, 3, 29),  // Good Friday
                LocalDate.of(2024, 4, 1),   // Easter Monday
                LocalDate.of(2024, 5, 1),   // Labour Day
                LocalDate.of(2024, 5, 17),  // Constitution Day
                LocalDate.of(2024, 5, 9),   // Ascension Day
                LocalDate.of(2024, 5, 20),  // Whit Monday
                LocalDate.of(2024, 12, 25), // Christmas Day
                LocalDate.of(2024, 12, 26)  // Boxing Day
        ).contains(date);
    }

    // -----------------------------------------------------------------------
    // TWO_MONTHLY — 6 periods per year
    // -----------------------------------------------------------------------

    @Test
    void twoMonthly_generates6Periods() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, norway2024);

        assertThat(periods).hasSize(6);

        // Check period dates
        assertThat(periods.get(0).getDocStartDate()).isEqualTo(LocalDate.of(2024, 1, 1));
        assertThat(periods.get(0).getDocEndDate()).isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(periods.get(1).getDocStartDate()).isEqualTo(LocalDate.of(2024, 3, 1));
        assertThat(periods.get(1).getDocEndDate()).isEqualTo(LocalDate.of(2024, 4, 30));
        assertThat(periods.get(5).getDocStartDate()).isEqualTo(LocalDate.of(2024, 11, 1));
        assertThat(periods.get(5).getDocEndDate()).isEqualTo(LocalDate.of(2024, 12, 31));
    }

    @Test
    void twoMonthly_periodIndices_1to6() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, norway2024);

        for (int i = 0; i < 6; i++) {
            assertThat(periods.get(i).getPeriodIndex()).isEqualTo(i + 1);
        }
    }

    @Test
    void twoMonthly_period1_deadline_endOfMarch_plus10() {
        // Period 1: Jan–Feb, end = Feb 29, deadline = March 31 + 10 = April 10
        // April 10, 2024 is a Wednesday — no rolling needed
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, norway2024);

        LocalDate deadline = periods.get(0).getFilingDeadline();
        // Feb 29 + 1 month = March 31, + 10 = April 10
        // April 10, 2024 is a Wednesday — no adjustment
        assertThat(deadline).isEqualTo(LocalDate.of(2024, 4, 10));
    }

    @Test
    void twoMonthly_augustDeadline_always31() {
        // Period 3: May–Jun, raw deadline would be July 31 + 10 = August 10
        // But August special case = August 31
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, norway2024);

        LocalDate deadline = periods.get(2).getFilingDeadline();
        // June 30 + 1 month = July 31 + 10 = August 10
        // August special case: move to August 31
        assertThat(deadline.getMonthValue()).isEqualTo(8);
        assertThat(deadline.getDayOfMonth()).isEqualTo(31);
    }

    @Test
    void twoMonthly_deadlineRollsForwardPastWeekend() {
        // Create a minimal holiday calendar to test weekend rolling
        HolidayCalendar noHolidays = date -> false;

        // Use 2023 where we can engineer a weekend-landing deadline
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2023, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, noHolidays);

        for (VatPeriod p : periods) {
            // All deadlines must land on a weekday
            assertThat(p.getFilingDeadline().getDayOfWeek().getValue())
                    .as("Period %d deadline should be a weekday", p.getPeriodIndex())
                    .isLessThanOrEqualTo(5);
        }
    }

    // -----------------------------------------------------------------------
    // MONTHLY — 12 periods per year
    // -----------------------------------------------------------------------

    @Test
    void monthly_generates12Periods() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.MONTHLY,
                VatReportType.GENERAL, norway2024);

        assertThat(periods).hasSize(12);
        assertThat(periods.get(0).getDocStartDate()).isEqualTo(LocalDate.of(2024, 1, 1));
        assertThat(periods.get(0).getDocEndDate()).isEqualTo(LocalDate.of(2024, 1, 31));
        assertThat(periods.get(11).getDocStartDate()).isEqualTo(LocalDate.of(2024, 12, 1));
        assertThat(periods.get(11).getDocEndDate()).isEqualTo(LocalDate.of(2024, 12, 31));
    }

    @Test
    void monthly_deadline_endPlus40days() {
        // January: end = Jan 31, + 40 days = March 11
        // March 11, 2024 is a Monday — no rolling needed (Maundy Thursday is March 28)
        HolidayCalendar noHolidays = date -> false;
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.MONTHLY,
                VatReportType.GENERAL, noHolidays);

        LocalDate janDeadline = periods.get(0).getFilingDeadline();
        assertThat(janDeadline).isEqualTo(LocalDate.of(2024, 3, 11));
    }

    // -----------------------------------------------------------------------
    // YEARLY — 1 period
    // -----------------------------------------------------------------------

    @Test
    void yearly_generates1Period() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.YEARLY,
                VatReportType.GENERAL, norway2024);

        assertThat(periods).hasSize(1);
        assertThat(periods.get(0).getDocStartDate()).isEqualTo(LocalDate.of(2024, 1, 1));
        assertThat(periods.get(0).getDocEndDate()).isEqualTo(LocalDate.of(2024, 12, 31));
    }

    @Test
    void yearly_general_deadline_march10_followingYear() {
        HolidayCalendar noHolidays = date -> false;
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.YEARLY,
                VatReportType.GENERAL, noHolidays);

        // General: March 10 of following year
        LocalDate deadline = periods.get(0).getFilingDeadline();
        assertThat(deadline.getYear()).isEqualTo(2025);
        assertThat(deadline.getMonthValue()).isEqualTo(3);
        // March 10, 2025 is a Monday — no rolling
        assertThat(deadline.getDayOfMonth()).isEqualTo(10);
    }

    @Test
    void yearly_fishing_deadline_april10_followingYear() {
        HolidayCalendar noHolidays = date -> false;
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.YEARLY,
                VatReportType.FISHING_AND_HUNTING, noHolidays);

        LocalDate deadline = periods.get(0).getFilingDeadline();
        assertThat(deadline.getYear()).isEqualTo(2025);
        assertThat(deadline.getMonthValue()).isEqualTo(4);
    }

    // -----------------------------------------------------------------------
    // State and ID
    // -----------------------------------------------------------------------

    @Test
    void allPeriods_initiallyInINITState() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.TWO_MONTHLY,
                VatReportType.GENERAL, norway2024);

        periods.forEach(p ->
                assertThat(p.getFilingState()).isEqualTo(FilingState.INIT));
    }

    @Test
    void allPeriods_haveUniqueIds() {
        List<VatPeriod> periods = initialiser.initialisePeriods(
                "912345678", 2024, ReportingFrequency.MONTHLY,
                VatReportType.GENERAL, norway2024);

        long distinctIds = periods.stream()
                .map(VatPeriod::getPeriodId)
                .distinct()
                .count();
        assertThat(distinctIds).isEqualTo(12);
    }
}
