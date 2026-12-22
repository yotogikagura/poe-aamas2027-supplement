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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Targeted bounded checker for exact attempt-id -> actor historical attribution.
 * Unlike the broader lifecycle checker, this model retains two concrete attempt
 * slots so an actor-set-preserving rewrite is observable.
 */
class PoeAttemptAttributionModelCheckerTests {

    private static final int P=0, A=1, B=2;
    private static final int MAX_ATTEMPTS=2;

    enum Status { READY, RESERVED, CLAIMED, UNKNOWN, DONE }
    enum Mutation { NONE, TRANSFER_SWAPS_PRIOR_ATTEMPT_ACTORS }

    record State(
            int owner,
            int generation,
            Status status,
            int nextAttempt,
            int activeAttempt,
            int activeActor,
            int activeGeneration,
            int historyCount,
            int h0Attempt,
            int h0Actor,
            int h1Attempt,
            int h1Actor) { }

    record Edge(String label,State next) { }
    record Node(State state,List<String> trace,int depth) { }
    record Violation(String invariant,List<String> trace,State state) { }
    record Result(int states,long transitions,int maxDepth,boolean exhausted,Violation violation) { }

    @Test
    void exactAttemptAttributionIsAppendOnlyAndSetPreservingRewriteIsDetected() throws Exception {
        Result safe=explore(Mutation.NONE);
        assertNull(safe.violation());
        assertTrue(safe.exhausted());
        assertTrue(safe.states()>0);
        assertTrue(safe.transitions()>0);

        Result mutant=explore(Mutation.TRANSFER_SWAPS_PRIOR_ATTEMPT_ACTORS);
        assertEquals("attempt-attribution-stable",mutant.violation().invariant());
        assertTrue(mutant.violation().trace().size()>=8);

        System.out.println("RESULT poe-attempt-attribution-model-check states="+safe.states()
                +" transitions="+safe.transitions()
                +" max_depth="+safe.maxDepth()
                +" fixpoint="+safe.exhausted()
                +" attempt_slots="+MAX_ATTEMPTS
                +" mutant=TRANSFER_SWAPS_PRIOR_ATTEMPT_ACTORS");

        writeReportIfRequested(safe,mutant);
    }

    private static Result explore(Mutation mutation) {
        State initial=new State(P,0,Status.READY,0,-1,-1,-1,0,-1,-1,-1,-1);
        var queue=new ArrayDeque<Node>();
        Set<State> seen=new LinkedHashSet<>();
        queue.addLast(new Node(initial,List.of(),0));
        seen.add(initial);
        long transitions=0;
        int maxDepth=0;

        while(!queue.isEmpty()) {
            Node node=queue.removeFirst();
            maxDepth=Math.max(maxDepth,node.depth());
            for(Edge edge:edges(node.state(),mutation)) {
                transitions++;
                List<String> trace=append(node.trace(),edge.label());
                String violation=violation(node.state(),edge.next());
                if(violation!=null)
                    return new Result(seen.size(),transitions,Math.max(maxDepth,node.depth()+1),false,
                            new Violation(violation,trace,edge.next()));
                if(seen.add(edge.next()))
                    queue.addLast(new Node(edge.next(),trace,node.depth()+1));
            }
        }
        return new Result(seen.size(),transitions,maxDepth,true,null);
    }

    private static List<Edge> edges(State s,Mutation mutation) {
        var out=new ArrayList<Edge>();

        if(s.status()==Status.READY && s.generation()<3) {
            for(int target=P;target<=B;target++) {
                if(target==s.owner()) continue;
                int h0Actor=s.h0Actor(), h1Actor=s.h1Actor();
                if(mutation==Mutation.TRANSFER_SWAPS_PRIOR_ATTEMPT_ACTORS
                        && s.historyCount()==2 && h0Actor!=h1Actor) {
                    int temp=h0Actor;h0Actor=h1Actor;h1Actor=temp;
                }
                add(out,"transfer-"+actor(target),s,new State(
                        target,s.generation()+1,Status.READY,
                        s.nextAttempt(),-1,-1,-1,
                        s.historyCount(),s.h0Attempt(),h0Actor,s.h1Attempt(),h1Actor));
            }
        }

        if(s.status()==Status.READY && s.nextAttempt()<MAX_ATTEMPTS) {
            add(out,"reserve-"+s.nextAttempt(),s,new State(
                    s.owner(),s.generation(),Status.RESERVED,
                    s.nextAttempt()+1,s.nextAttempt(),s.owner(),s.generation(),
                    s.historyCount(),s.h0Attempt(),s.h0Actor(),s.h1Attempt(),s.h1Actor()));
        }

        if(s.status()==Status.RESERVED) {
            add(out,"cancel",s,new State(
                    s.owner(),s.generation(),Status.READY,
                    s.nextAttempt(),-1,-1,-1,
                    s.historyCount(),s.h0Attempt(),s.h0Actor(),s.h1Attempt(),s.h1Actor()));

            if(s.activeActor()==s.owner() && s.activeGeneration()==s.generation()
                    && s.historyCount()<MAX_ATTEMPTS) {
                int count=s.historyCount()+1;
                int h0Attempt=s.h0Attempt(),h0Actor=s.h0Actor();
                int h1Attempt=s.h1Attempt(),h1Actor=s.h1Actor();
                if(s.historyCount()==0) {
                    h0Attempt=s.activeAttempt();h0Actor=s.activeActor();
                } else {
                    h1Attempt=s.activeAttempt();h1Actor=s.activeActor();
                }
                add(out,"claim-"+s.activeAttempt(),s,new State(
                        s.owner(),s.generation(),Status.CLAIMED,
                        s.nextAttempt(),s.activeAttempt(),s.activeActor(),s.activeGeneration(),
                        count,h0Attempt,h0Actor,h1Attempt,h1Actor));
            }
        }

        if(s.status()==Status.CLAIMED) {
            add(out,"unknown",s,new State(
                    s.owner(),s.generation(),Status.UNKNOWN,
                    s.nextAttempt(),s.activeAttempt(),s.activeActor(),s.activeGeneration(),
                    s.historyCount(),s.h0Attempt(),s.h0Actor(),s.h1Attempt(),s.h1Actor()));
        }

        if(s.status()==Status.CLAIMED || s.status()==Status.UNKNOWN) {
            add(out,"no-effect-final",s,new State(
                    s.owner(),s.generation(),Status.READY,
                    s.nextAttempt(),-1,-1,-1,
                    s.historyCount(),s.h0Attempt(),s.h0Actor(),s.h1Attempt(),s.h1Actor()));
            add(out,"complete",s,new State(
                    s.owner(),s.generation(),Status.DONE,
                    s.nextAttempt(),s.activeAttempt(),s.activeActor(),s.activeGeneration(),
                    s.historyCount(),s.h0Attempt(),s.h0Actor(),s.h1Attempt(),s.h1Actor()));
        }

        return out;
    }

    private static void add(List<Edge> edges,String label,State from,State to) {
        if(!from.equals(to)) edges.add(new Edge(label,to));
    }

    private static String violation(State previous,State next) {
        if(next.owner()<P||next.owner()>B) return "owner-domain";
        if(next.historyCount()<0||next.historyCount()>MAX_ATTEMPTS) return "history-count-bound";
        if(next.historyCount()<previous.historyCount()) return "attempt-history-append-only";

        if(previous.historyCount()>=1
                && (previous.h0Attempt()!=next.h0Attempt()||previous.h0Actor()!=next.h0Actor()))
            return "attempt-attribution-stable";
        if(previous.historyCount()>=2
                && (previous.h1Attempt()!=next.h1Attempt()||previous.h1Actor()!=next.h1Actor()))
            return "attempt-attribution-stable";

        if(next.historyCount()>=1
                && (next.h0Attempt()<0||next.h0Actor()<P||next.h0Actor()>B))
            return "attempt-ledger-entry-valid";
        if(next.historyCount()>=2
                && (next.h1Attempt()<0||next.h1Actor()<P||next.h1Actor()>B
                    ||next.h1Attempt()==next.h0Attempt()))
            return "attempt-ledger-entry-valid";

        if((next.status()==Status.RESERVED||next.status()==Status.CLAIMED||next.status()==Status.UNKNOWN)
                && (next.activeActor()!=next.owner()||next.activeGeneration()!=next.generation()))
            return "active-attempt-current-owner";

        if((next.status()==Status.CLAIMED||next.status()==Status.UNKNOWN)
                && !lastHistoryMatchesActive(next))
            return "claimed-attempt-attribution-recorded";

        return null;
    }

    private static boolean lastHistoryMatchesActive(State s) {
        if(s.historyCount()==1)
            return s.h0Attempt()==s.activeAttempt()&&s.h0Actor()==s.activeActor();
        if(s.historyCount()==2)
            return s.h1Attempt()==s.activeAttempt()&&s.h1Actor()==s.activeActor();
        return false;
    }

    private static String actor(int actor) {
        return switch(actor){case P->"P";case A->"A";case B->"B";default->"?";};
    }

    private static List<String> append(List<String> trace,String step) {
        var next=new ArrayList<>(trace);next.add(step);return List.copyOf(next);
    }

    private static void writeReportIfRequested(Result safe,Result mutant) throws IOException {
        String output=System.getProperty("poe.attribution.output","").trim();
        if(output.isEmpty()) return;
        Path path=Path.of(output).toAbsolutePath().normalize();
        if(path.getParent()!=null) Files.createDirectories(path.getParent());
        String json="{\n"
                +"  \"schema\": \"kizuna.poe.attempt-attribution-model-check.v2\",\n"
                +"  \"exploration\": \"reachable-fixpoint\",\n"
                +"  \"max_depth\": "+safe.maxDepth()+",\n"
                +"  \"attempt_slots\": "+MAX_ATTEMPTS+",\n"
                +"  \"safe\": {\"states\": "+safe.states()+", \"transitions\": "+safe.transitions()+", \"exhausted\": "+safe.exhausted()+", \"violation\": null},\n"
                +"  \"mutant\": {\"name\": \"TRANSFER_SWAPS_PRIOR_ATTEMPT_ACTORS\", "
                +"\"invariant\": \""+mutant.violation().invariant()+"\", "
                +"\"trace\": "+quotedArray(mutant.violation().trace())+"}\n"
                +"}\n";
        Files.writeString(path,json,StandardCharsets.UTF_8);
    }

    private static String quotedArray(List<String> values) {
        var parts=new ArrayList<String>();
        for(String value:values) parts.add("\""+value+"\"");
        return "["+String.join(", ",parts)+"]";
    }
}
