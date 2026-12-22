package anonymous.poe.responsibility;

import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public final class ManagedArtifactAdapter {
    public enum Outcome { COMPLETED, UNKNOWN, NO_EFFECT_FINAL, BLOCKED }
    public enum ProviderResult { CONFIRMED_PUBLICATION, UNKNOWN, FINAL_NON_EXECUTION }

    public interface Provider {
        ProviderResult publish(String attempt, ArtifactScope scope, String contentSha256, long bytes) throws Exception;
    }

    public record ArtifactScope(String artifact, String target, String occurrence) {
        public ArtifactScope {
            anonymous.poe.lineage.CanonicalControlEvent.requireText(artifact,256,"artifact");
            anonymous.poe.lineage.CanonicalControlEvent.requireText(target,256,"target");
            anonymous.poe.lineage.CanonicalControlEvent.requireText(occurrence,256,"occurrence");
        }
        public ManagedOccurrenceScope managedScope() {
            return new ManagedOccurrenceScope("artifact", artifact, target, occurrence);
        }
        ManagedReportScope carrier() {
            return ManagedReportScope.forDomain("artifact",artifact,target,occurrence);
        }
    }

    public record Prepared(ArtifactScope scope, String evidenceId, String observerLineage,
            long invocationRevision, String contentSha256, long bytes) {
        public Prepared {
            Objects.requireNonNull(scope);
            anonymous.poe.lineage.CanonicalControlEvent.requireText(evidenceId,256,"evidence ID");
            anonymous.poe.lineage.CanonicalControlEvent.requireText(observerLineage,256,"observer lineage");
            if(contentSha256==null||!contentSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("SHA-256 content digest required");
            if(bytes<0||bytes>64L*1024L*1024L)
                throw new IllegalArgumentException("Artifact size outside bounded profile");
        }
    }

    public record Result(Outcome outcome, String attemptId, String detail) { }

    private final ManagedResponsibilityService responsibilities;
    public ManagedArtifactAdapter(ManagedResponsibilityService responsibilities) {
        this.responsibilities=Objects.requireNonNull(responsibilities);
    }

    public Result dispatch(String caller,String actor,String commitmentId,Prepared prepared,Provider provider) {
        Objects.requireNonNull(prepared);Objects.requireNonNull(provider);
        if(!prepared.observerLineage().equals(actor))
            return new Result(Outcome.BLOCKED,"","Prepared artifact evidence belongs to another observer");

        ManagedOccurrenceScope managedScope=prepared.scope().managedScope();
        ManagedResponsibilityService.Commitment commitment;
        try { commitment=responsibilities.inspect(commitmentId); }
        catch(IllegalArgumentException absent) {
            return new Result(Outcome.BLOCKED,"","Registered commitment required");
        }
        if(!commitment.managedScope().equals(managedScope))
            return new Result(Outcome.BLOCKED,"","Artifact/target/occurrence mismatch");

        String digest=ManagedResponsibilityService.digest(List.of(
                "PUBLISH_ARTIFACT",
                prepared.scope().artifact(),
                prepared.scope().target(),
                prepared.scope().occurrence(),
                prepared.contentSha256(),
                Long.toString(prepared.bytes())));

        ManagedResponsibilityService.Permit permit;
        try {
            responsibilities.requireInvocationRevision(actor,prepared.invocationRevision());
            permit=responsibilities.reserve(caller,actor,commitmentId,managedScope,digest,prepared.invocationRevision());
            responsibilities.claim(caller,permit,managedScope,digest);
        } catch(SecurityException|IllegalStateException|IllegalArgumentException rejected) {
            return new Result(Outcome.BLOCKED,"",rejected.getClass().getSimpleName());
        }

        ProviderResult result;
        try {
            result=provider.publish(permit.attemptId(),prepared.scope(),prepared.contentSha256(),prepared.bytes());
        } catch(Exception ambiguous) {
            responsibilities.uncertain(permit);
            return new Result(Outcome.UNKNOWN,permit.attemptId(),"Provider response unavailable");
        }
        if(result==ProviderResult.CONFIRMED_PUBLICATION) {
            responsibilities.completed(permit);
            return new Result(Outcome.COMPLETED,permit.attemptId(),"Confirmed publication");
        }
        if(result==ProviderResult.FINAL_NON_EXECUTION) {
            responsibilities.noEffectFinal(permit);
            return new Result(Outcome.NO_EFFECT_FINAL,permit.attemptId(),"Provider terminal non-execution contract");
        }
        responsibilities.uncertain(permit);
        return new Result(Outcome.UNKNOWN,permit.attemptId(),"Publication unresolved");
    }
}
