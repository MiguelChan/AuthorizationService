# Internal gRPC introspection: first vertical slice

This opt-in adapter exposes `finance.identity.v1.IdentityService/IntrospectAccessToken` on a separate mTLS listener. The canonical schema lives in `authorization-grpc-contract/src/main/proto/finance/identity/v1/identity.proto`; generated Java code is built, not checked in. Java 25, gRPC 1.86.0 and Protobuf 4.35.1 match the current Boot runtime. Field numbers and package names are versioned compatibility boundaries; never reuse a removed field number.

The adapter calls the same OauthTokensComponent as `/oauth/introspect`. It adds no new token authority: active application tokens retain their existing issuer, recipient, expiry, credential-version and live endpoint/grant checks. USER is reserved in the contract and is never issued by this adapter. An application subject is not its owner's user identity.

## Authentication and transport

The listener is disabled unless `app.grpc.enabled=true`. When enabled, configure `app.grpc.host` (default loopback), `app.grpc.port`, `app.grpc.cert`, `app.grpc.key`, `app.grpc.ca` and `app.grpc.trust-domain`. All TLS files are required; there is no plaintext option. Issue short-lived client certificates from the configured CA with exactly one URI SAN `spiffe://<trust-domain>/client/<clientId>`. Client certificates require clientAuth EKU; server certificates require serverAuth EKU and a matching server DNS SAN. Private keys and client secrets belong outside Git.

The receiving service sends its own Basic client credentials in `authorization` metadata, separately from the source access token in the protobuf request. Its CA-authenticated URI SAN client ID must match those credentials, and the current credentials must authenticate. The expected audience comes from that authenticated recipient; the protobuf request cannot select it. Duplicate metadata, missing/wrong certificates, SAN mismatch and bad recipient credentials fail before introspection. Trust-store membership alone does not confer recipient identity.

Use a client deadline (Accounts uses three seconds); a missing deadline is rejected. No positive-result cache or HTTP fallback exists. The listener has four workers, a queue of 64, 32 concurrent calls per connection, an 8 KiB inbound message limit and 4 KiB metadata limit. These are starting bounds, not a production capacity claim. Resource channels allow up to 64 KiB response messages for the existing maximum 64 permissions. Both listener and channel shutdown are bounded and checked. Transport logging stays INFO to avoid metadata/payload exposure.

## Results

| Case | Result |
| --- | --- |
| Active application token addressed to this recipient | `active=true`, typed APPLICATION principal and current permissions |
| Invalid/expired/revoked/wrong-recipient/no-live-permission token | `active=false`, no principal |
| Invalid recipient credentials or certificate identity | UNAUTHENTICATED |
| Oversized token or missing deadline | INVALID_ARGUMENT |
| Database/policy dependency unavailable | UNAVAILABLE; no active result |
| Deadline expires | gRPC DEADLINE_EXCEEDED/cancellation; never cached permission |

The existing HTTPS issuance/introspection/revocation contracts remain supported. Revocation applies to subsequent validation snapshots; this is not distributed cancellation of an already authorized request. TLS termination and ingress HTTP/2 still need deployment validation before production exposure.

## Cross-repository contract and rollout

AccountsService carries an explicitly vendored byte-identical copy of the identity proto and owns its AccountsAccessService proto. The E2E checks canonical/mirror equality before building; its CI checkout pins the exact AuthorizationService runtime commit. This avoids an unpublishable Maven dependency or an implicit developer-local build path. A registry/artifact publication strategy is future work; schema changes must update canonical source, mirror and compatibility tests together.

Existing endpoint registrations represent gRPC permissions with HTTP method POST and the exact wire path `/finance.accounts.v1.AccountsAccessService/GetCaller`, action `accounts.caller.read`. This is the explicit first RPC catalog profile: permission IDs, action, method and path must all match. Registration never proxies a method. A future native RPC catalog can replace this profile only with an explicit migration; it must not weaken existing HTTP permission checks.

Run the real two-service fixture from the AccountsService E2E branch with `JAVA_HOME=<Java25> python3 scripts/test-grpc.py --authorization-root <this-checkout>`. It builds serially and owns its loopback servers, disposable PostgreSQL, CA/certificates and probe processes. Successful validation must cover active parity with HTTP, malformed/missing credentials, audience/SAN/permission isolation, expiry, revocation, regrant, credential rotation and auth outage. This is an application-identity foundation, not user login, ledger membership or financial posting implementation.

## Ledger-scoped supplier pilot

Enable `app.grpc.ledger-policy.enabled` on the existing mTLS listener and set
`app.grpc.ledger-policy.accounts-client` and
`app.grpc.ledger-policy.suppliers-client` to distinct operational OAuth client
IDs. AccountsService can write ledger policy after verifying the book owner.
SuppliersService publishes the fixed supplier method and evaluates the presented
token for the exact ledger. Keep the existing OAuth service-level grant for
`suppliers.create`. Publication adds zero permission, and a confirmed explicit
block is observed by the next evaluation. The evaluation response carries the
verified application and client ID only on an allow so the supplier can bind the
request to its mTLS peer and store a caller-scoped idempotency record.
