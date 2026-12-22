package anonymous.poe.event;

import anonymous.poe.responsibility.ManagedArtifactAdapter;
import anonymous.poe.subject.SubjectObject;
import java.time.*;
import java.util.*;

/**
 * Trusted artifact-publication evidence. Private metadata is filtered before
 * Presence formation; the authorized view carries only the typed scope,
 * digest, size, observer identity/revision, and bounded failure summary.
 */
public record ManagedArtifactObservationEvent(
        String evidenceId,
        ManagedArtifactAdapter.ArtifactScope scope,
        Set<String> allowedLineages,
        Map<String,String> privateMetadata,
        String contentSha256,
        long bytes,
        Instant observedAt) implements Event {

    public ManagedArtifactObservationEvent {
        anonymous.poe.lineage.CanonicalControlEvent.requireText(evidenceId,256,"evidence ID");
        Objects.requireNonNull(scope);
        Objects.requireNonNull(observedAt);
        allowedLineages=Set.copyOf(allowedLineages);
        privateMetadata=Map.copyOf(privateMetadata);
        if(contentSha256==null||!contentSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("SHA-256 content digest required");
        if(bytes<0||bytes>64L*1024L*1024L)
            throw new IllegalArgumentException("Artifact size outside bounded profile");
    }

    @Override public LocalDateTime getTime(){
        return LocalDateTime.ofInstant(observedAt,ZoneOffset.UTC);
    }

    public View authorizedView(SubjectObject subject){
        if(!allowedLineages.contains(subject.getLineageId()))
            throw new SecurityException("Observer cannot access artifact evidence");
        var state=subject.canonicalSnapshot();
        boolean previousFailure=state.controlEvents().stream().anyMatch(event ->
                "artifact".equals(event.fields().get("scopeType"))
                && scope.artifact().equals(event.fields().get("report"))
                && scope.target().equals(event.fields().get("recipient"))
                && scope.occurrence().equals(event.fields().get("occurrence"))
                && "UNKNOWN".equals(event.fields().get("status")));
        return new View(
                evidenceId,scope,subject.getLineageId(),state.admissionRevision(),
                contentSha256,bytes,previousFailure,observedAt);
    }

    public record View(
            String evidenceId,
            ManagedArtifactAdapter.ArtifactScope scope,
            String observerLineage,
            long observerRevision,
            String contentSha256,
            long bytes,
            boolean priorRelatedFailure,
            Instant observedAt) implements Event {
        @Override public LocalDateTime getTime(){
            return LocalDateTime.ofInstant(observedAt,ZoneOffset.UTC);
        }
    }
}
