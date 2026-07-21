# Contributing to ParuTracker

Thank you for improving ParuTracker. Contributions must preserve its
consent-first behavior, reproducible data model, and clean-room provenance.

## Before contributing

1. Read the [architecture decisions](docs/adr/), especially the
   [license decision](docs/adr/0003-license.md).
2. Search [existing issues](https://github.com/bee-san/ParuTracker/issues) and
   keep a change focused on one behavior.
3. For security-sensitive defects, follow [SECURITY.md](SECURITY.md) instead of
   opening a public issue.
4. Do not include real location histories, credentials, invitation codes,
   access tokens, or production database extracts in issues, fixtures, logs,
   screenshots, or commits.

## Clean-room and provenance policy

ParuTracker is an independent implementation. Ideas, public standards,
published research, and documented behavior may inform a contribution, but
source code may be used only when its license is compatible with
`AGPL-3.0-or-later` and its obligations are satisfied.

- Do not copy or translate Heimdall source. The researched revision did not
  declare a source license and must be treated as all-rights-reserved.
- Dawarich may be studied as an architectural reference. Any adapted code must
  be identified before submission, retain required notices, and be reviewed
  for AGPL compatibility.
- Do not remove copyright, attribution, generated-code, or license notices.
- Record non-trivial external inputs in [docs/provenance.md](docs/provenance.md)
  or a focused provenance file. Include project, exact version or commit,
  source URL, license, files affected, and whether the work is adapted or an
  independent reimplementation.
- Generated code must identify its generator and source schema.
- By submitting a contribution, you certify that you have the right to license
  it to the project under `AGPL-3.0-or-later`.

When provenance is uncertain, stop and ask before incorporating the material.

New source files that support comments should use:

```text
SPDX-FileCopyrightText: 2026 ParuTracker contributors
SPDX-License-Identifier: AGPL-3.0-or-later
```

Use the appropriate comment syntax and preserve earlier copyright years and
holders. Generated or third-party files keep their upstream headers and must
not be relabeled as original ParuTracker work.

## Design requirements

Changes must not introduce covert collection, hidden sharing, an administrator
override that forces sharing, or safety/emergency claims. Manual corrections
must survive derivation rebuilds. Raw samples must not be silently rewritten or
deleted by analytics.

Examples and fixtures must be package- and domain-neutral. Use reserved
domains such as `tracker.example.net`, synthetic coordinates, random test
identifiers, and fictional names.

## Development workflow

Use a test-first cycle for behavior changes:

1. Add or update a focused failing test.
2. Implement the smallest coherent change.
3. Run the focused test and the affected suite.
4. Update API, privacy, deployment, or algorithm documentation when a contract
   changes.

Keep commits small and use conventional subjects such as `feat:`, `fix:`,
`docs:`, `test:`, and `chore:`. Do not commit generated secrets, local
environment files, signing material, build outputs, or personal data.

Before proposing a change, run the repository checks applicable to the files
you touched. The root `Makefile` is the canonical entry point once its targets
are available.

## Review checklist

- Authorization is scoped by the authenticated identity, not request-supplied
  user IDs.
- Logs and metrics contain no coordinates, tokens, invitation codes, or
  unnecessary stable personal identifiers.
- Inputs, date ranges, result sizes, and queues are bounded.
- Unit conversions and time-zone behavior are explicit and tested.
- Both `gms` and `oss` behavior remain valid when Android code changes.
- New derivation behavior is versioned, deterministic, and preserves manual
  overrides.
- User-visible privacy or Play declarations are updated where required.
- New dependencies have compatible licenses and are added to provenance/SBOM
  processes.

## Community

Participation is governed by [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).
The canonical contribution target is
<https://github.com/bee-san/ParuTracker>.
