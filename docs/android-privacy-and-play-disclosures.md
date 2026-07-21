# Android privacy and Play disclosure worksheet

This is a release worksheet and operator privacy-policy template, not legal
advice and not a claim that Google Play has approved ParuTracker. Replace every
bracketed field for the actual published app and instance. A placeholder policy
must not be submitted.

## Published privacy policy template

**App and operator.** ParuTracker is a self-hosted location-history app. This
deployment is operated by `[operator legal/name]`, reachable at `[privacy
contact]`, for the server `[public server URL]`.

**Data collected.** When a user enables tracking, the app may process precise
or approximate latitude/longitude, capture time, accuracy, altitude, speed,
bearing, location provider/mock indicators, optional activity-recognition
evidence, battery/charging state, device/app identifiers and version, sync
diagnostics, circle membership, sharing choices, corrections, exports, and
deletion requests.

**Background use.** Location collection continues while the app is closed or
not in use only after the user enables tracking and grants the required access.
A persistent Android notification provides Pause. Circle sharing is a separate
opt-in and can be paused independently.

**Purposes.** Data is used to preserve offline history, synchronize with the
selected server, display authorized latest locations, derive journeys and
possible activities/visits/places, assemble timelines, diagnose delivery, and
fulfill export/deletion. It is not sold or used for advertising or unrelated
model training.

**Recipients and processors.** The operator can access server data. Authorized
circle members receive data within the user's active sharing scope. Depending
on configuration and flavor, `[list Google Play services, map tile provider,
reverse geocoder, ingress/Tailscale, hosting, monitoring, and backup provider,
or state "none"]` may process limited requests under their own terms.

**Storage and security.** Observations queue on the device and are sent to the
selected self-hosted server using `[HTTPS/encrypted tailnet]`. Device tokens use
Keystore-backed storage; server tokens are stored as hashes. The server needs
plaintext coordinates for PostGIS analysis, so location is not end-to-end
encrypted. No method is completely secure.

**Retention.** Raw history is kept for `[period]`, derived history for
`[period]`, logs/audit events for `[period]`, exports for `[period]`, and
backups for `[period]`. Deleted records may remain inaccessible in rotating
backups until that backup period expires.

**Choices and rights.** Users can deny optional permission, use viewing without
tracking, pause tracking, pause circle sharing, leave circles, revoke devices,
correct derived labels, export their data, and request range/location/account
deletion through `[controls/contact]`. Describe identity verification and
response timing required by the operator's jurisdiction.

**Children.** `[State the deployment's age policy and guardian process.]`
ParuTracker does not provide built-in age verification. Do not claim the app is
directed to children unless the deployment and distribution satisfy all
applicable requirements.

**Changes.** Material changes are published at this URL with an effective date
and, where necessary, fresh notice or consent.

**No safety guarantee.** ParuTracker is not an emergency service, crash
detector, or personal safety monitor. Location may be delayed, missing, or
inaccurate. Contact local emergency services directly.

## In-app prominent disclosure

Use the draft in [Android background location](android-background-location.md)
and customize it to the actual server and recipients. Confirm that it:

- appears before the permission/settings action;
- says "location" and "while the app is closed or not in use";
- explains history and optional circle-sharing purposes;
- identifies local queueing and the selected self-hosted server;
- states that tracking and sharing can be paused; and
- offers a genuine Not now path.

## Data Safety worksheet

Do not answer from this table alone. Inspect the final flavor and every bundled
SDK, then reconcile with the current Play Console taxonomy.

<!-- markdownlint-disable MD013 -->

| Data category | Expected use | Questions before submission |
| --- | --- | --- |
| Precise/approximate location | Core tracking, history, authorized sharing, derivation | Collected off-device? Shared with circle members/providers? Optional deletion and retention accurately stated? |
| Device or other identifiers | Device authentication, deduplication, diagnostics | Is any stable ID sent to SDKs or logs? |
| App activity | Tracking/sharing choices and corrections | Does Play classify any interaction or generated content separately? |
| Health/fitness or activity evidence | Optional motion classification | Does the shipped AR SDK/result meet a sensitive category definition? |
| Diagnostics | Queue/sync/server health | Are crash/analytics SDKs present and do they receive identifiers or location? |

<!-- markdownlint-enable MD013 -->

For self-hosted distribution, distinguish transfer to the user-selected
first-party server from disclosure to independent third parties using Google's
current definitions. Circle sharing and configured providers still require
accurate explanation.

## Foreground service declaration

Describe location as the user-visible core function. The review video and text
must show that collection:

- begins from user action;
- remains visible through an ongoing notification;
- stops from Pause;
- supports a durable personal timeline when offline; and
- is not started to support advertising, covert monitoring, or an unrelated
  convenience feature.

## Release sign-off

Record the policy URLs and submission text in the release-validation artifact.
Privacy, Android, security, and release owners sign that app behavior,
permissions, SDK inventory, video, policy, declarations, and Data Safety
answers agree. Any mismatch blocks publication.
