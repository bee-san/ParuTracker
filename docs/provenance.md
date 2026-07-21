# Clean-room provenance register

This register records external material that materially informed ParuTracker.
It is not a dependency lockfile or SBOM. Add an entry before merging adapted
code, generated code, copied text, or a behavior closely modeled on another
implementation.

## Policy

Record the project or publication, URL, exact version or commit, observed
license, date reviewed, ParuTracker files affected, and one of:

- **Concept only**: general architecture or behavior was studied; no source was
  copied or translated.
- **Independent implementation**: behavior or an algorithm was implemented
  from public descriptions/tests without consulting source while coding.
- **Adapted**: source or text was modified; preserve notices and document the
  compatible license and exact origin.
- **Generated**: identify the generator version and input.

Unlicensed source is never an adaptation source. A compatible license does not
remove attribution, notice, source-offer, or other obligations.

## Research baseline

<!-- markdownlint-disable MD013 -->

| Source | Revision reviewed | Observed license | Use |
| --- | --- | --- | --- |
| [`mizanxali/heimdall`](https://github.com/mizanxali/heimdall) | `194a389a64c3407b0d82a9bebd53d9619054c77a` (2026-07-19) | No declared repository source license | Concept only: staged permissions, freshness states, accuracy presentation, and recovery UX. No source copying or translation permitted. |
| [`Freika/dawarich`](https://github.com/Freika/dawarich) | `5ea231d5977ee0465867315be8267c9f57c85064` (2026-07-19) | AGPLv3 | Concept only: separation of raw points and derived tracks/visits/places, PostGIS operations, incremental jobs, and timeline assembly. ParuTracker algorithms are independently specified in `docs/algorithms.md`. |
| Contributor Covenant | Version 2.1 | CC BY 4.0 | Adapted text in `CODE_OF_CONDUCT.md`; attribution retained. |
| GNU AGPL | Version 3, 2007-11-19 | License text | Verbatim legal text in `LICENSE`; ParuTracker selects the "or later" option. |

<!-- markdownlint-enable MD013 -->

## Contribution entry template

<!-- markdownlint-disable MD013 -->

| Field | Value |
| --- | --- |
| Source and URL | |
| Version/commit and review date | |
| License and notices | |
| Classification | Concept only / Independent implementation / Adapted / Generated |
| Affected paths | |
| Differences and obligations | |

<!-- markdownlint-enable MD013 -->
