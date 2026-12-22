package anonymous.poe.responsibility;

import anonymous.poe.lineage.CanonicalControlEvent;
import java.util.Objects;

/**
 * Compatibility view for the original report API. New lifecycle code uses
 * ManagedOccurrenceScope; this class retains the old report/recipient accessors.
 */
public final class ManagedReportScope {
    private final String domain;
    private final String report;
    private final String recipient;
    private final String occurrence;

    public ManagedReportScope(String report, String recipient, String occurrence) {
        this("report", report, recipient, occurrence);
    }

    private ManagedReportScope(String domain, String report, String recipient, String occurrence) {
        CanonicalControlEvent.requireText(domain,64,"managed occurrence domain");
        CanonicalControlEvent.requireText(report,256,"report");
        CanonicalControlEvent.requireText(recipient,256,"recipient");
        CanonicalControlEvent.requireText(occurrence,256,"occurrence");
        this.domain=domain;
        this.report=report;
        this.recipient=recipient;
        this.occurrence=occurrence;
    }

    static ManagedReportScope forDomain(String domain, String subject, String target, String occurrence) {
        return new ManagedReportScope(domain, subject, target, occurrence);
    }

    public String report(){ return report; }
    public String recipient(){ return recipient; }
    public String occurrence(){ return occurrence; }

    public ManagedOccurrenceScope managedScope() {
        return new ManagedOccurrenceScope(domain, report, recipient, occurrence);
    }

    String key() { return managedScope().key(); }

    @Override public boolean equals(Object other) {
        if(this==other) return true;
        if(!(other instanceof ManagedReportScope that)) return false;
        return domain.equals(that.domain)
                && report.equals(that.report)
                && recipient.equals(that.recipient)
                && occurrence.equals(that.occurrence);
    }

    @Override public int hashCode() {
        return Objects.hash(domain, report, recipient, occurrence);
    }

    @Override public String toString() {
        return "ManagedReportScope[domain="+domain+", report="+report
                +", recipient="+recipient+", occurrence="+occurrence+"]";
    }
}
