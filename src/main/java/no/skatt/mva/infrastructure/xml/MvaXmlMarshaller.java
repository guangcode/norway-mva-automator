package no.skatt.mva.infrastructure.xml;

import no.skatt.mva.application.service.MvaMeldingXmlBuilder.MvaMelding;
import no.skatt.mva.domain.model.ReportingFrequency;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Converts the {@link MvaMelding} data object to the mva-melding XML format
 * expected by Skatteetaten's validation and Altinn's submission endpoints.
 *
 * The XML schema is defined by Skatteetaten at:
 * https://github.com/Skatteetaten/mva-meldingen/tree/master/docs/informasjonsmodell/xsd
 *
 * This implementation builds the XML string directly rather than using JAXB
 * annotations on the domain objects, keeping the domain clean.
 *
 * Example output:
 * <pre>{@code
 * <?xml version="1.0" encoding="UTF-8"?>
 * <mvaMelding xmlns="no:skatteetaten:fastsetting:avgift:mva:skattemeldingformerverdiavgift:v1.0">
 *   <innsending>
 *     <regnskapssystemsreferanse>uuid</regnskapssystemsreferanse>
 *     <regnskapssystem>
 *       <systemnavn>mva-melding-java</systemnavn>
 *       <systemversjon>1.0.0</systemversjon>
 *     </regnskapssystem>
 *   </innsending>
 *   <skattepliktig>
 *     <organisasjonsnummer>912345678</organisasjonsnummer>
 *   </skattepliktig>
 *   <meldingskategori>alminnelig</meldingskategori>
 *   <skattegrunnlagOgBeregnetSkatt>
 *     <skattleggingsperiode>
 *       <aar>2024</aar>
 *       <periode>
 *         <skattleggingsperiodeMaaned>januar</skattleggingsperiodeMaaned>
 *       </periode>
 *     </skattleggingsperiode>
 *     <fastsattMerverdiavgift>12500</fastsattMerverdiavgift>
 *     <mvaSpesifikasjonslinje>
 *       <mvaKode>3</mvaKode>
 *       <grunnlag>50000</grunnlag>
 *       <sats>25</sats>
 *       <merverdiavgift>-12500</merverdiavgift>
 *     </mvaSpesifikasjonslinje>
 *   </skattegrunnlagOgBeregnetSkatt>
 * </mvaMelding>
 * }</pre>
 */
@Component
public class MvaXmlMarshaller {

    private static final String NS =
            "no:skatteetaten:fastsetting:avgift:mva:skattemeldingformerverdiavgift:v1.0";

    /**
     * Serialise a {@link MvaMelding} to the XML format expected by
     * Skatteetaten's validate endpoint and Altinn's data upload.
     */
    public String toValidationXml(MvaMelding m) {
        StringBuilder sb = new StringBuilder(2048);

        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<mvaMelding xmlns=\"").append(NS).append("\">\n");

        // innsending
        sb.append("  <innsending>\n");
        sb.append("    <regnskapssystemsreferanse>").append(m.submissionReference)
          .append("</regnskapssystemsreferanse>\n");
        sb.append("    <regnskapssystem>\n");
        sb.append("      <systemnavn>").append(m.systemName).append("</systemnavn>\n");
        sb.append("      <systemversjon>").append(m.systemVersion).append("</systemversjon>\n");
        sb.append("    </regnskapssystem>\n");
        sb.append("  </innsending>\n");

        // skattepliktig
        sb.append("  <skattepliktig>\n");
        sb.append("    <organisasjonsnummer>").append(m.organisationNumber)
          .append("</organisasjonsnummer>\n");
        sb.append("  </skattepliktig>\n");

        // meldingskategori
        sb.append("  <meldingskategori>").append(m.reportCategory).append("</meldingskategori>\n");

        // merknad (return-level remark)
        if (m.remarkNote != null) {
            sb.append("  <merknad>\n");
            sb.append("    <beskrivelse>").append(escapeXml(m.remarkNote)).append("</beskrivelse>\n");
            sb.append("  </merknad>\n");
        } else if (m.remarkCode != null) {
            sb.append("  <merknad>\n");
            sb.append("    <utvalgtMerknad>").append(m.remarkCode).append("</utvalgtMerknad>\n");
            sb.append("  </merknad>\n");
        }

        // skattegrunnlagOgBeregnetSkatt
        sb.append("  <skattegrunnlagOgBeregnetSkatt>\n");

        // skattleggingsperiode
        sb.append("    <skattleggingsperiode>\n");
        sb.append("      <aar>").append(m.year).append("</aar>\n");
        sb.append("      <periode>\n");
        appendPeriode(sb, m);
        sb.append("      </periode>\n");
        sb.append("    </skattleggingsperiode>\n");

        // fastsattMerverdiavgift
        sb.append("    <fastsattMerverdiavgift>")
          .append(m.totalNetVat.toPlainString())
          .append("</fastsattMerverdiavgift>\n");

        // mvaSpesifikasjonslinje — one per line
        for (MvaMelding.LineSpec line : m.lines) {
            appendLine(sb, line);
        }

        sb.append("  </skattegrunnlagOgBeregnetSkatt>\n");

        // betalingsinformasjon — empty at submission, populated in feedback
        sb.append("  <betalingsinformasjon/>\n");

        sb.append("</mvaMelding>\n");

        return sb.toString();
    }

    // -----------------------------------------------------------------------
    // Private helpers
    // -----------------------------------------------------------------------

    private void appendPeriode(StringBuilder sb, MvaMelding m) {
        switch (m.periodType) {
            case MONTHLY -> sb.append("        <skattleggingsperiodeMaaned>")
                    .append(monthCode(m.periodIndex))
                    .append("</skattleggingsperiodeMaaned>\n");
            case TWO_MONTHLY -> sb.append("        <skattleggingsperiodeToMaaneder>")
                    .append(twoMonthCode(m.periodIndex))
                    .append("</skattleggingsperiodeToMaaneder>\n");
            case YEARLY -> sb.append("        <skattleggingsperiodeAar>aarlig</skattleggingsperiodeAar>\n");
        }
    }

    private void appendLine(StringBuilder sb, MvaMelding.LineSpec line) {
        sb.append("    <mvaSpesifikasjonslinje>\n");
        sb.append("      <mvaKode>").append(line.vatCode).append("</mvaKode>\n");

        if (line.specification != null) {
            sb.append("      <spesifikasjon>").append(line.specification).append("</spesifikasjon>\n");
        }
        if (line.vatCodeName != null) {
            sb.append("      <mvaKodeRegnskapsystem>").append(escapeXml(line.vatCodeName))
              .append("</mvaKodeRegnskapsystem>\n");
        }
        if (line.basisAmount != null) {
            sb.append("      <grunnlag>").append(formatAmount(line.basisAmount)).append("</grunnlag>\n");
        }
        if (line.vatRate != null) {
            sb.append("      <sats>").append(line.vatRate).append("</sats>\n");
        }
        // merverdiavgift is always present
        sb.append("      <merverdiavgift>").append(formatAmount(line.vatAmount)).append("</merverdiavgift>\n");

        // per-line remark
        if (line.remarkNote != null) {
            sb.append("      <merknad>\n");
            sb.append("        <beskrivelse>").append(escapeXml(line.remarkNote)).append("</beskrivelse>\n");
            sb.append("      </merknad>\n");
        } else if (line.remarkCode != null) {
            sb.append("      <merknad>\n");
            sb.append("        <utvalgtMerknad>").append(line.remarkCode).append("</utvalgtMerknad>\n");
            sb.append("      </merknad>\n");
        }

        sb.append("    </mvaSpesifikasjonslinje>\n");
    }

    private String formatAmount(BigDecimal amount) {
        if (amount == null) return "0";
        return amount.toPlainString();
    }

    private String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private String monthCode(int index) {
        return switch (index) {
            case 1  -> "januar";   case 2  -> "februar"; case 3  -> "mars";
            case 4  -> "april";    case 5  -> "mai";      case 6  -> "juni";
            case 7  -> "juli";     case 8  -> "august";   case 9  -> "september";
            case 10 -> "oktober";  case 11 -> "november"; case 12 -> "desember";
            default -> throw new IllegalArgumentException("Invalid month: " + index);
        };
    }

    private String twoMonthCode(int index) {
        return switch (index) {
            case 1 -> "januar-februar"; case 2 -> "mars-april";
            case 3 -> "mai-juni";       case 4 -> "juli-august";
            case 5 -> "september-oktober"; case 6 -> "november-desember";
            default -> throw new IllegalArgumentException("Invalid bi-month: " + index);
        };
    }
}
