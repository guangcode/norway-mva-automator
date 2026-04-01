package no.skatt.mva.application.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.domain.model.*;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * Generates the list of MVA filing periods for a given year.
 *
 * The generated periods match what Skatteetaten expects in the filing calendar.
 * Filing deadlines are calculated according to Norwegian rules:
 *
 * <h3>Deadline rules</h3>
 * <ul>
 *   <li><b>TWO_MONTHLY</b>: end-of-period + 1 month + 10 days, then roll
 *       forward past weekends and public holidays. Exception: period 6
 *       deadline is always in the following year.</li>
 *   <li><b>MONTHLY</b>: end-of-period + 40 days, rolled forward past
 *       weekends and holidays.</li>
 *   <li><b>YEARLY</b>: fixed deadline per report type (general = March 10
 *       of following year, others vary).</li>
 * </ul>
 *
 * The host application is responsible for supplying the Norwegian public
 * holiday calendar via {@link HolidayCalendar}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PeriodInitialiser {

    /**
     * Generate all filing periods for the given year.
     *
     * @param organisationNumber  9-digit org number
     * @param year                calendar year (e.g. 2024)
     * @param frequency           how often this org files
     * @param reportType          which MVA category they fall under
     * @param holidays            Norwegian public holidays for this and the following year
     * @return list of periods, ordered by periodIndex ascending
     */
    public List<VatPeriod> initialisePeriods(String organisationNumber,
                                              int year,
                                              ReportingFrequency frequency,
                                              VatReportType reportType,
                                              HolidayCalendar holidays) {

        return switch (frequency) {
            case YEARLY      -> initYearly(organisationNumber, year, reportType, holidays);
            case TWO_MONTHLY -> initTwoMonthly(organisationNumber, year, reportType, holidays);
            case MONTHLY     -> initMonthly(organisationNumber, year, reportType, holidays);
        };
    }

    // -----------------------------------------------------------------------
    // YEARLY — one period for the entire year
    // -----------------------------------------------------------------------

    private List<VatPeriod> initYearly(String orgNo, int year,
                                        VatReportType reportType, HolidayCalendar holidays) {
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end   = LocalDate.of(year, 12, 31);
        LocalDate deadline = yearlyDeadline(year, reportType, holidays);

        return List.of(buildPeriod(orgNo, year, ReportingFrequency.YEARLY, reportType, 1,
                start, end, deadline));
    }

    /**
     * Yearly deadline by report type (due in January/March of the following year).
     * Source: Skatteetaten.no filing calendar.
     */
    private LocalDate yearlyDeadline(int year, VatReportType reportType, HolidayCalendar holidays) {
        LocalDate raw = switch (reportType) {
            // General businesses: March 10 of the following year
            case GENERAL -> LocalDate.of(year + 1, 3, 10);
            // Primary production / fishing: April 10
            case PRIMARY_PRODUCTION, FISHING_AND_HUNTING -> LocalDate.of(year + 1, 4, 10);
            // Others: February 10
            default -> LocalDate.of(year + 1, 2, 10);
        };
        return rollForwardPastHolidays(raw, holidays);
    }

    // -----------------------------------------------------------------------
    // TWO_MONTHLY — 6 periods
    // -----------------------------------------------------------------------

    private List<VatPeriod> initTwoMonthly(String orgNo, int year,
                                            VatReportType reportType, HolidayCalendar holidays) {
        List<VatPeriod> periods = new ArrayList<>();

        LocalDate start = LocalDate.of(year, 1, 1);

        for (int i = 1; i <= 6; i++) {
            LocalDate end = start.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth());
            LocalDate deadline = twoMonthlyDeadline(end, i, year, holidays);

            periods.add(buildPeriod(orgNo, year, ReportingFrequency.TWO_MONTHLY,
                    reportType, i, start, end, deadline));

            start = start.plusMonths(2);
        }

        return periods;
    }

    /**
     * Two-monthly deadline: last day of period + 1 month + 10 days.
     * Special case: August deadline is always August 31.
     * Roll forward past weekends and holidays.
     */
    private LocalDate twoMonthlyDeadline(LocalDate periodEnd, int periodIndex,
                                          int year, HolidayCalendar holidays) {
        LocalDate raw = periodEnd.plusMonths(1)
                .with(TemporalAdjusters.lastDayOfMonth())
                .plusDays(10);

        // August special case
        if (raw.getMonth() == Month.AUGUST) {
            raw = raw.withDayOfMonth(31);
        }

        // Period 6 deadline falls in the following year
        HolidayCalendar calendarToUse = (periodIndex == 6)
                ? holidays.forYear(year + 1)
                : holidays.forYear(year);

        return rollForwardPastHolidays(raw, calendarToUse);
    }

    // -----------------------------------------------------------------------
    // MONTHLY — 12 periods
    // -----------------------------------------------------------------------

    private List<VatPeriod> initMonthly(String orgNo, int year,
                                         VatReportType reportType, HolidayCalendar holidays) {
        List<VatPeriod> periods = new ArrayList<>();
        LocalDate start = LocalDate.of(year, 1, 1);

        for (int i = 1; i <= 12; i++) {
            LocalDate end = start.with(TemporalAdjusters.lastDayOfMonth());

            // Periods 11 and 12 have deadlines in the following year
            HolidayCalendar calendarToUse = (i > 10)
                    ? holidays.forYear(year + 1)
                    : holidays.forYear(year);

            LocalDate deadline = monthlyDeadline(end, calendarToUse);

            periods.add(buildPeriod(orgNo, year, ReportingFrequency.MONTHLY,
                    reportType, i, start, end, deadline));

            start = start.plusMonths(1);
        }

        return periods;
    }

    /**
     * Monthly deadline: last day of period + 40 days, rolled past holidays.
     */
    private LocalDate monthlyDeadline(LocalDate periodEnd, HolidayCalendar holidays) {
        return rollForwardPastHolidays(periodEnd.plusDays(40), holidays);
    }

    // -----------------------------------------------------------------------
    // Shared helpers
    // -----------------------------------------------------------------------

    /**
     * Roll a date forward past weekends and Norwegian public holidays.
     * If the date lands on a Saturday, Sunday, or public holiday, move to
     * the next working day.
     */
    private LocalDate rollForwardPastHolidays(LocalDate date, HolidayCalendar holidays) {
        while (isNonWorkingDay(date, holidays)) {
            date = date.plusDays(1);
        }
        return date;
    }

    private boolean isNonWorkingDay(LocalDate date, HolidayCalendar holidays) {
        DayOfWeek dow = date.getDayOfWeek();
        return dow == DayOfWeek.SATURDAY
                || dow == DayOfWeek.SUNDAY
                || holidays.isHoliday(date);
    }

    private VatPeriod buildPeriod(String orgNo, int year, ReportingFrequency freq,
                                   VatReportType reportType, int index,
                                   LocalDate start, LocalDate end, LocalDate deadline) {
        return VatPeriod.builder()
                .periodId(UUID.randomUUID().toString())
                .organisationNumber(orgNo)
                .year(year)
                .frequency(freq)
                .reportType(reportType)
                .periodIndex(index)
                .docStartDate(start)
                .docEndDate(end)
                .filingDeadline(deadline)
                .filingState(FilingState.INIT)
                .build();
    }

    // -----------------------------------------------------------------------
    // Holiday calendar interface
    // -----------------------------------------------------------------------

    /**
     * Norwegian public holiday calendar.
     *
     * Implement this to provide the holidays for your year range.
     * A simple implementation loading from a YAML/JSON file is sufficient —
     * Norwegian public holidays don't change year to year (they're calculated
     * from Easter). A pre-computed list for 2020–2030 is provided in the
     * test fixtures.
     *
     * <pre>{@code
     * public class NorwegianHolidays implements HolidayCalendar {
     *     private final Map<Integer, Set<LocalDate>> byYear = new HashMap<>();
     *
     *     public boolean isHoliday(LocalDate date) {
     *         Set<LocalDate> yearHolidays = byYear.get(date.getYear());
     *         return yearHolidays != null && yearHolidays.contains(date);
     *     }
     *
     *     public HolidayCalendar forYear(int year) {
     *         return date -> {
     *             Set<LocalDate> h = byYear.get(year);
     *             return h != null && h.contains(date);
     *         };
     *     }
     * }
     * }</pre>
     */
    @FunctionalInterface
    public interface HolidayCalendar {
        boolean isHoliday(LocalDate date);

        default HolidayCalendar forYear(int year) {
            return this; // override when you have year-separated data
        }
    }
}
