# ADR 0003: License the monorepo under AGPL-3.0-or-later

- Status: Accepted
- Date: 2026-07-21

## Context

ParuTracker combines a network service and client applications and is intended
to remain open when modified and offered over a network. Research considered
Heimdall, whose inspected revision declared no source license, and Dawarich,
which is licensed under AGPLv3.

## Decision

License original ParuTracker work under the GNU Affero General Public License,
version 3 or any later version (`AGPL-3.0-or-later`). The repository `LICENSE`
contains the license text. Source distributions and network deployments of
modified versions must satisfy the corresponding-source obligations. The
canonical ParuTracker source is
<https://github.com/bee-san/ParuTracker>.

Use a clean-room implementation policy:

- No Heimdall source may be copied, translated, or adapted without a later
  explicit compatible license and review.
- Dawarich may inform architecture and independently implemented behavior.
  Any source adaptation must be declared, attributed, and reviewed for license
  and notice obligations before merge.
- Dependencies, generated code, copied standards material, and adapted code
  must have recorded provenance and compatible terms.

Contributors license their contributions under `AGPL-3.0-or-later` and certify
that they have the right to do so. No contributor license agreement or
copyright assignment is required unless a later ADR changes that policy.

## Consequences

Operators who modify ParuTracker and let users interact with it over a network
must offer those users the corresponding source as required by AGPL section 13.
Distributors must retain notices and provide source. Dependencies with
incompatible terms cannot be accepted. This ADR is project policy, not legal
advice.
