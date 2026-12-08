@kipina-harness
Feature: Kipinä Adopted Clojure Cycle Harness (bin/kipina-cycle + harness/cycle.clj)
  As the Kipinä operator and clean-room verification driver
  I want a self-contained Babashka Clojure cycle harness inside Kipinä with zero runtime dependency on external repositories
  So that C3/C2/C1 clean-room preparation, candidate sealing, immutable score filing, and 3-layer OCI 1.1 provenance verification are deterministic, auditable, and tamper-evident.

  @item-harness-001
  Scenario: Checklist derivation produces deterministic ordered items from docs/plan/*/spec.feature
    Given the Kipinä repository with stamped scenarios under docs/plan/*/spec.feature
    When "bin/kipina-cycle checklist --out <path>" is executed
    Then it exits 0 emitting JSON with schema "kipina.checklist.v1", total >= 32, slices, and ordered items
    And writes the identical checklist JSON to the requested --out path

  @item-harness-002
  Scenario: Prepare refuses dirty git trees and fences clean HEAD for C3/C2/C1 scoped regeneration
    Given a clean git repository and a dirty git repository
    When "bin/kipina-cycle prepare" is invoked on a dirty working tree
    Then it exits non-zero refusing to prepare on uncommitted edits
    When "bin/kipina-cycle prepare 99 --scope c3 --delete impl/cljs/kipina/service/digital_twin.cljs --scratch <dir>" is invoked on a clean git checkout
    Then it archives HEAD into "<dir>/fenced", deletes the requested target file, strips impl/dist and harness/cycles, and writes "<dir>/checklist.json" and pinned "<dir>/contract.json" with a 40-char source_commit

  @item-harness-003
  Scenario: Seal enforces zero frozen sibling drift under C3 scope and emits deterministic candidate.tar.gz + SHA-256
    Given a prepared C3 scratch directory where only the declared target file was regenerated
    When "bin/kipina-cycle seal 99 --scratch <dir>" is executed
    Then it emits "<dir>/candidate.tar.gz" and matching 64-hex "<dir>/candidate.sha256"
    When a frozen sibling file under impl/cljs/ is modified in the fenced directory
    Then "bin/kipina-cycle seal 99 --scratch <dir>" exits non-zero reporting frozen sibling drift

  @item-harness-004
  Scenario: Score validates complete checklist coverage and enforces immutable scores.json
    Given a prepared scratch checklist and a verdicts file
    When verdicts omit an item, include an unknown item ID, or contain an invalid verdict value
    Then "bin/kipina-cycle score" exits non-zero without writing scores.json
    When valid verdicts cover every checklist item for a fresh cycle number
    Then "bin/kipina-cycle score" writes contract.json, checklist.json, candidate.sha256, verdicts.json, and scores.json
    When "bin/kipina-cycle score" is invoked again for a cycle whose scores.json already exists
    Then it exits non-zero refusing to overwrite immutable scores.json

  @item-harness-005
  Scenario: OCI verification checks receipt bindings, SQLite headers, blob integrity, and --require-sessions
    Given Kipinä's filed Cycles 05 and 06 with 3-layer OCI 1.1 provenance layouts
    When "bin/kipina-cycle verify-oci 05 --require-sessions" and "bin/kipina-cycle verify-oci 06 --require-sessions" are executed
    Then both exit 0 reporting ok true, layer_count 3, has_session_lineage true, and matching provenance_manifest_digest
    When a blob inside a copied OCI provenance layout is tampered or session-lineage.sqlite is absent under --require-sessions
    Then verification exits non-zero refusing the tampered or incomplete layout

  @item-harness-006
  Scenario: Harness self-check validates checklist derivation, Cycles 05 & 06 OCI 1.1 provenance, and immutable score guard
    Given the Kipinä repository
    When "bin/kipina-cycle check" is executed
    Then it exits 0 emitting JSON with ok true, checklist_items >= 32, verified cycle_05 and cycle_06 with has_session_lineage true, and immutable_score_guard true
