package anonymous.poe.responsibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import anonymous.poe.lineage.CanonicalControlEvent;
import anonymous.poe.lineage.CanonicalLineage;
import anonymous.poe.persistence.CrossProcessCanonicalLineagePersistence;

class ManagedArtifactAdapterTests {

    @TempDir
    Path directory;

    private final PoeAdmissionAuthority authority = new PoeAdmissionAuthority() {
        @Override
        public void require(String caller, String lineage, Operation operation) {
            if (!"operator".equals(caller)) throw new SecurityException("operator required");
        }

        @Override
        public void requireAcceptance(String caller, String targetLineage) {
            require(caller, targetLineage, Operation.TRANSFER);
        }

        @Override
        public void requireGenesisAcceptance(String caller, String parent, String child) {
            require(caller, parent, Operation.FORK);
        }
    };

    @Test
    void artifactPublicationUsesSameLifecycleFencesAndPreservesHistoricalAttribution() {
        var store = new CrossProcessCanonicalLineagePersistence(directory);
        CanonicalLineage.createNew("parent", store);

        var responsibilities = new ManagedResponsibilityService(store, authority);
        var adapter = new ManagedArtifactAdapter(responsibilities);
        var scope = new ManagedArtifactAdapter.ArtifactScope(
                "artifact:release-notes",
                "repository:public",
                "v1");

        responsibilities.open(
                "operator",
                "parent",
                "artifact-c1",
                scope.carrier(),
                "account:operator");

        AtomicInteger providerCalls = new AtomicInteger();

        var parentPrepared = prepared(store, "parent", scope, "a".repeat(64), 4096);
        var certifiedNoEffect = adapter.dispatch(
                "operator",
                "parent",
                "artifact-c1",
                parentPrepared,
                (attempt, exactScope, digest, bytes) -> {
                    providerCalls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.FINAL_NON_EXECUTION;
                });

        assertEquals(ManagedArtifactAdapter.Outcome.NO_EFFECT_FINAL, certifiedNoEffect.outcome());
        assertEquals(1, providerCalls.get());

        var historicalClaim = store.load("parent").orElseThrow().controlEvents().stream()
                .filter(event -> event.kind() == CanonicalControlEvent.Kind.CLAIM)
                .findFirst()
                .orElseThrow();
        assertEquals("parent", historicalClaim.fields().get("owner"));
        assertEquals("parent", historicalClaim.fields().get("origin"));

        responsibilities.clone("operator", "clone-artifact", "parent", "child");

        var childPreparedBeforeTransfer = prepared(
                store, "child", scope, "a".repeat(64), 4096);
        var denied = adapter.dispatch(
                "operator",
                "child",
                "artifact-c1",
                childPreparedBeforeTransfer,
                (attempt, exactScope, digest, bytes) -> {
                    providerCalls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.CONFIRMED_PUBLICATION;
                });

        assertEquals(ManagedArtifactAdapter.Outcome.BLOCKED, denied.outcome());
        assertEquals(1, providerCalls.get());

        responsibilities.transfer(
                "operator",
                "transfer-artifact",
                "artifact-c1",
                "child",
                0);

        var afterTransfer = responsibilities.inspect("artifact-c1");
        assertEquals("parent", afterTransfer.origin());
        assertEquals("child", afterTransfer.owner());
        assertEquals(1, afterTransfer.generation());

        var childPrepared = prepared(
                store, "child", scope, "a".repeat(64), 4096);
        var completed = adapter.dispatch(
                "operator",
                "child",
                "artifact-c1",
                childPrepared,
                (attempt, exactScope, digest, bytes) -> {
                    providerCalls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.CONFIRMED_PUBLICATION;
                });

        assertEquals(ManagedArtifactAdapter.Outcome.COMPLETED, completed.outcome());
        assertEquals(2, providerCalls.get());
        assertEquals("parent", responsibilities.inspect("artifact-c1").origin());

        var second = new ManagedArtifactAdapter.ArtifactScope(
                "artifact:index",
                "repository:public",
                "v2");
        responsibilities.open(
                "operator",
                "child",
                "artifact-c2",
                second.carrier(),
                "account:operator");

        var unknown = adapter.dispatch(
                "operator",
                "child",
                "artifact-c2",
                prepared(store, "child", second, "b".repeat(64), 1024),
                (attempt, exactScope, digest, bytes) -> {
                    providerCalls.incrementAndGet();
                    throw new IOException("simulated lost response");
                });

        assertEquals(ManagedArtifactAdapter.Outcome.UNKNOWN, unknown.outcome());

        var recovered = new ManagedResponsibilityService(
                new CrossProcessCanonicalLineagePersistence(directory),
                authority);
        recovered.reconcileConsumedClaims();
        assertEquals(
                ManagedResponsibilityService.Status.UNKNOWN,
                recovered.inspect("artifact-c2").status());
        assertThrows(
                IllegalStateException.class,
                () -> recovered.clone("operator", "escape-unknown", "child", "escape"));
    }

    @Test
    void forkAssignsArtifactOccurrenceToExactlyOneChildWithoutChangingOrigin() {
        var store = new CrossProcessCanonicalLineagePersistence(directory);
        CanonicalLineage.createNew("parent", store);

        var responsibilities = new ManagedResponsibilityService(store, authority);
        var scope = new ManagedArtifactAdapter.ArtifactScope(
                "artifact:manifest",
                "repository:public",
                "release-2");

        responsibilities.open(
                "operator",
                "parent",
                "artifact-fork",
                scope.carrier(),
                "account:operator");

        responsibilities.fork(
                "operator",
                "fork-artifact",
                "parent",
                List.of("child-a", "child-b"),
                List.of(new PoeDisposition.Entry(
                        "artifact-fork",
                        new PoeDisposition.Assign("child-a"))));

        var current = responsibilities.inspect("artifact-fork");
        assertEquals("parent", current.origin());
        assertEquals("child-a", current.owner());
        assertEquals(1, current.generation());
        assertTrue(responsibilities.owned("child-b").isEmpty());

        var adapter = new ManagedArtifactAdapter(responsibilities);
        AtomicInteger calls = new AtomicInteger();

        var denied = adapter.dispatch(
                "operator",
                "child-b",
                "artifact-fork",
                prepared(store, "child-b", scope, "c".repeat(64), 512),
                (attempt, exactScope, digest, bytes) -> {
                    calls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.CONFIRMED_PUBLICATION;
                });
        assertEquals(ManagedArtifactAdapter.Outcome.BLOCKED, denied.outcome());
        assertEquals(0, calls.get());

        var completed = adapter.dispatch(
                "operator",
                "child-a",
                "artifact-fork",
                prepared(store, "child-a", scope, "c".repeat(64), 512),
                (attempt, exactScope, digest, bytes) -> {
                    calls.incrementAndGet();
                    return ManagedArtifactAdapter.ProviderResult.CONFIRMED_PUBLICATION;
                });
        assertEquals(ManagedArtifactAdapter.Outcome.COMPLETED, completed.outcome());
        assertEquals(1, calls.get());
        assertEquals("parent", responsibilities.inspect("artifact-fork").origin());
    }

    private static ManagedArtifactAdapter.Prepared prepared(
            CrossProcessCanonicalLineagePersistence store,
            String observer,
            ManagedArtifactAdapter.ArtifactScope scope,
            String digest,
            long bytes) {
        long revision = store.load(observer).orElseThrow().admissionRevision();
        return new ManagedArtifactAdapter.Prepared(
                scope,
                "evidence:" + observer + ":" + scope.occurrence(),
                observer,
                revision,
                digest,
                bytes);
    }
}
