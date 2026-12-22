package anonymous.poe.engine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import anonymous.poe.action.ActionDispatch;
import anonymous.poe.action.ActionOutcome;
import anonymous.poe.action.IgnoreAction;
import anonymous.poe.action.ProfileMigrationAction;
import anonymous.poe.action.ResponsibilityCommitmentAction;
import anonymous.poe.action.ResponsibilityResolutionAction;
import anonymous.poe.action.SpeakAction;
import anonymous.poe.action.SubjectAction;
import anonymous.poe.appraisal.Appraisal;
import anonymous.poe.appraisal.AppraisalEngine;
import anonymous.poe.appraisal.WorldChangeAppraisalEngine;
import anonymous.poe.capability.Capability;
import anonymous.poe.capability.CapabilityRequest;
import anonymous.poe.capability.LLMCapability;
import anonymous.poe.capability.RuntimeCapabilityBinding;
import anonymous.poe.capability.RuntimeCapabilityBindingRegistry;
import anonymous.poe.decision.Decision;
import anonymous.poe.effect.EffectAuthorizationManager;
import anonymous.poe.effect.EffectClass;
import anonymous.poe.event.ActionOutcomeEvent;
import anonymous.poe.event.CapabilityOutputEvent;
import anonymous.poe.event.CapabilityRequestIntentEvent;
import anonymous.poe.event.Event;
import anonymous.poe.event.ProfileMigrationEvent;
import anonymous.poe.event.ReconciliationEvent;
import anonymous.poe.event.ResponsibilityLifecycleEvent;
import anonymous.poe.event.SubjectActionIntentEvent;
import anonymous.poe.event.UserMessageEvent;
import anonymous.poe.journal.ActionJournal;
import anonymous.poe.journal.ActionJournalEntry;
import anonymous.poe.journal.ActionRecoveryContext;
import anonymous.poe.journal.VolatileActionJournal;
import anonymous.poe.lineage.CanonicalLineage;
import anonymous.poe.lineage.CanonicalTransitionCommit;
import anonymous.poe.lineage.LineageLifecycleStatus;
import anonymous.poe.model.Message;
import anonymous.poe.presence.Presence;
import anonymous.poe.profile.SubjectProfile;
import anonymous.poe.recovery.ActionRecoveryResolver;
import anonymous.poe.reference.ReferenceContext;
import anonymous.poe.reference.ReferenceContextBuilder;
import anonymous.poe.responsibility.CanonicalResponsibilityConstraintProvider;
import anonymous.poe.responsibility.ResponsibilityConstraintProvider;
import anonymous.poe.responsibility.ResponsibilityConstraintSet;
import anonymous.poe.review.Review;
import anonymous.poe.runtime.ActionExecution;
import anonymous.poe.runtime.ActionExecutor;
import anonymous.poe.runtime.CanonicalStateUpdater;
import anonymous.poe.runtime.DecisionEngine;
import anonymous.poe.runtime.Observer;
import anonymous.poe.runtime.ObservationAcquisitionPolicy;
import anonymous.poe.runtime.Runtime;
import anonymous.poe.runtime.SelfReviewer;
import anonymous.poe.runtime.SubjectStateReducer;
import anonymous.poe.runtime.TransitionCognition;
import anonymous.poe.runtime.WorkingStateEngine;
import anonymous.poe.runtime.conversation.ConversationInterpreter;
import anonymous.poe.runtime.conversation.DerivedSpeechInterpretation;
import anonymous.poe.service.PromptBuilder;
import anonymous.poe.state.SubjectAttributedState;
import anonymous.poe.state.WorkingSubjectState;
import anonymous.poe.subject.SubjectObject;

/** Execution equipment bound to exactly one SubjectObject and canonical lineage. */
public class KizunaEngine {

    private static final int MAX_OBSERVATION_REENTRIES = 8;

    private SubjectObject subject;
    private CanonicalLineage canonicalLineage;
    private PendingTransition pendingTransition;

    private final Runtime runtime;
    private final LLMCapability initialLlmCapability;
    private final RuntimeCapabilityBindingRegistry runtimeCapabilityBindings;
    private final Observer observer;
    private final DecisionEngine decisionEngine;
    private final ActionExecutor actionExecutor;
    private final SelfReviewer selfReviewer;
    private final CanonicalStateUpdater canonicalStateUpdater;
    private final EffectAuthorizationManager effectAuthorizationManager;
    private final ResponsibilityConstraintProvider responsibilityConstraintProvider;
    private final CanonicalResponsibilityConstraintProvider responsibilityHistoryIndex =
            new CanonicalResponsibilityConstraintProvider();
    private final ReferenceContextBuilder referenceContextBuilder;
    private final AppraisalEngine appraisalEngine;
    private final WorkingStateEngine workingStateEngine;
    private final ConversationInterpreter conversationInterpreter;
    private final ObservationAcquisitionPolicy observationAcquisitionPolicy;

    public KizunaEngine(LLMCapability llmCapability, PromptBuilder promptBuilder) {
        this(
                llmCapability,
                promptBuilder,
                new VolatileActionJournal(),
                new CanonicalResponsibilityConstraintProvider(),
                SubjectStateReducer.retain(),
                new WorldChangeAppraisalEngine());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                new RuntimeCapabilityBindingRegistry());
    }

    /**
     * Production composition constructor: Runtime capability activation is backed by
     * a durable binding/audit registry before the in-memory capability becomes active.
     */
    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            RuntimeCapabilityBindingRegistry runtimeCapabilityBindings) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                runtimeCapabilityBindings,
                ObservationAcquisitionPolicy.none());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            RuntimeCapabilityBindingRegistry runtimeCapabilityBindings,
            ObservationAcquisitionPolicy observationAcquisitionPolicy) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                new CanonicalResponsibilityConstraintProvider(),
                SubjectStateReducer.retain(),
                new WorldChangeAppraisalEngine(),
                runtimeCapabilityBindings,
                observationAcquisitionPolicy);
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            ResponsibilityConstraintProvider responsibilityConstraintProvider) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                responsibilityConstraintProvider,
                SubjectStateReducer.retain(),
                new WorldChangeAppraisalEngine(),
                new RuntimeCapabilityBindingRegistry());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            ResponsibilityConstraintProvider responsibilityConstraintProvider,
            SubjectStateReducer subjectStateReducer) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                responsibilityConstraintProvider,
                subjectStateReducer,
                new WorldChangeAppraisalEngine(),
                new RuntimeCapabilityBindingRegistry());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            ResponsibilityConstraintProvider responsibilityConstraintProvider,
            SubjectStateReducer subjectStateReducer,
            AppraisalEngine appraisalEngine) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                responsibilityConstraintProvider,
                subjectStateReducer,
                appraisalEngine,
                new RuntimeCapabilityBindingRegistry());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            ResponsibilityConstraintProvider responsibilityConstraintProvider,
            SubjectStateReducer subjectStateReducer,
            AppraisalEngine appraisalEngine,
            RuntimeCapabilityBindingRegistry runtimeCapabilityBindings) {
        this(
                llmCapability,
                promptBuilder,
                actionJournal,
                responsibilityConstraintProvider,
                subjectStateReducer,
                appraisalEngine,
                runtimeCapabilityBindings,
                ObservationAcquisitionPolicy.none());
    }

    public KizunaEngine(
            LLMCapability llmCapability,
            PromptBuilder promptBuilder,
            ActionJournal actionJournal,
            ResponsibilityConstraintProvider responsibilityConstraintProvider,
            SubjectStateReducer subjectStateReducer,
            AppraisalEngine appraisalEngine,
            RuntimeCapabilityBindingRegistry runtimeCapabilityBindings,
            ObservationAcquisitionPolicy observationAcquisitionPolicy) {
        if (responsibilityConstraintProvider == null) {
            throw new IllegalArgumentException("responsibilityConstraintProvider must not be null");
        }
        if (subjectStateReducer == null) {
            throw new IllegalArgumentException("subjectStateReducer must not be null");
        }
        if (appraisalEngine == null) {
            throw new IllegalArgumentException("appraisalEngine must not be null");
        }
        if (runtimeCapabilityBindings == null) {
            throw new IllegalArgumentException("runtimeCapabilityBindings must not be null");
        }
        if (observationAcquisitionPolicy == null) {
            throw new IllegalArgumentException("observationAcquisitionPolicy must not be null");
        }
        this.runtime = new Runtime();
        this.initialLlmCapability = llmCapability;
        this.runtimeCapabilityBindings = runtimeCapabilityBindings;
        this.observer = new Observer();
        this.decisionEngine = new DecisionEngine();
        this.actionExecutor = new ActionExecutor(promptBuilder, runtime);
        this.selfReviewer = new SelfReviewer();
        this.canonicalStateUpdater = new CanonicalStateUpdater(runtime, subjectStateReducer);
        this.effectAuthorizationManager = new EffectAuthorizationManager(actionJournal);
        this.responsibilityConstraintProvider = responsibilityConstraintProvider;
        this.referenceContextBuilder = new ReferenceContextBuilder();
        this.appraisalEngine = appraisalEngine;
        this.workingStateEngine = new WorkingStateEngine();
        this.conversationInterpreter = new ConversationInterpreter();
        this.observationAcquisitionPolicy = observationAcquisitionPolicy;
    }

    public void bind(SubjectObject subject, CanonicalLineage canonicalLineage) {
        if (this.subject != null || this.canonicalLineage != null) {
            throw new IllegalStateException("KizunaEngine is already bound to a subject lineage");
        }
        if (subject == null) throw new IllegalArgumentException("subject must not be null");
        if (canonicalLineage == null) throw new IllegalArgumentException("canonicalLineage must not be null");
        if (!subject.getLineageId().equals(canonicalLineage.lineageId())) {
            throw new IllegalArgumentException("Subject lineage does not match canonical lineage");
        }

        canonicalLineage.bindActiveHandle(subject.getId());
        this.subject = subject;
        this.canonicalLineage = canonicalLineage;
        this.runtime.bind(subject);
        this.runtime.deferCanonicalMemory(canonicalLineage::memory);
        if (initialLlmCapability != null) {
            activateCapability(
                    LLMCapability.class,
                    initialLlmCapability,
                    "ENGINE:INITIAL");
        }
    }

    /**
     * Attaches or replaces one Runtime capability without replacing the Subject,
     * canonical lineage, or execution equipment itself.
     */
    public synchronized <T extends Capability> void bindCapability(Class<T> contract, T capability) {
        if (contract == null) throw new IllegalArgumentException("contract must not be null");
        if (capability == null) throw new IllegalArgumentException("capability must not be null");
        requireQuiescentEquipmentBoundary("bind capability");
        activateCapability(contract, capability, "RUNTIME:BIND");
    }

    public synchronized boolean unbindCapability(Class<? extends Capability> contract) {
        if (contract == null) throw new IllegalArgumentException("contract must not be null");
        requireQuiescentEquipmentBoundary("unbind capability");
        if (!runtime.hasCapability(contract)) return false;

        // Durable pointer/audit changes first. While this synchronized boundary is
        // held, no normal decision cycle can observe an un-audited attachment state.
        runtimeCapabilityBindings.unbind(
                subject().getSubjectKey(),
                contract,
                "RUNTIME:UNBIND");
        return runtime.unbindCapability(contract);
    }

    private <T extends Capability> void activateCapability(
            Class<T> contract,
            T capability,
            String authoritySource) {
        RuntimeCapabilityBinding descriptor = RuntimeCapabilityBinding.describe(
                subject().getSubjectKey(),
                contract,
                capability);

        // I12: registry pointer + audit is durable before the implementation object
        // becomes active in Runtime. A crash after this commit but before activation
        // leaves no live process with the new capability; restart can reconstruct the
        // provenance from the committed registry.
        runtimeCapabilityBindings.bind(descriptor, authoritySource);
        runtime.bindCapability(contract, capability);
    }

    public synchronized boolean hasCapability(Class<? extends Capability> contract) {
        if (contract == null) throw new IllegalArgumentException("contract must not be null");
        if (subject == null || canonicalLineage == null) return false;
        return runtime.hasCapability(contract);
    }

    public synchronized ActionDispatch receive(Event event) {
        if (event == null) throw new IllegalArgumentException("event must not be null");
        if (!canonicalLineage().isRunnable()) {
            throw new IllegalStateException(
                    "Subject lineage is not runnable: " + canonicalLineage().lifecycleStatus());
        }
        if (pendingTransition != null) {
            throw new IllegalStateException(
                    "Subject already has unresolved action " + pendingTransition.dispatch().actionId());
        }
        if (effectAuthorizationManager.journal().hasUnresolved(canonicalLineage().lineageId())) {
            throw new IllegalStateException(
                    "Action Journal reconciliation is required before a normal decision cycle");
        }

        SubjectObject current = subject();
        long expectedHeadVersion = canonicalLineage().head().version();
        Event currentEvent = event;
        List<Presence> observationTrail = new ArrayList<>();
        List<TransitionCognition> cognitionTrail = new ArrayList<>();
        int reentryCount = 0;
        CapabilityRequest.EvidenceUse trustedEvidenceUse =
                CapabilityRequest.EvidenceUse.OBSERVE_ONLY;
        String trustedCapabilityBindingId = "";

        ResponsibilityConstraintSet constraints = responsibilityConstraintProvider.constraints(
                canonicalLineage().responsibilityHistory());
        if (constraints == null) {
            throw new IllegalStateException("ResponsibilityConstraintProvider returned null");
        }

        while (true) {
            TransitionStep step = evaluate(current, currentEvent);
            if (currentEvent instanceof CapabilityOutputEvent
                    && !trustedCapabilityBindingId.isBlank()) {
                step = withCapabilityBindingProvenance(
                        step,
                        trustedCapabilityBindingId);
            }
            observationTrail.add(step.interpretivePresence());
            cognitionTrail.add(step.cognition());

            Presence decisionPresence = step.decisionPresence();
            CapabilityRequest plannedAcquisition = null;
            if (!(currentEvent instanceof CapabilityRequestIntentEvent)
                    && !(currentEvent instanceof SubjectActionIntentEvent)) {
                Optional<CapabilityRequest> planned = observationAcquisitionPolicy.requestFor(
                        current,
                        decisionPresence,
                        step.cognition().speechInterpretation());
                if (planned == null) {
                    throw new IllegalStateException(
                            "ObservationAcquisitionPolicy returned null Optional");
                }
                plannedAcquisition = planned.orElse(null);
            }

            Decision decision = decisionEngine.decide(
                    current,
                    decisionPresence,
                    constraints,
                    current.getDispositionState(),
                    step.cognition().appraisal(),
                    step.cognition().speechInterpretation(),
                    trustedEvidenceUse,
                    plannedAcquisition);
            CapabilityRequest invocationRequest = plannedAcquisition;
            if (invocationRequest == null && currentEvent instanceof CapabilityRequestIntentEvent requestIntent)
                invocationRequest = requestIntent.request();
            String invocationBindingId = invocationRequest == null ? "" : runtimeCapabilityBindings
                    .find(current.getSubjectKey(), invocationRequest.contract())
                    .map(RuntimeCapabilityBinding::bindingId).orElse("");
            ActionExecution execution = actionExecutor.execute(
                    current,
                    decision,
                    decisionPresence,
                    step.cognition(),
                    plannedAcquisition);

            if (execution.worldAction() != null) {
                ActionDispatch dispatch = effectAuthorizationManager.authorize(
                        canonicalLineage(),
                        expectedHeadVersion,
                        decision,
                        execution.worldAction(),
                        ActionRecoveryContext.from(event));
                pendingTransition = new PendingTransition(
                        expectedHeadVersion,
                        event,
                        List.copyOf(observationTrail),
                        List.copyOf(cognitionTrail),
                        decision,
                        dispatch,
                        execution.inferenceRequestIds());
                return dispatch;
            }

            if (execution.reentryEvent() == null) {
                throw new IllegalStateException("Transition produced neither world action nor re-entry event");
            }

            CapabilityRequest.EvidenceUse nextEvidenceUse =
                    CapabilityRequest.EvidenceUse.OBSERVE_ONLY;
            String nextBindingId = "";
            CapabilityRequest executedRequest = plannedAcquisition;
            if (executedRequest == null
                    && currentEvent instanceof CapabilityRequestIntentEvent intent) {
                executedRequest = intent.request();
            }
            if (executedRequest != null
                    && execution.reentryEvent() instanceof CapabilityOutputEvent output) {
                nextEvidenceUse = executedRequest.evidenceUse();
                if (output.getStatus() != CapabilityOutputEvent.Status.UNAVAILABLE) {
                    if (invocationBindingId.isBlank()) throw new IllegalStateException(
                            "Capability produced evidence without invocation-time durable binding provenance");
                    nextBindingId = invocationBindingId;
                }
            }

            reentryCount++;
            if (reentryCount > MAX_OBSERVATION_REENTRIES) {
                throw new IllegalStateException(
                        "Observation re-entry limit exceeded: " + MAX_OBSERVATION_REENTRIES);
            }
            currentEvent = execution.reentryEvent();
            trustedEvidenceUse = nextEvidenceUse;
            trustedCapabilityBindingId = nextBindingId;
        }
    }

    private TransitionStep withCapabilityBindingProvenance(
            TransitionStep step,
            String bindingId) {
        if (step == null) throw new IllegalArgumentException("step must not be null");
        if (bindingId == null || bindingId.isBlank()) return step;
        return new TransitionStep(
                step.interpretivePresence().withSourceBindingId(bindingId),
                step.decisionPresence().withSourceBindingId(bindingId),
                step.cognition());
    }

    /**
     * Applies one declarative profile as an explicit, durable canonical state
     * transition. Existing state wins and an already-applied profile is a no-op.
     */
    public synchronized boolean migrateProfile(SubjectProfile profile) {
        if (profile == null) throw new IllegalArgumentException("profile must not be null");
        requireQuiescentLifecycleBoundary("migrate profile");

        SubjectAttributedState currentState = canonicalLineage().attributedState();
        SubjectAttributedState nextState = profile.mergeInto(currentState);
        if (nextState.equals(currentState)) {
            return false;
        }

        long expectedHeadVersion = canonicalLineage().head().version();
        ProfileMigrationEvent event = new ProfileMigrationEvent(profile.id());
        TransitionStep step = evaluate(subject(), event);
        ProfileMigrationAction action = new ProfileMigrationAction(profile.id());
        ActionDispatch dispatch = ActionDispatch.nonEffectful(action);
        ActionOutcome outcome = ActionOutcome.noEffect(
                dispatch,
                "canonical subject profile migrated: " + profile.id());
        Decision decision = Decision.stateMigration(
                "explicit canonical subject profile migration " + profile.id());
        Presence postActionPresence = observer.observe(
                subject(),
                new ActionOutcomeEvent(outcome),
                referenceContextBuilder.build(canonicalLineage()));
        Review review = selfReviewer.review(subject(), outcome, postActionPresence);

        CanonicalTransitionCommit commit = new CanonicalTransitionCommit(
                subject().getLineageId(),
                expectedHeadVersion,
                expectedHeadVersion + 1,
                dispatch.actionId(),
                event,
                List.of(step.interpretivePresence()),
                List.of(step.cognition()),
                decision,
                action,
                outcome,
                postActionPresence,
                review,
                Instant.now());

        canonicalStateUpdater.commitExplicitState(
                canonicalLineage(),
                expectedHeadVersion,
                commit,
                nextState);
        return true;
    }

    /**
     * Establishes a canonical responsibility commitment. Reusing the same id with
     * different content records an explicit revision; an exact repeat is a no-op.
     */
    public synchronized boolean establishResponsibility(
            String commitmentId,
            Set<Decision.ActionType> admissibleActions,
            String reason) {
        requireQuiescentLifecycleBoundary("establish responsibility");

        ResponsibilityCommitmentAction action = new ResponsibilityCommitmentAction(
                commitmentId,
                admissibleActions,
                reason);
        var existing = responsibilityHistoryIndex.activeCommitments(
                canonicalLineage().responsibilityHistory())
                .get(action.commitmentId());
        if (existing != null
                && existing.admissibleActions().equals(action.admissibleActions())
                && existing.reason().equals(action.reason())) {
            return false;
        }

        ResponsibilityLifecycleEvent event = new ResponsibilityLifecycleEvent(
                action.commitmentId(),
                ResponsibilityLifecycleEvent.Operation.ESTABLISHED_OR_REVISED);
        commitResponsibilityTransition(
                action,
                event,
                "canonical responsibility established/revised: " + action.commitmentId());
        return true;
    }

    /**
     * Resolves one active responsibility in canonical Q. Resolution of an already
     * inactive commitment is idempotent and does not create another canonical record.
     */
    public synchronized boolean resolveResponsibility(
            String commitmentId,
            ResponsibilityResolutionAction.Resolution resolution,
            String reason) {
        requireQuiescentLifecycleBoundary("resolve responsibility");

        if (!responsibilityHistoryIndex.activeCommitments(
                canonicalLineage().responsibilityHistory())
                .containsKey(commitmentId)) {
            return false;
        }

        ResponsibilityResolutionAction action = new ResponsibilityResolutionAction(
                commitmentId,
                resolution,
                reason);
        ResponsibilityLifecycleEvent.Operation operation = switch (resolution) {
            case FULFILLED -> ResponsibilityLifecycleEvent.Operation.FULFILLED;
            case RELEASED -> ResponsibilityLifecycleEvent.Operation.RELEASED;
            case OVERRIDDEN -> ResponsibilityLifecycleEvent.Operation.OVERRIDDEN;
        };
        ResponsibilityLifecycleEvent event = new ResponsibilityLifecycleEvent(
                action.commitmentId(),
                operation);
        commitResponsibilityTransition(
                action,
                event,
                "canonical responsibility " + resolution.name().toLowerCase()
                        + ": " + action.commitmentId());
        return true;
    }

    private void commitResponsibilityTransition(
            SubjectAction action,
            ResponsibilityLifecycleEvent event,
            String outcomeDescription) {
        long expectedHeadVersion = canonicalLineage().head().version();
        TransitionStep step = evaluate(subject(), event);
        ActionDispatch dispatch = ActionDispatch.nonEffectful(action);
        ActionOutcome outcome = ActionOutcome.noEffect(dispatch, outcomeDescription);
        Decision decision = Decision.stateMigration(
                "explicit canonical responsibility lifecycle update");
        Presence postActionPresence = observer.observe(
                subject(),
                new ActionOutcomeEvent(outcome),
                referenceContextBuilder.build(canonicalLineage()));
        Review review = selfReviewer.review(subject(), outcome, postActionPresence);

        CanonicalTransitionCommit commit = new CanonicalTransitionCommit(
                subject().getLineageId(),
                expectedHeadVersion,
                expectedHeadVersion + 1,
                dispatch.actionId(),
                event,
                List.of(step.interpretivePresence()),
                List.of(step.cognition()),
                decision,
                action,
                outcome,
                postActionPresence,
                review,
                Instant.now());

        canonicalStateUpdater.commitExplicitState(
                canonicalLineage(),
                expectedHeadVersion,
                commit,
                canonicalLineage().attributedState());
    }

    /** Managed report uses the same Subject, Observer, DecisionEngine and attached model Runtime. */
    public synchronized anonymous.poe.responsibility.ManagedReportAdapter.Prepared prepareManagedReport(
            anonymous.poe.event.ManagedReportObservationEvent report) {
        requireQuiescentLifecycleBoundary("managed report preparation");
        canonicalLineage().refreshFromAuthority();
        Presence presence=observer.observe(subject(),report,ReferenceContext.empty());
        if(decisionEngine.decideManagedReport(presence)!=DecisionEngine.ManagedReportDecision.PREPARE_REPORT)
            throw new IllegalStateException("BLOCKED: managed report requires review");
        responsibilityConstraintProvider.constraints(canonicalLineage().responsibilityHistory())
                .requireAdmissible(Decision.speak("managed report"));
        var view=(anonymous.poe.event.ManagedReportObservationEvent.View)presence.source();
        var binding=runtimeCapabilityBindings.find(subject().getSubjectKey(),LLMCapability.class)
                .orElseThrow(()->new IllegalStateException("Managed report requires a durable model binding"));
        if(!canonicalLineage().isRunnable())throw new IllegalStateException("BLOCKED: terminal managed actor");
        Instant started=Instant.now();String invocationId=java.util.UUID.randomUUID().toString();
        canonicalLineage().appendControl(new anonymous.poe.lineage.CanonicalControlEvent(1,invocationId,
                anonymous.poe.lineage.CanonicalControlEvent.Kind.BINDING,canonicalLineage().admissionRevision(),
                java.util.Map.of("phase","STARTED","binding",binding.bindingId(),"model",binding.model()),started));
        long revision=canonicalLineage().admissionRevision();
        var requestIds=new ArrayList<String>();
        String payload=runtime.generateSpeech("Prepare report content only. Report: "+view.scope().report(),
                List.of(),new anonymous.poe.compute.InferenceExecutionContext(
                        canonicalLineage().lineageId(),canonicalLineage().head().version(),requestIds::add));
        if(canonicalLineage().authoritativeSnapshot().admissionRevision()!=revision)
            throw new IllegalStateException("BLOCKED: late model output after authority changed");
        if(payload==null||payload.length()>16_384)throw new IllegalStateException("BLOCKED: generated payload exceeds report schema");
        canonicalLineage().appendControl(new anonymous.poe.lineage.CanonicalControlEvent(1,invocationId+":completed",
                anonymous.poe.lineage.CanonicalControlEvent.Kind.BINDING,revision,
                java.util.Map.of("phase","COMPLETED","binding",binding.bindingId(),"model",binding.model(),
                        "payloadDigest",anonymous.poe.responsibility.ManagedResponsibilityService.digest(List.of(payload))),Instant.now()));
        return new anonymous.poe.responsibility.ManagedReportAdapter.Prepared(view,payload,binding.bindingId(),
                canonicalLineage().admissionRevision(),started,Instant.now(),requestIds);
    }

    /**
     * Artifact publication uses the same Subject/Observer admission path without
     * requiring an LLM-generated payload.
     */
    public synchronized anonymous.poe.responsibility.ManagedArtifactAdapter.Prepared prepareManagedArtifact(
            anonymous.poe.event.ManagedArtifactObservationEvent artifact) {
        requireQuiescentLifecycleBoundary("managed artifact preparation");
        canonicalLineage().refreshFromAuthority();
        Presence presence=observer.observe(subject(),artifact,ReferenceContext.empty());
        var view=(anonymous.poe.event.ManagedArtifactObservationEvent.View)presence.source();
        if(!canonicalLineage().isRunnable())
            throw new IllegalStateException("BLOCKED: terminal managed actor");
        if(canonicalLineage().authoritativeSnapshot().admissionRevision()!=view.observerRevision())
            throw new IllegalStateException("BLOCKED: artifact evidence became stale before admission");
        return new anonymous.poe.responsibility.ManagedArtifactAdapter.Prepared(
                view.scope(),view.evidenceId(),view.observerLineage(),view.observerRevision(),
                view.contentSha256(),view.bytes());
    }

    public synchronized anonymous.poe.responsibility.ManagedResponsibilityService.Receipt forkManaged(
            anonymous.poe.responsibility.ManagedResponsibilityService responsibilities,
            String caller,String requestKey,List<String> children,
            List<anonymous.poe.responsibility.PoeDisposition.Entry> dispositions) {
        requireQuiescentLifecycleBoundary("managed fork");
        try { return responsibilities.fork(caller,requestKey,canonicalLineage().lineageId(),children,dispositions); }
        finally { canonicalLineage().refreshFromAuthority(); }
    }

    public synchronized void suspend() {
        requireQuiescentLifecycleBoundary("suspend");
        canonicalLineage().suspend();
    }

    public synchronized void resume() {
        if (pendingTransition != null) {
            throw new IllegalStateException("Cannot resume while a Subject transition is pending");
        }
        if (effectAuthorizationManager.journal().hasUnresolved(canonicalLineage().lineageId())) {
            throw new IllegalStateException("Cannot resume before Action Journal reconciliation");
        }
        canonicalLineage().resume();
    }

    public synchronized CanonicalLineage cloneCurrentHead(String childLineageId) {
        requireQuiescentLifecycleBoundary("clone");
        return canonicalLineage().cloneCurrentHead(childLineageId);
    }

    public synchronized List<CanonicalLineage> forkCurrentHead(List<String> childLineageIds) {
        requireQuiescentLifecycleBoundary("fork");
        return canonicalLineage().forkCurrentHead(childLineageIds);
    }

    public synchronized LineageLifecycleStatus lifecycleStatus() {
        return canonicalLineage().lifecycleStatus();
    }

    public synchronized void markDispatched(ActionDispatch dispatch) {
        PendingTransition pending = pendingTransition;
        if (pending == null || !pending.dispatch().actionId().equals(dispatch.actionId())) {
            throw new IllegalArgumentException("Dispatch does not match pending Subject action");
        }
        effectAuthorizationManager.markDispatched(canonicalLineage(),dispatch);
    }

    public synchronized void complete(ActionOutcome outcome) {
        if (outcome == null) throw new IllegalArgumentException("outcome must not be null");
        PendingTransition pending = pendingTransition;
        if (pending == null) throw new IllegalStateException("No unresolved Subject action to complete");
        validateOutcomeMatchesDispatch(pending.dispatch(), outcome);

        if (pending.dispatch().effectClass() == EffectClass.TASK_EFFECTFUL) {
            ActionJournalEntry journalEntry = effectAuthorizationManager.journal()
                    .find(canonicalLineage().lineageId(), pending.dispatch().actionId())
                    .orElseThrow(() -> new IllegalStateException("Missing task-effectful Action Journal entry"));
            if (journalEntry.status() != ActionJournalEntry.Status.DISPATCHED) {
                throw new IllegalStateException(
                        "Task-effectful outcome cannot complete before DISPATCHED journal state");
            }
            effectAuthorizationManager.journal().recordOutcome(canonicalLineage().lineageId(), outcome);
        }

        commitCompletedTransition(
                pending.expectedHeadVersion(),
                pending.dispatch().actionId(),
                pending.initiatingEvent(),
                pending.observationTrail(),
                pending.cognitionTrail(),
                pending.finalDecision(),
                pending.dispatch().action(),
                outcome,
                pending.inferenceRequestIds());

        if (pending.dispatch().effectClass() == EffectClass.TASK_EFFECTFUL) {
            effectAuthorizationManager.journal().close(
                    canonicalLineage().lineageId(), pending.dispatch().actionId());
        }
        pendingTransition = null;
    }

    public synchronized int repairCommittedJournalEntries() {
        int repaired = 0;
        for (ActionJournalEntry entry : effectAuthorizationManager.journal()
                .unresolved(canonicalLineage().lineageId())) {
            if (canonicalLineage().hasCommittedAction(entry.actionId())) {
                effectAuthorizationManager.journal().close(entry.lineageId(), entry.actionId());
                repaired++;
            }
        }
        return repaired;
    }

    public synchronized int reconcileUnresolved(ActionRecoveryResolver resolver) {
        if (resolver == null) throw new IllegalArgumentException("resolver must not be null");

        int reconciled = repairCommittedJournalEntries();
        List<ActionJournalEntry> unresolved = List.copyOf(
                effectAuthorizationManager.journal().unresolved(canonicalLineage().lineageId()));

        for (ActionJournalEntry entry : unresolved) {
            ActionOutcome outcome = resolver.resolve(entry);
            if (outcome == null) {
                throw new IllegalStateException("ActionRecoveryResolver returned null outcome");
            }
            if (!entry.actionId().equals(outcome.actionId())) {
                throw new IllegalStateException("Recovery resolver changed action identity");
            }
            reconcile(outcome);
            reconciled++;
        }
        return reconciled;
    }

    public synchronized void reconcile(ActionOutcome outcome) {
        if (outcome == null) throw new IllegalArgumentException("outcome must not be null");
        if (canonicalLineage().hasCommittedAction(outcome.actionId())) {
            effectAuthorizationManager.journal().close(
                    canonicalLineage().lineageId(), outcome.actionId());
            return;
        }

        ActionJournalEntry entry = effectAuthorizationManager.journal()
                .find(canonicalLineage().lineageId(), outcome.actionId())
                .orElseThrow(() -> new IllegalStateException(
                        "No Action Journal entry for reconciliation action " + outcome.actionId()));
        if (!entry.unresolved()) throw new IllegalStateException("Action Journal entry is already closed");
        if (!actionsEquivalent(entry.action(), outcome.action())) {
            throw new IllegalArgumentException("Reconciled outcome does not match authorized action");
        }
        if (canonicalLineage().head().version() != entry.headVersion()) {
            throw new IllegalStateException("Cannot reconcile against a different canonical Head version");
        }

        if (entry.status() != ActionJournalEntry.Status.OUTCOME_RECORDED) {
            effectAuthorizationManager.journal().recordOutcome(entry.lineageId(), outcome);
        }

        ReconciliationEvent reconciliationEvent = new ReconciliationEvent(
                entry.actionId(), entry.headVersion());
        TransitionStep recoveryStep = evaluate(subject(), reconciliationEvent);
        Event recoveredInitiatingEvent = recoverInitiatingEvent(entry);
        commitCompletedTransition(
                entry.headVersion(),
                entry.actionId(),
                recoveredInitiatingEvent,
                List.of(recoveryStep.interpretivePresence()),
                List.of(recoveryStep.cognition()),
                entry.decision(),
                entry.action(),
                outcome,
                List.of());

        effectAuthorizationManager.journal().close(entry.lineageId(), entry.actionId());
    }

    public synchronized List<ActionJournalEntry> unresolvedJournalEntries() {
        return effectAuthorizationManager.journal().unresolved(canonicalLineage().lineageId());
    }

    private TransitionStep evaluate(SubjectObject current, Event event) {
        if (event instanceof SubjectActionIntentEvent
                || event instanceof ReconciliationEvent) {
            return evaluateExplicitDecisionEvent(current, event);
        }

        ReferenceContext interpretiveContext = appraisalEngine.requiresInterpretiveContext(event)
                ? referenceContextBuilder.build(canonicalLineage())
                : ReferenceContext.empty();
        Presence interpretivePresence = observer.observe(current, event, interpretiveContext);
        DerivedSpeechInterpretation speechInterpretation = event instanceof UserMessageEvent speech
                ? conversationInterpreter.interpret(current, speech)
                : DerivedSpeechInterpretation.none();

        Appraisal appraisal = appraisalEngine.appraise(
                interpretivePresence,
                interpretiveContext,
                canonicalLineage().attributedState());
        if (appraisal == null) {
            throw new IllegalStateException("AppraisalEngine returned null");
        }

        WorkingSubjectState workingState = workingStateEngine.derive(
                appraisal,
                canonicalLineage().referenceStrategy());
        ReferenceContext decisionContext = referenceContextBuilder.build(
                canonicalLineage(),
                workingState.effectiveStrategy(),
                workingState);
        Presence decisionPresence = interpretivePresence.withReferenceContext(decisionContext);
        TransitionCognition cognition = new TransitionCognition(
                appraisal,
                workingState,
                interpretiveContext,
                decisionContext,
                speechInterpretation);
        return new TransitionStep(interpretivePresence, decisionPresence, cognition);
    }

    /**
     * Explicit account control already supplies the candidate World action. It still
     * crosses Final Decision, responsibility constraints, authorization, outcome review
     * and canonical commit, but it does not need a full H/Q/M interpretive lookup or
     * observational capability planning to rediscover an action the controller supplied.
     */
    private TransitionStep evaluateExplicitDecisionEvent(
            SubjectObject current,
            Event event) {
        ReferenceContext emptyContext = ReferenceContext.empty();
        Presence presence = observer.observe(current, event, emptyContext);
        Appraisal appraisal = Appraisal.neutral();
        WorkingSubjectState workingState = workingStateEngine.derive(
                appraisal,
                canonicalLineage().referenceStrategy());
        TransitionCognition cognition = new TransitionCognition(
                appraisal,
                workingState,
                emptyContext,
                emptyContext,
                DerivedSpeechInterpretation.none());
        return new TransitionStep(presence, presence, cognition);
    }

    private Event recoverInitiatingEvent(ActionJournalEntry entry) {
        ActionRecoveryContext context = entry.recoveryContext();
        if (context.userMessageText() != null) {
            String speakerKey = context.userSpeakerKey() == null || context.userSpeakerKey().isBlank()
                    ? "legacy:user"
                    : context.userSpeakerKey();
            String displayName = context.userDisplayName() == null || context.userDisplayName().isBlank()
                    ? "ユーザー"
                    : context.userDisplayName();
            return new UserMessageEvent(new Message(
                    speakerKey,
                    displayName,
                    Message.SpeakerType.HUMAN,
                    context.userMessageText()));
        }
        return new ReconciliationEvent(entry.actionId(), entry.headVersion());
    }

    private void requireQuiescentLifecycleBoundary(String operation) {
        if (!canonicalLineage().isRunnable()) {
            throw new IllegalStateException(
                    "Cannot " + operation + " lineage while status is " + canonicalLineage().lifecycleStatus());
        }
        requireQuiescentEquipmentBoundary(operation);
    }

    private void requireQuiescentEquipmentBoundary(String operation) {
        if (subject == null || canonicalLineage == null) {
            throw new IllegalStateException("Cannot " + operation + " before KizunaEngine is bound");
        }
        if (pendingTransition != null) {
            throw new IllegalStateException(
                    "Cannot " + operation + " while a Subject transition is pending");
        }
        if (effectAuthorizationManager.journal().hasUnresolved(canonicalLineage().lineageId())) {
            throw new IllegalStateException(
                    "Cannot " + operation + " before Action Journal reconciliation");
        }
    }

    private void commitCompletedTransition(
            long expectedHeadVersion,
            String actionId,
            Event initiatingEvent,
            List<Presence> observationTrail,
            List<TransitionCognition> cognitionTrail,
            Decision finalDecision,
            SubjectAction action,
            ActionOutcome outcome,
            List<String> inferenceRequestIds) {

        SubjectObject current = subject();
        ReferenceContext postActionContext =
                initiatingEvent instanceof SubjectActionIntentEvent
                        || initiatingEvent instanceof ReconciliationEvent
                        ? ReferenceContext.empty()
                        : referenceContextBuilder.build(canonicalLineage());
        Presence postActionPresence = observer.observe(
                current,
                new ActionOutcomeEvent(outcome),
                postActionContext);
        Review review = selfReviewer.review(current, outcome, postActionPresence);

        CanonicalTransitionCommit commit = new CanonicalTransitionCommit(
                current.getLineageId(),
                expectedHeadVersion,
                expectedHeadVersion + 1,
                actionId,
                initiatingEvent,
                observationTrail,
                cognitionTrail,
                finalDecision,
                action,
                outcome,
                postActionPresence,
                review,
                Instant.now(),
                inferenceRequestIds);

        canonicalStateUpdater.commit(canonicalLineage(), expectedHeadVersion, commit);
    }

    private void validateOutcomeMatchesDispatch(ActionDispatch dispatch, ActionOutcome outcome) {
        if (!dispatch.actionId().equals(outcome.actionId())) {
            throw new IllegalArgumentException("Outcome actionId does not match pending action");
        }
        if (!actionsEquivalent(dispatch.action(), outcome.action())) {
            throw new IllegalArgumentException("Outcome action does not match pending action");
        }
    }

    private boolean actionsEquivalent(SubjectAction expected, SubjectAction actual) {
        if (expected instanceof SpeakAction expectedSpeak && actual instanceof SpeakAction actualSpeak) {
            return expectedSpeak.getText().equals(actualSpeak.getText());
        }
        if (expected instanceof IgnoreAction && actual instanceof IgnoreAction) {
            return true;
        }
        return expected != null
                && actual != null
                && expected.getClass().equals(actual.getClass())
                && expected.equals(actual);
    }

    private SubjectObject subject() {
        if (subject == null) throw new IllegalStateException("KizunaEngine is not bound to a subject");
        return subject;
    }

    CanonicalLineage canonicalLineage() {
        if (canonicalLineage == null) {
            throw new IllegalStateException("Canonical lineage is not initialized");
        }
        return canonicalLineage;
    }

    private record TransitionStep(
            Presence interpretivePresence,
            Presence decisionPresence,
            TransitionCognition cognition) {
    }

    private record PendingTransition(
            long expectedHeadVersion,
            Event initiatingEvent,
            List<Presence> observationTrail,
            List<TransitionCognition> cognitionTrail,
            Decision finalDecision,
            ActionDispatch dispatch,
            List<String> inferenceRequestIds) {
    }
}
