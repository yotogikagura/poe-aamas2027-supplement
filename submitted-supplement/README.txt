AAMAS 2027 Submission 1817 - Anonymous Supplement

Purpose
-------
This supplement provides supporting evidence and an inspectable anonymous source
snapshot for the bounded lifecycle claims, exact-attempt attribution, cross-
platform exact-head CI, observer-relative artifact admission, and storage fixture.
The main paper is self-contained; reviewers are not required to inspect this
material.

Contents
--------
- AI_ASSISTED_TECHNOLOGY_DISCLOSURE.txt
  Disclosure for AI-assisted research, implementation hardening, and editing.
- RETAINED_AI_PROMPTS_2026-10-01_02.txt
  Exact retained user prompts that materially triggered methodological hardening,
  with concise context notes for the multi-turn interaction.
- EVIDENCE_BOUNDARY_MATRIX.txt
  Abstract claim -> concrete implementation boundary -> executed evidence.
- MUTANT_TRACES.txt
  Counterexample traces from deliberately faulty bounded profiles.
- STORAGE_EXACT_HEAD.txt
  Current exact-head three-point storage/restart measurements and limitations.
- evidence/poe-lifecycle-model-check-{windows,linux}.json
  Exact bounded lifecycle checker results.
- evidence/poe-attempt-attribution-model-check-{windows,linux}.json
  Exact two-slot attempt-ID-to-actor attribution checker results.
- evidence/poe-invariant-evidence-{windows,linux}.json
  Exact-head mapped evidence results. The repository revision identifier alone is
  replaced by ANONYMIZED_EXACT_HEAD for double-blind review.
- evidence/storage-growth-current.csv
  Exact-head Linux storage-growth output.
- source/
  Anonymous source snapshot of the managed-occurrence core, artifact Presence
  path, bounded checkers, claim-specific tests, and evidence map.
- SHA256SUMS.txt
  Hashes of every supplement file except the hash list itself.

Double-blind handling
---------------------
No author names, affiliations, repository URLs, machine names, production URLs,
or original Java package namespace are included. In source/, the package prefix
was mechanically replaced with anonymous.poe while class names, method bodies,
tests, constants, and control flow were left unchanged. The exact repository
revision is withheld from reviewer-facing evidence because it can function as a
searchable repository fingerprint.

Scope
-----
The bounded checks exhaust their stated finite reachable state spaces; they are not proofs of the unbounded system. The provider assumptions in the main
paper remain assumptions. The CI evidence uses deterministic/local test providers
and does not establish real-model quality, real-network delivery, host-power-loss
durability, active-active authority, or arbitrary natural-language semantic
deduplication.
