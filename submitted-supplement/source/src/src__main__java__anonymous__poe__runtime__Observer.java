package anonymous.poe.runtime;

import java.util.stream.Collectors;

import anonymous.poe.event.ActionOutcomeEvent;
import anonymous.poe.event.CapabilityOutputEvent;
import anonymous.poe.event.CapabilityRequestIntentEvent;
import anonymous.poe.event.Event;
import anonymous.poe.event.SubjectActionIntentEvent;
import anonymous.poe.event.TemporalObservationEvent;
import anonymous.poe.event.UserMessageEvent;
import anonymous.poe.event.WorldChangeEvent;
import anonymous.poe.event.WorldObservationEvent;
import anonymous.poe.model.Message;
import anonymous.poe.presence.EvidenceProvenance;
import anonymous.poe.presence.Presence;
import anonymous.poe.reference.ReferenceContext;
import anonymous.poe.subject.SubjectObject;

/** Pure observer-relative Presence formation boundary. */
public class Observer {

    private static final String WORLD_TARGET = "WORLD";
    private static final String CAPABILITY_TARGET = "CAPABILITY";
    private static final String ACTION_TARGET = "ACTION_OUTCOME";

    public Presence observe(SubjectObject subject, Event event) {
        return observe(subject, event, ReferenceContext.empty());
    }

    public Presence observe(
            SubjectObject subject,
            Event event,
            ReferenceContext referenceContext) {
        if (referenceContext == null) {
            throw new IllegalArgumentException("referenceContext must not be null");
        }

        if (event instanceof anonymous.poe.event.ManagedArtifactObservationEvent artifact) {
            return observe(subject, artifact.authorizedView(subject), referenceContext);
        }
        if (event instanceof anonymous.poe.event.ManagedArtifactObservationEvent.View view) {
            if (!view.observerLineage().equals(subject.getLineageId()))
                throw new SecurityException("Artifact view belongs to another observer");
            return Presence.observed(subject, view.scope().artifact(), view,
                    EvidenceProvenance.WORLD_EVENT,
                    "artifact="+view.scope().artifact()+";target="+view.scope().target()
                            +";occurrence="+view.scope().occurrence()
                            +";sha256="+view.contentSha256()+";bytes="+view.bytes()
                            +";prior_related_failure="+view.priorRelatedFailure(),
                    referenceContext);
        }

        if (event instanceof anonymous.poe.event.ManagedReportObservationEvent report) {
            return observe(subject, report.authorizedView(subject), referenceContext);
        }
        if (event instanceof anonymous.poe.event.ManagedReportObservationEvent.View view) {
            if (!view.observerLineage().equals(subject.getLineageId()))
                throw new SecurityException("Report view belongs to another observer");
            return Presence.observed(subject, view.scope().report(), view,
                    EvidenceProvenance.WORLD_EVENT,
                    "report="+view.scope().report()+";recipient="+view.scope().recipient()
                            +";occurrence="+view.scope().occurrence()+";prior_related_failure="+view.priorRelatedFailure(),
                    referenceContext);
        }

        if (event instanceof CapabilityRequestIntentEvent intent) {
            return Presence.observed(
                    subject,
                    intent.subjectKey(),
                    event,
                    EvidenceProvenance.CONTROL_INTENT,
                    intent.authoritySource()
                            + ":" + intent.request().label()
                            + ":" + intent.request().contract().getSimpleName(),
                    referenceContext);
        }

        if (event instanceof SubjectActionIntentEvent intent) {
            return Presence.observed(
                    subject,
                    intent.subjectKey(),
                    event,
                    EvidenceProvenance.CONTROL_INTENT,
                    intent.authoritySource() + ":" + intent.action().getClass().getSimpleName(),
                    referenceContext);
        }

        if (event instanceof UserMessageEvent speechEvent) {
            Message message = speechEvent.getMessage();
            EvidenceProvenance provenance = message.getSpeakerType() == Message.SpeakerType.SUBJECT
                    ? EvidenceProvenance.SUBJECT_SPEECH
                    : EvidenceProvenance.USER_INPUT;
            return Presence.observed(
                    subject,
                    message.getSpeakerKey(),
                    event,
                    provenance,
                    message.getText(),
                    referenceContext);
        }

        if (event instanceof TemporalObservationEvent temporal) {
            String evidence = "World time passed; shared conversation silence="
                    + temporal.silenceMillis() + "ms; tick=" + temporal.tick();
            return Presence.observed(
                    subject,
                    WORLD_TARGET + ":TIME:" + temporal.tick(),
                    event,
                    EvidenceProvenance.WORLD_EVENT,
                    evidence,
                    referenceContext);
        }

        if (event instanceof CapabilityOutputEvent capabilityOutputEvent) {
            return Presence.observed(
                    subject,
                    CAPABILITY_TARGET + ":" + capabilityOutputEvent.getCapabilityName(),
                    event,
                    EvidenceProvenance.CAPABILITY_OUTPUT,
                    capabilityOutputEvent.evidenceDescription(),
                    referenceContext);
        }

        if (event instanceof ActionOutcomeEvent actionOutcomeEvent) {
            var outcome = actionOutcomeEvent.getOutcome();
            return Presence.observed(
                    subject,
                    ACTION_TARGET + ":" + outcome.actionId(),
                    event,
                    EvidenceProvenance.ACTION_OUTCOME,
                    outcome.status() + ": " + outcome.description(),
                    referenceContext);
        }

        if (event instanceof WorldObservationEvent observation) {
            String evidence = observation.observableFacts().stream()
                    .map(fact -> fact.key() + "=" + fact.value())
                    .limit(12)
                    .collect(Collectors.joining("; "));
            return Presence.observed(subject,
                    WORLD_TARGET + ":OBSERVATION:" + observation.currentLocationId(),
                    event, EvidenceProvenance.WORLD_EVENT, evidence, referenceContext);
        }

        if (event instanceof WorldChangeEvent worldChangeEvent) {
            String evidence = worldChangeEvent.changedFacts().stream()
                    .map(fact -> fact.key() + "=" + fact.value())
                    .collect(Collectors.joining("; "));
            if (evidence.isBlank()) {
                evidence = "World change by " + worldChangeEvent.actorKey();
            }
            return Presence.observed(
                    subject,
                    WORLD_TARGET + ":" + worldChangeEvent.actionId(),
                    event,
                    EvidenceProvenance.WORLD_EVENT,
                    evidence,
                    referenceContext);
        }

        return Presence.observed(
                subject,
                WORLD_TARGET,
                event,
                EvidenceProvenance.WORLD_EVENT,
                event.getClass().getSimpleName(),
                referenceContext);
    }
}
