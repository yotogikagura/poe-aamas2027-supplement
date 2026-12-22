package anonymous.poe.responsibility;

import anonymous.poe.lineage.*;
import anonymous.poe.persistence.CanonicalLineagePersistence;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

/** Draft02 single-owner profile over canonical control records. All indexes below are rebuildable.
 * The shared persistence admission cut also serializes ordinary Advance and lifecycle writes.
 */
@Service
public final class ManagedResponsibilityService {
    public enum Status { READY, RESERVED, CLAIMED, UNKNOWN, DONE, RELEASED }
    public record Commitment(String id, ManagedOccurrenceScope managedScope, String origin, String owner,
            long definitionRevision, long generation, long step, String releaseAuthority,
            Status status, String attempt, String digest, long actorRevision) {
        public ManagedReportScope scope() {
            return new ManagedReportScope(
                    managedScope.subject(), managedScope.target(), managedScope.occurrence());
        }
    }
    public record Permit(String commitmentId, String actor, String attemptId, String digest,
            long generation, long actorRevision, ManagedOccurrenceScope managedScope) {
        public ManagedReportScope scope() {
            return new ManagedReportScope(
                    managedScope.subject(), managedScope.target(), managedScope.occurrence());
        }
    }
    public record Receipt(String caller, String key, String requestDigest, String txid,
            String operation, List<String> children) {
        public Receipt { children=List.copyOf(children); }
    }
    private final CanonicalLineagePersistence store;
    private final PoeAdmissionAuthority authority;
    private final anonymous.poe.journal.ActionJournal actionJournal;
    private final Map<String, Commitment> commitments = new HashMap<>();
    private final Map<String,String> scopes = new HashMap<>();
    private final Map<String,Receipt> receipts = new LinkedHashMap<>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Receipt> entry){return size()>256;}
    };
    private final Map<String,CanonicalResponsibilityConstraintProvider> legacyConstraints=new LinkedHashMap<>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,CanonicalResponsibilityConstraintProvider> e){return size()>64;}
    };
    private final Map<String,Integer> processed = new HashMap<>();
    private final Map<String,CanonicalControlEvent> tails = new HashMap<>();

    public ManagedResponsibilityService(CanonicalLineagePersistence store, PoeAdmissionAuthority authority) {
        this(store,authority,new anonymous.poe.journal.VolatileActionJournal());
    }
    @org.springframework.beans.factory.annotation.Autowired
    public ManagedResponsibilityService(CanonicalLineagePersistence store,PoeAdmissionAuthority authority,
            anonymous.poe.journal.ActionJournal actionJournal) {
        this.store=Objects.requireNonNull(store);this.authority=Objects.requireNonNull(authority);
        this.actionJournal=Objects.requireNonNull(actionJournal);
    }
    private <T> T cut(Supplier<T> operation) {
        return store.withAdmission(() -> { synchronized (this) { refresh(); return operation.get(); } });
    }
    public Commitment inspect(String id) { return cut(() -> commitment(id)); }
    public List<Commitment> owned(String lineage) {
        return cut(() -> commitments.values().stream().filter(c -> c.owner().equals(lineage) && active(c)).toList());
    }
    private static boolean active(Commitment c) { return c.status()!=Status.DONE && c.status()!=Status.RELEASED; }

    public Commitment open(String caller, String owner, String id, ManagedReportScope scope, String releaseAuthority) {
        Objects.requireNonNull(scope);
        return open(caller,owner,id,scope.managedScope(),releaseAuthority);
    }

    public Commitment open(String caller, String owner, String id, ManagedOccurrenceScope scope, String releaseAuthority) {
        Objects.requireNonNull(scope);
        return cut(() -> {
            requireId(id); requireId(releaseAuthority); authority.require(caller,owner,PoeAdmissionAuthority.Operation.OPEN);
            authority.requireAcceptance(caller,owner); var snapshot=live(owner);
            if (commitments.containsKey(id) || scopes.containsKey(scope.key())) throw new IllegalStateException("Commitment or scope already issued");
            if (!releaseAuthority.equals("account:"+caller)) throw new SecurityException("Release authority must identify authenticated issuer");
            var c=new Commitment(id,scope,owner,owner,1,0,1,releaseAuthority,Status.READY,"","",0);
            store.persist(append(snapshot,CanonicalControlEvent.Kind.OPEN,state(c)));
            refresh(); return commitment(id);
        });
    }

    public Commitment revise(String caller, String id, long generation, long revision) {
        return cut(() -> {
            var c=commitment(id); authority.require(caller,c.owner(),PoeAdmissionAuthority.Operation.REVISE);
            checkGeneration(c,generation); if (c.definitionRevision()!=revision) throw new IllegalStateException("Stale definition");
            c=cancelUnclaimed(c); requireReady(c);
            var next=new Commitment(c.id(),c.managedScope(),c.origin(),c.owner(),revision+1,c.generation(),c.step()+1,
                    c.releaseAuthority(),c.status(),"","",0);
            store.persist(append(live(c.owner()),CanonicalControlEvent.Kind.REVISE,state(next)));
            refresh();return commitment(id);
        });
    }

    /** Report compatibility path: legacy Q constraints remain report-specific. */
    public Permit reserve(String caller, String actor, String commitmentId, ManagedReportScope scope, String exactDigest) {
        return reserve(caller,actor,commitmentId,scope,exactDigest,-1);
    }
    public Permit reserve(String caller, String actor, String commitmentId, ManagedReportScope scope, String exactDigest,long invocationRevision) {
        Objects.requireNonNull(scope);
        return reserveInternal(caller,actor,commitmentId,scope.managedScope(),exactDigest,invocationRevision,true);
    }
    public Permit reserve(String caller, String actor, String commitmentId, ManagedOccurrenceScope scope, String exactDigest,long invocationRevision) {
        return reserveInternal(caller,actor,commitmentId,scope,exactDigest,invocationRevision,false);
    }
    private Permit reserveInternal(String caller,String actor,String commitmentId,ManagedOccurrenceScope scope,
            String exactDigest,long invocationRevision,boolean reportConstraints) {
        Objects.requireNonNull(scope);
        return cut(() -> {
            authority.require(caller,actor,PoeAdmissionAuthority.Operation.SEND);
            requireManagedPermission(caller,actor);
            requireDigest(exactDigest);
            String registered=scopes.get(scope.key());
            if (registered==null || !registered.equals(commitmentId)) throw new SecurityException("Managed scope requires its registered commitment");
            var c=commitment(registered); requireReady(c);
            if (!c.owner().equals(actor)) throw new SecurityException("Actor does not own managed occurrence");
            var current=live(actor);
            if(reportConstraints) requireReportConstraints(current);
            if(invocationRevision>=0 && current.admissionRevision()!=invocationRevision)
                throw new IllegalStateException("Late output has stale admission revision");
            String attempt=UUID.randomUUID().toString();
            var next=new Commitment(c.id(),c.managedScope(),c.origin(),actor,c.definitionRevision(),c.generation(),c.step()+1,
                    c.releaseAuthority(),Status.RESERVED,attempt,exactDigest,current.admissionRevision()+1);
            store.persist(append(current,CanonicalControlEvent.Kind.RESERVE,state(next)));
            return new Permit(c.id(),actor,attempt,exactDigest,c.generation(),next.actorRevision(),scope);
        });
    }

    /** Durable one-use claim precedes provider I/O. A lost claim is never redispatched. */
    public void claim(String caller, Permit permit, ManagedReportScope finalScope, String finalDigest) {
        Objects.requireNonNull(finalScope);
        claimInternal(caller,permit,finalScope.managedScope(),finalDigest,true);
    }
    public void claim(String caller, Permit permit, ManagedOccurrenceScope finalScope, String finalDigest) {
        claimInternal(caller,permit,finalScope,finalDigest,false);
    }
    private void claimInternal(String caller,Permit permit,ManagedOccurrenceScope finalScope,
            String finalDigest,boolean reportConstraints) {
        Objects.requireNonNull(finalScope);
        cut(() -> {
            authority.require(caller,permit.actor(),PoeAdmissionAuthority.Operation.SEND);
            requireManagedPermission(caller,permit.actor());
            var c=commitment(permit.commitmentId()); var current=live(permit.actor());
            if(reportConstraints) requireReportConstraints(current);
            if (c.status()!=Status.RESERVED || !c.owner().equals(permit.actor())
                    || !c.attempt().equals(permit.attemptId()) || c.generation()!=permit.generation()
                    || current.admissionRevision()!=permit.actorRevision() || c.actorRevision()!=permit.actorRevision()
                    || !c.managedScope().equals(finalScope) || !permit.managedScope().equals(finalScope)
                    || !c.digest().equals(finalDigest) || !permit.digest().equals(finalDigest))
                throw new SecurityException("Stale or mismatched exact-intent permit");
            store.persist(append(current,CanonicalControlEvent.Kind.CLAIM,state(status(c,Status.CLAIMED))));
            return null;
        });
    }

    public void requireInvocationRevision(String actor,long revision) {
        cut(() -> {if(live(actor).admissionRevision()!=revision)throw new IllegalStateException("Late capability output has stale authority");return null;});
    }
    void noEffectFinal(Permit permit) {
        cut(() -> {
            var c=commitment(permit.commitmentId());
            if(!c.attempt().equals(permit.attemptId()) || (c.status()!=Status.CLAIMED&&c.status()!=Status.UNKNOWN))
                throw new IllegalStateException("NoEffectFinal does not identify a consumed claim");
            var next=new Commitment(c.id(),c.managedScope(),c.origin(),c.owner(),c.definitionRevision(),c.generation(),c.step()+1,c.releaseAuthority(),Status.READY,"","",0);
            store.persist(append(snapshot(c.owner()),CanonicalControlEvent.Kind.NO_EFFECT_FINAL,state(next)));return null;
        });
    }

    public void completed(Permit permit) { resolve(permit,Status.DONE,CanonicalControlEvent.Kind.DONE); }
    public void uncertain(Permit permit) { resolve(permit,Status.UNKNOWN,CanonicalControlEvent.Kind.UNKNOWN); }
    private void resolve(Permit permit, Status status, CanonicalControlEvent.Kind kind) {
        cut(() -> {
            var c=commitment(permit.commitmentId());
            if (!c.attempt().equals(permit.attemptId()) || !c.owner().equals(permit.actor())
                    || (c.status()!=Status.CLAIMED && c.status()!=Status.UNKNOWN))
                throw new IllegalStateException("Resolution does not identify a consumed claim");
            store.persist(append(snapshot(c.owner()),kind,state(status(c,status)))); return null;
        });
    }

    /** No not-found/timeout API is exposed as terminal non-execution evidence. */
    public void reconcileConsumedClaims() {
        cut(() -> {
            for (var c:List.copyOf(commitments.values())) if(c.status()==Status.CLAIMED)
                store.persist(append(snapshot(c.owner()),CanonicalControlEvent.Kind.UNKNOWN,state(status(c,Status.UNKNOWN))));
            return null;
        });
    }

    public Receipt transfer(String caller, String key, String id, String target, long generation) {
        String request=digest(List.of("TRANSFER",id,target,Long.toString(generation)));
        return cut(() -> {
            var prior=retry(caller,key,request); if(prior!=null)return prior;
            var c=commitment(id); authority.require(caller,c.owner(),PoeAdmissionAuthority.Operation.TRANSFER);
            authority.requireAcceptance(caller,target);checkGeneration(c,generation);
            if(c.owner().equals(target))throw new IllegalArgumentException("Transfer needs another owner");
            c=cancelUnclaimed(c);requireReady(c);
            var source=live(c.owner());var destination=live(target);
            CanonicalControlFences.requireNoLiveAttempt(source);CanonicalControlFences.requireNoLiveAttempt(destination);
            var next=new Commitment(c.id(),c.managedScope(),c.origin(),target,c.definitionRevision(),generation+1,c.step()+1,
                    c.releaseAuthority(),Status.READY,"","",0);
            var receipt=new Receipt(caller,key,request,UUID.randomUUID().toString(),"TRANSFER",List.of(target));
            source=append(source,CanonicalControlEvent.Kind.TRANSFER_OUT,Map.of("cid",id,"target",target,"txid",receipt.txid()));
            source=append(source,CanonicalControlEvent.Kind.RECEIPT,receiptFields(receipt));
            destination=append(destination,CanonicalControlEvent.Kind.TRANSFER_IN,state(next));
            store.persistAtomically(List.of(source,destination)); return receipt;
        });
    }

    public Receipt clone(String caller,String key,String parent,String child) {
        return branch(caller,key,parent,List.of(child),List.of(),false);
    }
    public Receipt fork(String caller,String key,String parent,List<String> children,List<PoeDisposition.Entry> dispositions) {
        return branch(caller,key,parent,List.copyOf(children),List.copyOf(dispositions),true);
    }
    private Receipt branch(String caller,String key,String parent,List<String> children,List<PoeDisposition.Entry> dispositions,boolean fork) {
        Objects.requireNonNull(children);Objects.requireNonNull(dispositions);
        if(children.size()<(fork?2:1)||children.size()>16||(!fork&&children.size()!=1))throw new IllegalArgumentException("Invalid child count");
        var inputs=new ArrayList<String>();inputs.add(fork?"FORK":"CLONE");inputs.add(parent);inputs.addAll(children);
        var keys=new HashSet<String>();
        for(var d:dispositions.stream().sorted(java.util.Comparator.comparing(PoeDisposition.Entry::commitmentId)).toList()){if(!keys.add(d.commitmentId()))throw new IllegalArgumentException("Duplicate disposition");
            inputs.add(d.commitmentId());inputs.add(d.disposition() instanceof PoeDisposition.Assign a?"Assign:"+a.childId():"Release:"+((PoeDisposition.Release)d.disposition()).authorityRef());}
        String request=digest(inputs);
        return cut(() -> {
            var prior=retry(caller,key,request);if(prior!=null)return prior;
            authority.require(caller,parent,fork?PoeAdmissionAuthority.Operation.FORK:PoeAdmissionAuthority.Operation.CLONE);
            var source=live(parent);
            CanonicalControlFences.requireNoLiveAttempt(source);
            if(fork && !new CanonicalResponsibilityConstraintProvider().activeCommitments(source.responsibilityHistory()).isEmpty())
                throw new IllegalStateException("Legacy action-Q obligations require explicit resolution before managed Fork");
            var issued=store.lineageIds();var unique=new HashSet<String>();
            for(String child:children){requireId(child);if(!unique.add(child)||child.equals(parent)||issued.contains(child))throw new IllegalArgumentException("Child identity was already issued");}
            var pending=commitments.values().stream().filter(c->c.owner().equals(parent)&&active(c)).toList();
            if(fork&&!keys.equals(pending.stream().map(Commitment::id).collect(java.util.stream.Collectors.toSet())))
                throw new IllegalArgumentException("Fork disposition must cover exactly all active obligations");
            if(!fork&&!dispositions.isEmpty())throw new IllegalArgumentException("Clone cannot transfer obligations");
            for(var c:pending) {
                if(c.status()==Status.CLAIMED||c.status()==Status.UNKNOWN)throw new IllegalStateException("Unresolved effect fences lifecycle");
                if(c.status()==Status.RESERVED)throw new IllegalStateException("Cancel unclaimed reservation before lifecycle");
            }
            for(var d:dispositions){var c=commitment(d.commitmentId());
                if(d.disposition() instanceof PoeDisposition.Assign a){if(!unique.contains(a.childId()))throw new IllegalArgumentException("Assignment target is not a child");authority.requireGenesisAcceptance(caller,parent,a.childId());}
                else {var r=(PoeDisposition.Release)d.disposition();authority.require(caller,parent,PoeAdmissionAuthority.Operation.RELEASE);
                    if(!r.authorityRef().equals(c.releaseAuthority())||!r.authorityRef().equals("account:"+caller))throw new SecurityException("Wrong commitment release authority");}}
            var result=new Receipt(caller,key,request,UUID.randomUUID().toString(),fork?"FORK":"CLONE",children);
            var writes=new LinkedHashMap<String,CanonicalLineageSnapshot>();
            for(String child:children){var genesis=CanonicalLineageState.genesis(child);
                writes.put(child,new CanonicalLineageSnapshot(child,genesis,genesis,List.of(),List.of(),source.memory(),
                        source.internalState(),source.relationState(),source.dispositionState(),source.referenceStrategy(),
                        LineageLifecycleStatus.ACTIVE,new LineageAncestry(parent,source.head().version(),fork?LineageAncestry.Origin.FORK:LineageAncestry.Origin.CLONE)));}
            for(var d:dispositions){var c=commitment(d.commitmentId());
                if(d.disposition() instanceof PoeDisposition.Assign a){var next=new Commitment(c.id(),c.managedScope(),c.origin(),a.childId(),c.definitionRevision(),c.generation()+1,c.step()+1,c.releaseAuthority(),Status.READY,"","",0);
                    var accepted=new LinkedHashMap<>(state(next));accepted.put("acceptedBy",caller);accepted.put("grantParent",parent);
                    writes.put(a.childId(),append(writes.get(a.childId()),CanonicalControlEvent.Kind.TRANSFER_IN,accepted));}
                else source=append(source,CanonicalControlEvent.Kind.RELEASE,state(status(c,Status.RELEASED)));}
            source=append(source,fork?CanonicalControlEvent.Kind.FORK:CanonicalControlEvent.Kind.CLONE,Map.of("txid",result.txid()));
            source=append(source,CanonicalControlEvent.Kind.RECEIPT,receiptFields(result));
            if(fork)source=withStatus(source,LineageLifecycleStatus.TERMINAL);
            var ordered=new ArrayList<CanonicalLineageSnapshot>();ordered.add(source);ordered.addAll(writes.values());
            store.persistAtomically(ordered);return result;
        });
    }

    /** Canonical permission changes invalidate prior admission and first cancel unclaimed reservations. */
    public void setManagedPermission(String caller,String actor,boolean enabled,long expectedRevision) {
        cut(() -> {
            authority.require(caller,actor,PoeAdmissionAuthority.Operation.REVISE);
            var current=live(actor);
            if(current.admissionRevision()!=expectedRevision)throw new IllegalStateException("Stale permission revision");
            for(var c:List.copyOf(commitments.values()))if(c.owner().equals(actor)&&c.status()==Status.RESERVED)cancelUnclaimed(c);
            store.persist(append(live(actor),CanonicalControlEvent.Kind.PERMISSION,
                    Map.of("caller",caller,"enabled",Boolean.toString(enabled))));
            return null;
        });
    }
    private void requireReportConstraints(CanonicalLineageSnapshot current) {
        legacyConstraints.computeIfAbsent(current.lineageId(),ignored->new CanonicalResponsibilityConstraintProvider())
                .constraints(current.responsibilityHistory()).requireAdmissible(anonymous.poe.decision.Decision.speak("managed report"));
    }
    private void requireManagedPermission(String caller,String actor) {
        var events=snapshot(actor).controlEvents();
        for(int i=events.size()-1;i>=0;i--){var event=events.get(i);
            if(event.kind()==CanonicalControlEvent.Kind.PERMISSION&&caller.equals(event.fields().get("caller"))){
                if(!"true".equals(event.fields().get("enabled")))throw new SecurityException("Managed execution permission revoked");
                return;
            }
        }
    }

    public void cancelReservation(String caller,String id) {
        cut(() -> {var c=commitment(id);authority.require(caller,c.owner(),PoeAdmissionAuthority.Operation.REVISE);cancelUnclaimed(c);return null;});
    }
    private Commitment cancelUnclaimed(Commitment c) {
        if(c.status()!=Status.RESERVED)return c;
        var next=new Commitment(c.id(),c.managedScope(),c.origin(),c.owner(),c.definitionRevision(),c.generation(),c.step()+1,c.releaseAuthority(),Status.READY,"","",0);
        store.persist(append(live(c.owner()),CanonicalControlEvent.Kind.CANCEL,state(next)));refresh();return commitment(c.id());
    }
    private Receipt retry(String caller,String key,String request) {
        requireId(caller);requireId(key);var previous=receipts.get(receiptKey(caller,key));
        if(previous==null) {
            // Cold/archive lookup is mandatory. Eviction never turns an old request into creation.
            for(String lineage:store.lineageIds())for(var event:snapshot(lineage).controlEvents())
                if(event.kind()==CanonicalControlEvent.Kind.RECEIPT && caller.equals(event.fields().get("caller"))
                        && key.equals(event.fields().get("key"))) {
                    apply(event);previous=receipts.get(receiptKey(caller,key));
                }
        }
        if(previous!=null&&!previous.requestDigest().equals(request))throw new IllegalArgumentException("request_key already binds different arguments");
        return previous;
    }
    /** Drops only a rebuildable cache; retained canonical receipts remain authoritative. */
    synchronized void evictReceiptCache() { receipts.clear(); }
    private static String receiptKey(String caller,String key){return caller.length()+":"+caller+key;}
    private CanonicalLineageSnapshot snapshot(String id){return store.load(id).orElseThrow(()->new IllegalStateException("Missing canonical lineage "+id));}
    private CanonicalLineageSnapshot live(String id){if(actionJournal.hasUnresolved(id))throw new IllegalStateException("Participant has unresolved ordinary Action journal");var s=snapshot(id);if(s.lifecycleStatus()!=LineageLifecycleStatus.ACTIVE)throw new IllegalStateException("Lineage is not active");return s;}
    private Commitment commitment(String id){var c=commitments.get(id);if(c==null)throw new IllegalArgumentException("Unknown commitment");return c;}
    private static void requireReady(Commitment c){if(c.status()!=Status.READY)throw new IllegalStateException("Scope is not READY: "+c.status());}
    private static void checkGeneration(Commitment c,long generation){if(c.generation()!=generation)throw new IllegalStateException("Stale ownership generation");}
    private static void requireId(String id){CanonicalControlEvent.requireText(id,256,"identifier");}
    private static void requireDigest(String digest){if(digest==null||!digest.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("SHA-256 digest required");}
    private static Commitment status(Commitment c,Status status){return new Commitment(c.id(),c.managedScope(),c.origin(),c.owner(),c.definitionRevision(),c.generation(),c.step()+1,c.releaseAuthority(),status,c.attempt(),c.digest(),c.actorRevision());}

    private static CanonicalLineageSnapshot append(CanonicalLineageSnapshot s,CanonicalControlEvent.Kind kind,Map<String,String> fields){
        var controls=CanonicalControlLog.copyOf(s.controlEvents()).append(
                new CanonicalControlEvent(1,UUID.randomUUID().toString(),kind,s.admissionRevision(),fields,Instant.now()));
        return new CanonicalLineageSnapshot(s.lineageId(),s.genesis(),s.head(),s.history(),s.responsibilityHistory(),s.memory(),s.internalState(),s.relationState(),s.dispositionState(),s.referenceStrategy(),s.lifecycleStatus(),s.ancestry(),controls);
    }
    private static CanonicalLineageSnapshot withStatus(CanonicalLineageSnapshot s,LineageLifecycleStatus status){return new CanonicalLineageSnapshot(s.lineageId(),s.genesis(),s.head(),s.history(),s.responsibilityHistory(),s.memory(),s.internalState(),s.relationState(),s.dispositionState(),s.referenceStrategy(),status,s.ancestry(),s.controlEvents());}
    private static Map<String,String> state(Commitment c){return Map.ofEntries(
            Map.entry("cid",c.id()),Map.entry("scopeType",c.managedScope().domain()),
            Map.entry("report",c.managedScope().subject()),Map.entry("recipient",c.managedScope().target()),
            Map.entry("occurrence",c.managedScope().occurrence()),Map.entry("origin",c.origin()),
            Map.entry("owner",c.owner()),Map.entry("definition",Long.toString(c.definitionRevision())),
            Map.entry("generation",Long.toString(c.generation())),Map.entry("step",Long.toString(c.step())),
            Map.entry("release",c.releaseAuthority()),Map.entry("status",c.status().name()),
            Map.entry("attempt",c.attempt()),Map.entry("digest",c.digest()),
            Map.entry("actorRevision",Long.toString(c.actorRevision())));}
    private static Map<String,String> receiptFields(Receipt r){var m=new LinkedHashMap<String,String>();m.put("caller",r.caller());m.put("key",r.key());m.put("digest",r.requestDigest());m.put("txid",r.txid());m.put("operation",r.operation());m.put("children",Integer.toString(r.children().size()));for(int i=0;i<r.children().size();i++)m.put("child."+i,r.children().get(i));return m;}
    public static String digest(List<String> values){try{var sha=MessageDigest.getInstance("SHA-256");for(String value:values){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);sha.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());sha.update(bytes);}return HexFormat.of().formatHex(sha.digest());}catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}}

    private void refresh(){
        var ids=store.lineageIds();var snapshots=new ArrayList<CanonicalLineageSnapshot>();boolean rebuild=false;
        for(String id:ids){var s=snapshot(id);snapshots.add(s);int count=processed.getOrDefault(id,0);
            if(count>s.controlEvents().size()||(count>0&&!s.controlEvents().get(count-1).equals(tails.get(id))))rebuild=true;}
        if(rebuild){commitments.clear();scopes.clear();receipts.clear();processed.clear();tails.clear();}
        for(var s:snapshots){var events=s.controlEvents();for(int i=processed.getOrDefault(s.lineageId(),0);i<events.size();i++)apply(events.get(i));
            processed.put(s.lineageId(),events.size());if(!events.isEmpty())tails.put(s.lineageId(),events.get(events.size()-1));}
    }
    private void apply(CanonicalControlEvent event){var f=event.fields();
        if(event.kind()==CanonicalControlEvent.Kind.RECEIPT){var children=new ArrayList<String>();int count=Integer.parseInt(f.get("children"));if(count<0||count>16)throw new IllegalStateException("Invalid receipt child count");for(int i=0;i<count;i++)children.add(f.get("child."+i));
            var r=new Receipt(f.get("caller"),f.get("key"),f.get("digest"),f.get("txid"),f.get("operation"),children);var old=receipts.putIfAbsent(receiptKey(r.caller(),r.key()),r);if(old!=null&&!old.equals(r))throw new IllegalStateException("Conflicting canonical receipt");return;}
        if(!f.containsKey("step"))return;
        String scopeType=f.getOrDefault("scopeType","report");
        var managedScope=new ManagedOccurrenceScope(scopeType,f.get("report"),f.get("recipient"),f.get("occurrence"));
        var c=new Commitment(f.get("cid"),managedScope,f.get("origin"),f.get("owner"),Long.parseLong(f.get("definition")),Long.parseLong(f.get("generation")),Long.parseLong(f.get("step")),f.get("release"),Status.valueOf(f.get("status")),f.get("attempt"),f.get("digest"),Long.parseLong(f.get("actorRevision")));
        String previousScope=scopes.putIfAbsent(c.managedScope().key(),c.id());if(previousScope!=null&&!previousScope.equals(c.id()))throw new IllegalStateException("Scope has multiple canonical commitments");
        var old=commitments.get(c.id());if(old!=null){if(!old.origin().equals(c.origin())||!old.managedScope().equals(c.managedScope()))throw new IllegalStateException("Immutable commitment identity changed");if(old.step()==c.step()&&!old.equals(c))throw new IllegalStateException("Conflicting commitment owner/state");}
        if(old==null||old.step()<c.step())commitments.put(c.id(),c);
    }
}
