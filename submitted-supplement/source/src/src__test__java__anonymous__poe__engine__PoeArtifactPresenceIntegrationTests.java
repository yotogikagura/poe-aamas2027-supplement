package anonymous.poe.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import anonymous.poe.event.ManagedArtifactObservationEvent;
import anonymous.poe.lineage.CanonicalLineage;
import anonymous.poe.persistence.CrossProcessCanonicalLineagePersistence;
import anonymous.poe.responsibility.ManagedArtifactAdapter;
import anonymous.poe.responsibility.ManagedResponsibilityService;
import anonymous.poe.responsibility.PoeAdmissionAuthority;
import anonymous.poe.runtime.Observer;
import anonymous.poe.service.PromptBuilder;
import anonymous.poe.subject.SubjectObject;

class PoeArtifactPresenceIntegrationTests {

    @TempDir Path directory;

    private final PoeAdmissionAuthority authority=new PoeAdmissionAuthority(){
        @Override public void require(String caller,String lineage,Operation operation){
            if(!"operator".equals(caller)) throw new SecurityException("operator required");
        }
        @Override public void requireAcceptance(String caller,String target){
            require(caller,target,Operation.TRANSFER);
        }
        @Override public void requireGenesisAcceptance(String caller,String parent,String child){
            require(caller,parent,Operation.FORK);
        }
    };

    @Test
    void artifactEvidenceCrossesObserverBeforeExactIntentAdmission() {
        var store=new CrossProcessCanonicalLineagePersistence(directory);
        CanonicalLineage.createNew("parent",store);
        CanonicalLineage.createNew("outsider",store);

        var engine=new KizunaEngine(null,new PromptBuilder());
        var parent=new SubjectObject(
                "handle-parent","subject-parent","parent",
                CanonicalLineage.recover("parent",store),engine);
        var outsider=new SubjectObject(
                "handle-outsider","subject-outsider","outsider",
                CanonicalLineage.recover("outsider",store));

        var scope=new ManagedArtifactAdapter.ArtifactScope(
                "artifact:presence-fixture","repository:public","v1");
        var event=new ManagedArtifactObservationEvent(
                "artifact-evidence",
                scope,
                Set.of("parent"),
                Map.of("private","PRIVATE_SECRET"),
                "d".repeat(64),
                2048,
                Instant.now());

        var observer=new Observer();
        var presence=observer.observe(parent,event);
        var view=assertInstanceOf(ManagedArtifactObservationEvent.View.class,presence.source());
        assertEquals("parent",view.observerLineage());
        assertEquals(scope,view.scope());
        assertFalse(view.toString().contains("PRIVATE_SECRET"));
        assertThrows(SecurityException.class,()->observer.observe(outsider,event));

        var responsibilities=new ManagedResponsibilityService(store,authority);
        responsibilities.open(
                "operator","parent","artifact-presence-c1",
                scope.managedScope(),"account:operator");

        // Preparation must occur after the managed occurrence is opened because
        // opening it advances the Subject admission revision.
        var prepared=engine.prepareManagedArtifact(event);
        assertEquals("parent",prepared.observerLineage());
        assertEquals("d".repeat(64),prepared.contentSha256());
        assertEquals(2048,prepared.bytes());

        var adapter=new ManagedArtifactAdapter(responsibilities);
        var calls=new AtomicInteger();
        var result=adapter.dispatch(
                "operator","parent","artifact-presence-c1",prepared,
                (attempt,exactScope,digest,bytes)->{
                    calls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.CONFIRMED_PUBLICATION;
                });
        assertEquals(ManagedArtifactAdapter.Outcome.COMPLETED,result.outcome());
        assertEquals(1,calls.get());
    }
}
