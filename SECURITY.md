# Security Policy

ParuTracker stores precise location history and should be treated as a
high-sensitivity system.

## Reporting a vulnerability

Do not open a public issue for a suspected vulnerability or include location
data, tokens, invitation codes, credentials, or exploit details in public
discussion. Contact the maintainers through ParuTracker's private
security-advisory form:
<https://github.com/bee-san/ParuTracker/security/advisories/new>. If that
feature is unavailable, request a private contact channel in a
[public issue](https://github.com/bee-san/ParuTracker/issues/new) without
disclosing technical details.

Include the affected version or commit, deployment assumptions, impact,
reproduction steps using synthetic data, and any suggested mitigation. The
maintainers will acknowledge receipt, coordinate investigation and disclosure,
and credit reporters who request credit. A fixed response deadline is not
promised until the project publishes a staffed security contact.

## Supported versions

Before `v1.0.0`, only the latest tagged release is intended to receive security
updates. Unreleased development snapshots are unsupported. This policy will be
replaced with an explicit support table when stable release branches exist.

## Operator responsibilities

- Expose the API only through HTTPS, a private tailnet, or equivalent protected
  ingress. Plain HTTP is confidential only when the surrounding network layer
  actually encrypts it.
- Never publish PostgreSQL directly to an untrusted network.
- Generate unique bootstrap credentials and per-device tokens; revoke lost
  devices and leaked invitations immediately.
- Patch the host, container runtime, reverse proxy, PostGIS image, and
  ParuTracker. Pin release versions instead of tracking `latest`.
- Restrict host, Docker socket, database-volume, and backup access. Encrypt
  backups and test restoration.
- Review logs, metrics labels, support bundles, screenshots, and crash reports
  for sensitive data before sharing them.

Tailscale reduces network exposure but does not replace application
authentication or protect against a compromised tailnet member, device, host,
operator account, or backup.

## Security boundaries

The server operator controls the application, database, encryption
termination, and backups and can access stored data. ParuTracker does not
provide end-to-end encryption for coordinates because the server performs
PostGIS analytics. Device bearer tokens are expected to be hashed at rest on
the server and stored using Android Keystore-backed storage on devices.

The baseline threat analysis is in [docs/threat-model.md](docs/threat-model.md).
Privacy and deletion limitations, including backup retention, are in
[docs/privacy-and-consent.md](docs/privacy-and-consent.md).

## No safety guarantee

ParuTracker is not an emergency service or safety monitor. Security measures
cannot make location complete, current, or accurate, and a security report
channel must not be used to request emergency assistance.
