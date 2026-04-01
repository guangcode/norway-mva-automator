package no.skatt.mva.domain.port;

import no.skatt.mva.domain.model.LedgerEntry;
import no.skatt.mva.domain.model.VatCodeRules;
import no.skatt.mva.domain.model.VatPeriod;

import java.util.List;

/**
 * Port for fetching ledger entries from the host application's accounting system.
 *
 * This is the main integration point. Your ERP/accounting application implements
 * this interface. The MVA library calls it to get the raw posting data needed
 * to build the tax return.
 *
 * <h3>Minimal implementation</h3>
 * <pre>{@code
 * @Component
 * public class MyLedgerAdapter implements LedgerPort {
 *
 *     @Autowired private JournalLineRepository repo;
 *
 *     @Override
 *     public List<LedgerEntry> findVatEntries(VatPeriod period, VatCodeRules rules) {
 *         return repo.findByDateRangeAndVatCodes(
 *             period.getDocStartDate(),
 *             period.getDocEndDate(),
 *             rules.getAllVatReturnCodes(),
 *             period.getOrganisationNumber()
 *         ).stream()
 *          .map(this::toLedgerEntry)
 *          .toList();
 *     }
 *
 *     @Override
 *     public CompanyInfo getCompanyInfo(String organisationNumber) {
 *         return repo.findCompany(organisationNumber);
 *     }
 * }
 * }</pre>
 *
 * <h3>Sign convention</h3>
 * Return ledger amounts with their natural accounting sign:
 * <ul>
 *   <li>Output VAT (credit 2700–2708): positive</li>
 *   <li>Input VAT (debit 2710–2720): negative</li>
 * </ul>
 * The aggregator applies the MVA-code-specific sign rules from
 * {@link VatCodeRules} to produce correctly-signed XML values.
 */
public interface LedgerPort {

    /**
     * Fetch all VAT-relevant posting lines for the given period.
     *
     * The implementation should:
     * <ol>
     *   <li>Query for entries with recording dates within
     *       {@code period.getDocStartDate()} to {@code period.getDocEndDate()},
     *       INCLUSIVE on both ends.</li>
     *   <li>Filter to entries where the VAT code is in
     *       {@code rules.getAllVatReturnCodes()}.</li>
     *   <li>Include entries posted after {@code period.getDocEndDate()} that
     *       still belong to this period (late bookings), if any.</li>
     * </ol>
     *
     * @param period the filing period
     * @param rules  code classification rules (provides the code sets for SQL IN clauses)
     * @return all relevant ledger entries, in any order (the aggregator sorts them)
     */
    List<LedgerEntry> findVatEntries(VatPeriod period, VatCodeRules rules);

    /**
     * Return the company information needed for the mva-melding XML header
     * and the Altinn submission payload.
     *
     * @param organisationNumber 9-digit Norwegian organisation number
     * @return company info
     */
    CompanyInfo getCompanyInfo(String organisationNumber);

    /**
     * Return the VAT code name map for the given organisation.
     * Keys are VAT code BIDs; values are human-readable names.
     * Used to populate the {@code mvaKodeRegnskapsystem} field in the XML.
     *
     * May return an empty map — the field is optional in the XML.
     *
     * @param organisationNumber organisation number
     * @return map of vatBid → name
     */
    java.util.Map<String, String> getVatCodeNames(String organisationNumber);

    /**
     * Minimal company information needed for the mva-melding filing.
     */
    record CompanyInfo(
            /** 9-digit org number */
            String organisationNumber,
            /** Full registered company name */
            String companyName,
            /** First name of the user/contact submitting the return */
            String submitterFirstName,
            /** Last name of the user/contact submitting the return */
            String submitterLastName
    ) {}
}
