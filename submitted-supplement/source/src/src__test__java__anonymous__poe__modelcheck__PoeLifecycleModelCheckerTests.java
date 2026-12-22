package anonymous.poe.modelcheck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Bounded lifecycle model checker for the AAMAS POE submission.
 *
 * This model intentionally abstracts away payloads and world state. It keeps the
 * lifecycle fields needed by the paper's coordination claim: current owner,
 * immutable origin, ownership generation, definition revision, free execution
 * entitlement, prepared authorization, consumed attempt attribution, possible
 * external effects, append-only historical actor attribution, Clone count, and
 * Fork count.
 */
class PoeLifecycleModelCheckerTests {

    private static final int P = 0;
    private static final int A = 1;
    private static final int B = 2;
    enum Status { READY, RESERVED, CLAIMED, UNKNOWN, DONE, RELEASED }

    enum Mutation {
        NONE,
        CLONE_MINTS_SECOND_ENTITLEMENT,
        STALE_PREPARED_AUTHORIZATION_ACCEPTED,
        UNKNOWN_REOPENS_WITHOUT_FINAL_NON_EXECUTION,
        TRANSFER_REWRITES_HISTORICAL_ACTOR
    }

    record State(
            int owner,
            int origin,
            Status status,
            int generation,
            int definitionRevision,
            int entitlementMask,
            int preparedActor,
            int preparedGeneration,
            int preparedDefinitionRevision,
            int attemptActor,
            int attemptGeneration,
            int possibleEffects,
            int historicalActorMask,
            int cloneCount,
            int forkCount) { }

    record Edge(String label, State next) { }

    record Node(State state, List<String> trace, int depth) { }

    record Violation(String invariant, List<String> trace, State state) { }

    record Result(int states, long transitions, int maxDepth, boolean exhausted, Violation violation) { }

    @Test
    void boundedLifecycleProfilePreservesAttributionAndFindsFaultMutants() throws Exception {
        Result safe = explore(Mutation.NONE);
        assertNull(safe.violation());
        assertTrue(safe.exhausted());
        assertTrue(safe.states() > 0);
        assertTrue(safe.transitions() > 0);

        Map<Mutation, Result> mutants = new LinkedHashMap<>();
        mutants.put(Mutation.CLONE_MINTS_SECOND_ENTITLEMENT,
                explore(Mutation.CLONE_MINTS_SECOND_ENTITLEMENT));
        mutants.put(Mutation.STALE_PREPARED_AUTHORIZATION_ACCEPTED,
                explore(Mutation.STALE_PREPARED_AUTHORIZATION_ACCEPTED));
        mutants.put(Mutation.UNKNOWN_REOPENS_WITHOUT_FINAL_NON_EXECUTION,
                explore(Mutation.UNKNOWN_REOPENS_WITHOUT_FINAL_NON_EXECUTION));
        mutants.put(Mutation.TRANSFER_REWRITES_HISTORICAL_ACTOR,
                explore(Mutation.TRANSFER_REWRITES_HISTORICAL_ACTOR));

        assertEquals("single-execution-entitlement",
                mutants.get(Mutation.CLONE_MINTS_SECOND_ENTITLEMENT).violation().invariant());
        assertEquals("attempt-actor-is-current-owner",
                mutants.get(Mutation.STALE_PREPARED_AUTHORIZATION_ACCEPTED).violation().invariant());
        assertEquals("at-most-one-possible-effect",
                mutants.get(Mutation.UNKNOWN_REOPENS_WITHOUT_FINAL_NON_EXECUTION).violation().invariant());
        assertEquals("historical-attribution-append-only",
                mutants.get(Mutation.TRANSFER_REWRITES_HISTORICAL_ACTOR).violation().invariant());

        assertTrue(mutants.values().stream().allMatch(result -> result.violation() != null));

        System.out.println("RESULT poe-lifecycle-model-check states=" + safe.states()
                + " transitions=" + safe.transitions()
                + " max_depth=" + safe.maxDepth()
                + " fixpoint=" + safe.exhausted()
                + " state_invariants=10 frame_conditions=2 mutants=" + mutants.size());

        writeReportIfRequested(safe, mutants);
    }

    private static Result explore(Mutation mutation) {
        State initial = new State(
                P, P, Status.READY,
                0, 1, bit(P),
                -1, -1, -1,
                -1, -1,
                0, 0,
                0, 0);

        ArrayDeque<Node> queue = new ArrayDeque<>();
        Set<State> seen = new LinkedHashSet<>();
        queue.addLast(new Node(initial, List.of(), 0));
        seen.add(initial);
        long transitions = 0;
        int maxDepth = 0;

        while (!queue.isEmpty()) {
            Node node = queue.removeFirst();
            maxDepth = Math.max(maxDepth, node.depth());

            for (Edge edge : edges(node.state(), mutation)) {
                transitions++;
                List<String> trace = append(node.trace(), edge.label());
                String violation = violation(node.state(), edge.next());
                if (violation != null) {
                    return new Result(seen.size(), transitions,
                            Math.max(maxDepth, node.depth() + 1), false,
                            new Violation(violation, trace, edge.next()));
                }
                if (seen.add(edge.next())) {
                    queue.addLast(new Node(edge.next(), trace, node.depth() + 1));
                }
            }
        }
        return new Result(seen.size(), transitions, maxDepth, true, null);
    }

    private static List<Edge> edges(State s, Mutation mutation) {
        List<Edge> out = new ArrayList<>();

        if (s.status() == Status.READY && s.definitionRevision() < 3) {
            add(out, "revise", s, new State(
                    s.owner(), s.origin(), s.status(),
                    s.generation(), s.definitionRevision() + 1, s.entitlementMask(),
                    s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));
        }

        if (s.status() == Status.READY) {
            add(out, "prepare", s, new State(
                    s.owner(), s.origin(), s.status(),
                    s.generation(), s.definitionRevision(), s.entitlementMask(),
                    s.owner(), s.generation(), s.definitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));
        }

        if (s.status() == Status.READY && s.generation() < 3) {
            for (int target = P; target <= B; target++) {
                if (target == s.owner()) continue;
                int history = s.historicalActorMask();
                if (mutation == Mutation.TRANSFER_REWRITES_HISTORICAL_ACTOR
                        && history != 0) {
                    history = bit(target);
                }
                add(out, "transfer-" + actor(target), s, new State(
                        target, s.origin(), Status.READY,
                        s.generation() + 1, s.definitionRevision(), bit(target),
                        s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                        -1, -1,
                        s.possibleEffects(), history,
                        s.cloneCount(), s.forkCount()));
            }
        }

        if (s.status() == Status.READY && s.cloneCount() < 2) {
            int entitlement = s.entitlementMask();
            if (mutation == Mutation.CLONE_MINTS_SECOND_ENTITLEMENT) {
                entitlement |= bit((s.owner() + 1) % 3);
            }
            add(out, "clone", s, new State(
                    s.owner(), s.origin(), Status.READY,
                    s.generation(), s.definitionRevision(), entitlement,
                    s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount() + 1, s.forkCount()));
        }

        if (s.status() == Status.READY && s.forkCount() < 2 && s.generation() < 3) {
            for (int target = P; target <= B; target++) {
                if (target == s.owner()) continue;
                add(out, "fork-assign-" + actor(target), s, new State(
                        target, s.origin(), Status.READY,
                        s.generation() + 1, s.definitionRevision(), bit(target),
                        s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                        -1, -1,
                        s.possibleEffects(), s.historicalActorMask(),
                        s.cloneCount(), s.forkCount() + 1));
            }
            add(out, "fork-release", s, new State(
                    s.owner(), s.origin(), Status.RELEASED,
                    s.generation(), s.definitionRevision(), 0,
                    -1, -1, -1,
                    -1, -1,
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount() + 1));
        }

        if (s.status() == Status.READY && s.preparedActor() >= 0) {
            boolean current = s.preparedActor() == s.owner()
                    && s.preparedGeneration() == s.generation()
                    && s.preparedDefinitionRevision() == s.definitionRevision();
            if (current || mutation == Mutation.STALE_PREPARED_AUTHORIZATION_ACCEPTED) {
                add(out, "reserve-prepared", s, new State(
                        s.owner(), s.origin(), Status.RESERVED,
                        s.generation(), s.definitionRevision(), 0,
                        s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                        s.preparedActor(), s.preparedGeneration(),
                        s.possibleEffects(), s.historicalActorMask(),
                        s.cloneCount(), s.forkCount()));
            }
        }

        if (s.status() == Status.RESERVED) {
            add(out, "cancel", s, new State(
                    s.owner(), s.origin(), Status.READY,
                    s.generation(), s.definitionRevision(), bit(s.owner()),
                    -1, -1, -1,
                    -1, -1,
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));

            add(out, "claim", s, new State(
                    s.owner(), s.origin(), Status.CLAIMED,
                    s.generation(), s.definitionRevision(), 0,
                    s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects() + 1,
                    s.historicalActorMask() | bit(s.attemptActor()),
                    s.cloneCount(), s.forkCount()));
        }

        if (s.status() == Status.CLAIMED) {
            add(out, "unknown", s, new State(
                    s.owner(), s.origin(), Status.UNKNOWN,
                    s.generation(), s.definitionRevision(), 0,
                    s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));
        }

        if (s.status() == Status.CLAIMED || s.status() == Status.UNKNOWN) {
            add(out, "complete", s, new State(
                    s.owner(), s.origin(), Status.DONE,
                    s.generation(), s.definitionRevision(), 0,
                    s.preparedActor(), s.preparedGeneration(), s.preparedDefinitionRevision(),
                    s.attemptActor(), s.attemptGeneration(),
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));

            add(out, "no-effect-final", s, new State(
                    s.owner(), s.origin(), Status.READY,
                    s.generation(), s.definitionRevision(), bit(s.owner()),
                    -1, -1, -1,
                    -1, -1,
                    0, s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));
        }

        if (s.status() == Status.UNKNOWN
                && mutation == Mutation.UNKNOWN_REOPENS_WITHOUT_FINAL_NON_EXECUTION) {
            add(out, "unsafe-reopen", s, new State(
                    s.owner(), s.origin(), Status.READY,
                    s.generation(), s.definitionRevision(), bit(s.owner()),
                    -1, -1, -1,
                    -1, -1,
                    s.possibleEffects(), s.historicalActorMask(),
                    s.cloneCount(), s.forkCount()));
        }

        return out;
    }

    private static void add(List<Edge> edges, String label, State from, State to) {
        if (!from.equals(to)) edges.add(new Edge(label, to));
    }

    /**
     * Ten state invariants plus two transition frame conditions.
     */
    private static String violation(State previous, State s) {
        if (s.origin() != P) return "historical-origin-immutable";
        if (s.owner() < P || s.owner() > B) return "owner-domain";
        if (Integer.bitCount(s.entitlementMask()) > 1) return "single-execution-entitlement";
        if (s.status() == Status.READY && s.entitlementMask() != bit(s.owner()))
            return "ready-entitlement-owned";
        if ((s.status() == Status.RESERVED
                || s.status() == Status.CLAIMED
                || s.status() == Status.UNKNOWN)
                && s.entitlementMask() != 0)
            return "no-free-entitlement-after-reserve";
        if ((s.status() == Status.RESERVED
                || s.status() == Status.CLAIMED
                || s.status() == Status.UNKNOWN)
                && s.attemptActor() != s.owner())
            return "attempt-actor-is-current-owner";
        if ((s.status() == Status.RESERVED
                || s.status() == Status.CLAIMED
                || s.status() == Status.UNKNOWN)
                && s.attemptGeneration() != s.generation())
            return "attempt-generation-is-current";
        if (s.possibleEffects() < 0 || s.possibleEffects() > 1)
            return "at-most-one-possible-effect";
        if (s.status() == Status.UNKNOWN && s.entitlementMask() != 0)
            return "unknown-fences-entitlement";
        if ((s.status() == Status.DONE || s.status() == Status.RELEASED)
                && s.entitlementMask() != 0)
            return "terminal-has-no-entitlement";

        if ((s.historicalActorMask() & previous.historicalActorMask())
                != previous.historicalActorMask())
            return "historical-attribution-append-only";
        if (s.origin() != previous.origin())
            return "origin-frame";

        return null;
    }

    private static int bit(int actor) {
        return 1 << actor;
    }

    private static String actor(int actor) {
        return switch (actor) {
            case P -> "P";
            case A -> "A";
            case B -> "B";
            default -> "?";
        };
    }

    private static List<String> append(List<String> trace, String step) {
        ArrayList<String> next = new ArrayList<>(trace);
        next.add(step);
        return List.copyOf(next);
    }

    private static void writeReportIfRequested(
            Result safe,
            Map<Mutation, Result> mutants) throws IOException {
        String output = System.getProperty("poe.modelcheck.output", "").trim();
        if (output.isEmpty()) return;

        Path path = Path.of(output).toAbsolutePath().normalize();
        if (path.getParent() != null) Files.createDirectories(path.getParent());

        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"schema\": \"kizuna.poe.lifecycle-model-check.v2\",\n");
        json.append("  \"exploration\": \"reachable-fixpoint\",\n");
        json.append("  \"max_depth\": ").append(safe.maxDepth()).append(",\n");
        json.append("  \"actors\": 3,\n");
        json.append("  \"state_invariants\": 10,\n");
        json.append("  \"frame_conditions\": 2,\n");
        json.append("  \"safe\": {");
        json.append("\"states\": ").append(safe.states()).append(", ");
        json.append("\"transitions\": ").append(safe.transitions()).append(", ");
        json.append("\"exhausted\": ").append(safe.exhausted()).append(", ");
        json.append("\"violation\": null},\n");
        json.append("  \"mutants\": [\n");

        int index = 0;
        for (Map.Entry<Mutation, Result> entry : mutants.entrySet()) {
            if (index++ > 0) json.append(",\n");
            Result result = entry.getValue();
            json.append("    {\"name\": \"").append(entry.getKey()).append("\", ");
            json.append("\"states_before_violation\": ").append(result.states()).append(", ");
            json.append("\"transitions_before_violation\": ").append(result.transitions()).append(", ");
            json.append("\"invariant\": \"").append(result.violation().invariant()).append("\", ");
            json.append("\"trace\": [");
            for (int i = 0; i < result.violation().trace().size(); i++) {
                if (i > 0) json.append(", ");
                json.append("\"").append(result.violation().trace().get(i)).append("\"");
            }
            json.append("]}");
        }
        json.append("\n  ]\n");
        json.append("}\n");

        Files.writeString(path, json.toString(), StandardCharsets.UTF_8);
    }
}
