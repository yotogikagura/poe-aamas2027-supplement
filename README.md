# Supplementary material: Externalizing the Subject

Supplementary material for

> Sumire Uehara. 2027. **Externalizing the Subject: Lineage, Responsibility, and Evidence Across Agent Lifecycle Changes.** Findings of AAMAS 2027 (26th International Conference on Autonomous Agents and Multiagent Systems), Hanoi, Vietnam, 3–7 May 2027.

The paper presents the Presence Object Engine (POE), a lifecycle contract that keeps historical attribution, obligation ownership, and execution authority separate when long-lived agents replace models, recover, and are cloned, transferred, or forked.

## Contents

| Path | What it is |
|---|---|
| `submitted-supplement/` | The supplement exactly as submitted for review (AAMAS 2027 Submission 1817). Every file matches `submitted-supplement/SHA256SUMS.txt`. |
| `submitted-supplement/source/` | Source snapshot: the managed-occurrence core, the artifact adapter and its evidence path, the two bounded model checkers, and the claim-specific tests. |
| `submitted-supplement/MUTANT_TRACES.txt` | Counterexample traces of the deliberately faulty checker profiles. |
| `submitted-supplement/evidence/` | Checker results (JSON) for Windows and Linux, the mapped evidence results, and the storage-growth output. |
| `submitted-supplement/EVIDENCE_BOUNDARY_MATRIX.txt` | Claim → implementation boundary → executed evidence. |
| `submitted-supplement/STORAGE_EXACT_HEAD.txt` | The three-point storage and restart measurements and their limits. |
| `submitted-supplement/AI_ASSISTED_TECHNOLOGY_DISCLOSURE.txt`, `RETAINED_AI_PROMPTS_2026-10-01_02.txt` | AI-use disclosure and retained prompts for the submitted version. |
| `AI_DISCLOSURE_CAMERA_READY.md` | Addendum: AI use during the camera-ready revision. |

## How to read the numbers in the paper

- The lifecycle checker explores a finite reachable-state graph to a fixpoint: 13,608 states, 42,252 transitions, maximum shortest-path depth 21, ten state invariants and two frame conditions. These are deterministic counts, reproduced byte-for-byte on Windows and Linux (`evidence/poe-lifecycle-model-check-*.json`). The checker itself is `source/src/…PoeLifecycleModelCheckerTests.java`.
- The second checker keeps two exact attempt slots: 313 states, 500 transitions, depth 9 (`evidence/poe-attempt-attribution-model-check-*.json`, `…PoeAttemptAttributionModelCheckerTests.java`).
- Each injected fault and its shortest counterexample trace is listed in `MUTANT_TRACES.txt`.

## What this material is not

- It is an inspectable snapshot, **not a standalone build**. The full runtime has further dependencies that are not included.
- The files are unchanged from the double-blind submission. The Java package prefix reads `anonymous.poe`, and the repository revision in the evidence JSON reads `ANONYMIZED_EXACT_HEAD`. Class names, method bodies, tests, constants, and control flow are otherwise those of the evaluated revision.
- The evidence is exhaustive only for the stated bounded abstraction. It is not a proof of the unbounded Java system, and it does not cover a real LLM, real network delivery, or host power loss. See the paper's limitations.

## Rights

Copyright © 2026–2027 Sumire Uehara (ShushuLab). All rights reserved. The material is published so that the paper's claims can be inspected and checked. No license to reuse the source code is granted. The paper itself is published under CC BY 4.0.

## Contact

Sumire Uehara, ShushuLab — yotogi@shu2lab.com
