# Kipinä Open-Standard Vocabulary (Bounded Context #5 — Digital Twin & Attribution)

- **Decision:** `ADR-009` (`docs/architecture/decisions.md`)
- **Machine-Readable Context:** [`specs/kipina-context.jsonld`](../../specs/kipina-context.jsonld) (W3C JSON-LD 1.1)
- **Principle:** Zero proprietary predicates for domain concepts that already have an established W3C or open standard. Every exported Digital Twin note, belief revision, topic, and human attribution (`UR-06`, `UR-07`) is valid **RDF 1.1/1.2**, **JSON-LD 1.1**, and **SPARQL 1.1/1.2** out of the box.

---

## 1. Adopted Open Vocabularies

| Prefix | Standard | Namespace URI | Role in Kipinä Context #5 |
| :--- | :--- | :--- | :--- |
| `prov:` | **W3C PROV-O** | `http://www.w3.org/ns/prov#` | Provenance, human attribution (`UR-07`), multi-hop derivation, and **system-time** assertion lifecycle (`prov:Bundle`, `prov:generatedAtTime`, `prov:invalidatedAtTime`) |
| `schema:` | **Schema.org** | `https://schema.org/` | Notes (`schema:DigitalDocument`), people/URLs (`schema:name`, `schema:url`), lifecycle status (`schema:creativeWorkStatus`), and **valid-time** intervals (`schema:validFrom`, `schema:validThrough`) |
| `skos:` | **W3C SKOS** | `http://www.w3.org/2004/02/skos/core#` | Personal topic taxonomy (`skos:Concept`, `skos:prefLabel`, `skos:broader`, `skos:related`) |
| `dcterms:` | **Dublin Core Terms** | `http://purl.org/dc/terms/` | Document titles, external learning sources (`dcterms:source`), and explicit note replacement (`dcterms:replaces`) |
| `xsd:` | **W3C XML Schema** | `http://www.w3.org/2001/XMLSchema#` | Canonical ISO-8601 timestamps (`xsd:dateTime`) |

---

## 2. Canonical Concept Mapping

| Kipinä Concept | Standard Term | Example / Usage |
| :--- | :--- | :--- |
| Knowledge Note | `schema:DigitalDocument` | `schema:text` (summary), `schema:creativeWorkStatus` (`proposed` \| `confirmed` \| `rejected` \| `superseded`) |
| Assertion Snapshot (Named Graph) | `prov:Bundle` | Wraps a belief assertion with its bi-temporal validity & system-time bounds |
| Valid Time (`UR-06`) | `schema:validFrom` / `schema:validThrough` | When the belief holds in the real world (`xsd:dateTime`) |
| System Time (`UR-06`) | `prov:generatedAtTime` / `prov:invalidatedAtTime` | When Kipinä recorded or superseded the assertion (`xsd:dateTime`) |
| Human Attribution (`UR-07`) | `prov:wasAttributedTo` → `prov:Person` | `schema:name` (teacher/author), `schema:url` (talk/paper/repo URL) |
| Idea Lineage & Superseding | `prov:wasDerivedFrom` / `prov:wasRevisionOf` | Multi-hop SPARQL traversal (`prov:wasDerivedFrom+`) from a canvas or new belief back to original teachers |
| Topic Tagging | `schema:about` → `skos:Concept` | `skos:prefLabel` for personal topic hierarchy |

---

## 3. Why This Matters for Audience of One
- **Lifetime portability:** Exporting your Digital Twin as W3C **N-Quads**, **Turtle/TriG**, or **JSON-LD** means your personal knowledge graph stays readable by any standards-compliant tool (Oxigraph, Apache Jena, Protégé, DuckDB/SQLite scripts) decades from now without Kipinä running.
- **Zero lock-in across storage engines:** Whether backed by SQLite WAL, Oxigraph `0.5`, or XTDB v2 behind `EventStore` (`ADR-008`), the exported semantic contract is identical.
