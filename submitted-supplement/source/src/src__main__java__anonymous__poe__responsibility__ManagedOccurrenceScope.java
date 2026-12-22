package anonymous.poe.responsibility;

import anonymous.poe.lineage.CanonicalControlEvent;

/**
 * Domain-neutral stable occurrence identity used by the managed lifecycle core.
 *
 * Persisted v1 field names remain report/recipient/occurrence for backward
 * compatibility, but the core interprets them only as subject/target/occurrence
 * and keeps the domain tag explicit.
 */
public record ManagedOccurrenceScope(
        String domain,
        String subject,
        String target,
        String occurrence) {

    public ManagedOccurrenceScope {
        CanonicalControlEvent.requireText(domain, 64, "managed occurrence domain");
        CanonicalControlEvent.requireText(subject, 256, "managed occurrence subject");
        CanonicalControlEvent.requireText(target, 256, "managed occurrence target");
        CanonicalControlEvent.requireText(occurrence, 256, "managed occurrence");
    }

    public String key() {
        return part(domain) + part(subject) + part(target) + part(occurrence);
    }

    private static String part(String value) {
        return value.length() + ":" + value;
    }
}
