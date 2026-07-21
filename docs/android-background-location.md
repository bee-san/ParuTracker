# Android background location

ParuTracker's core Android function is user-enabled location-history recording,
including while its activity is not visible. This requires a location
foreground service and, depending on OS behavior and selected capabilities,
background-location permission. Working code does not by itself satisfy Google
Play policy; declarations, disclosure, privacy policy, and review evidence must
match the shipped artifact.

Policies change. Before every release, recheck the official
[Android background location guidance](https://developer.android.com/develop/sensors-and-location/location/permissions/background)
and [Google Play background-location policy](https://support.google.com/googleplay/android-developer/answer/9799150).

## Product behavior

- Tracking starts from a deliberate action while the app is visible.
- The service declares the location foreground-service type and posts its
  persistent notification immediately.
- Notification actions include Pause and Open.
- Tracking and circle sharing are separate controls.
- The app remains useful for viewing after a permission denial.
- Activity recognition is a separate optional request.
- The app does not keep a WebSocket alive in the tracking service.
- Boot/package replacement recovery occurs only after prior opt-in and where
  platform rules permit.
- After force-stop, Android prevents automatic recovery until the user launches
  or interacts with the app. Diagnostics says so plainly.

## Staged permission flow

1. Identify the selected self-hosted server and explain what is stored there.
2. Demonstrate foreground tracking before asking for all-the-time access.
3. Request precise while-in-use location. Support approximate access with
   reduced accuracy.
4. Request notification permission where required so foreground-service status
   remains visible.
5. Request activity recognition only for the `gms` capability and explain that
   denial leaves modes unknown or server-inferred.
6. Show a prominent background-location disclosure in app context.
7. On Android versions that require it, route the user to the system settings
   page to choose "Allow all the time", then recheck state on return.
8. Offer battery/OEM diagnostics only after a symptom; never silently request
   exemption or open settings.

Do not stack system permission dialogs or make denial a dead end.

## Prominent disclosure draft

Display this immediately before the background-location action, outside the
privacy policy and without requiring scrolling past unrelated content:

> ParuTracker collects precise location to record your location history and,
> only when you enable circle sharing, show it to the circles you choose. This
> continues while the app is closed or not in use. Observations are queued on
> this device and uploaded to the self-hosted server shown here. You can pause
> tracking or sharing at any time.

The screen must name the actual server/operator, link the deployed privacy
policy, and provide equally clear Continue and Not now paths. Update the text
if shipped behavior, recipients, retention, or providers differ.

## Manifest and artifact review

For every flavor and release artifact, verify:

- package/application ID, version, `minSdk`, `targetSdk`, and signature;
- only necessary location, foreground-service, notification, boot, and
  activity permissions;
- `foregroundServiceType="location"` and current foreground-service
  permissions;
- exported components and intent filters;
- narrow cleartext network-security exceptions, if any;
- `gms` dependencies absent from the `oss` artifact;
- disclosure and settings text match actual collection; and
- the installed APK/AAB behavior matches the reviewed source.

Treat minimized/background foreground-service operation as background use for
policy planning even when a particular OS path does not require
`ACCESS_BACKGROUND_LOCATION`.

## Diagnostics

Report precise/approximate state, background grant, notification state,
provider/settings state, battery optimization state, service state, last fix,
queue size, last successful sync, server reachability, and app/server versions.
Diagnostics never promises uninterrupted capture and excludes coordinates and
credentials from shareable output.

## Play submission evidence

Maintain:

- a short video showing the core location-history function, disclosure,
  permission flow, foreground notification, Pause, sharing opt-in/pause, and
  diagnostics;
- background-location and foreground-service declarations tied to the core
  function;
- a public, non-editable privacy-policy URL matching
  [the policy worksheet](android-privacy-and-play-disclosures.md);
- Data Safety answers verified against each flavor, SDK, provider, and operator
  deployment; and
- physical-device evidence from
  [the release template](release-validation/TEMPLATE.md).

Do not claim policy approval before approval is received. Preserve submission
text and screenshots with the release record.

## Battery and reliability

Adaptive sampling starts with longer stationary intervals and shorter movement
intervals; field measurements, not theory, determine release defaults. Validate
screen-off, process death, reboot, offline backlog, permission revocation, poor
signal, and representative OEM battery management.

No Android configuration guarantees a complete path. ParuTracker is not an
emergency or personal safety service.
