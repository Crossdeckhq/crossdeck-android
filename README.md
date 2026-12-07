# Crossdeck — Android SDK

[![Maven Central](https://img.shields.io/maven-central/v/com.cross-deck/crossdeck)](https://central.sonatype.com/artifact/com.cross-deck/crossdeck)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)
![minSdk 21](https://img.shields.io/badge/minSdk-21-3DDC84)

The Android SDK for [Crossdeck](https://cross-deck.com/). Error reporting, product
analytics and Google Play payments in one Kotlin library, joined by identity onto
one customer timeline alongside your web and iOS users.

**[Android developer guide →](https://cross-deck.com/docs/android-sdk/)** ·
[All docs](https://cross-deck.com/docs/) · [Changelog](./CHANGELOG.md)

```kotlin
dependencies {
    implementation("com.cross-deck:crossdeck:2.+")
    // Compose apps only:
    implementation("com.cross-deck:crossdeck-compose:2.+")
}
```

> **v2.0** — the first Maven Central release. Auto-tracking (sessions,
> screen views, tap autocapture), performance vitals (cold launch, ANR,
> frame jank), crash capture that chains into Crashlytics or Sentry,
> crash-on-relaunch persistence, network-edge flush, Google Play Billing
> purchases verified server-side, deep-link and push attribution, and a
> `group()` API. The event vocabulary (`session.started`, `page.viewed`,
> `element.clicked`) matches the Swift, Web and React Native SDKs, so one
> dashboard query covers every platform.

## Three pillars

| Pillar | What it does | Why it matters |
| ------ | ------------ | -------------- |
| **Errors** | Uncaught `Throwable` capture (chains into Crashlytics / Sentry), manual `captureError(...)`, stack normalisation, breadcrumbs, `beforeSend` hook. | When something breaks in prod, you get the actual stack and the user's last 50 actions, and you see which paying customer it hit. |
| **Analytics** | Durable, deduplicated, batched event ingest with auto-tracking. Survives crashes, offline and process death. | Funnels, cohorts and revenue analytics rest on never losing or double-counting an event. |
| **Payments** | Google Play Billing purchases verified with the Play Developer API; entitlements cached on device with a synchronous read. | Paywall gates without a network round-trip, backed by a server-verified receipt. |

## Install

The SDK is published to Maven Central under the group `com.cross-deck`
(the Maven Central namespace for cross-deck.com). The Kotlin package you
import is `com.crossdeck`.

### Gradle (Kotlin DSL)

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// app/build.gradle.kts
dependencies {
    implementation("com.cross-deck:crossdeck:2.+")

    // Optional — Jetpack Compose screen tracking
    // (com.crossdeck.compose.CrossdeckScreen / Modifier.crossdeckScreen).
    // Only add this if your app uses Compose.
    implementation("com.cross-deck:crossdeck-compose:2.+")
}
```

### Gradle (Groovy DSL)

```groovy
// app/build.gradle
dependencies {
    implementation 'com.cross-deck:crossdeck:2.+'
    // Optional — Jetpack Compose helpers:
    implementation 'com.cross-deck:crossdeck-compose:2.+'
}
```

Requires `minSdk = 21` (Android 5.0+), Java 17, Kotlin 1.9+.
`crossdeck-compose` additionally requires Jetpack Compose in your app
(it declares Compose runtime/ui 1.6.7 as a floor; your Compose BOM wins).

## Quickstart

```kotlin
import com.crossdeck.Crossdeck
import com.crossdeck.CrossdeckOptions
import com.crossdeck.Environment

class MyApplication : Application() {
    lateinit var cd: Crossdeck

    override fun onCreate() {
        super.onCreate()
        cd = Crossdeck.start(
            this,
            CrossdeckOptions(
                appId = "app_android_acme01",
                publicKey = "cd_pub_live_...",
                environment = Environment.PRODUCTION,
                captureUncaughtExceptions = true,   // crash reporting (off by default)
            ),
        )
    }
}

// Track an event
cd.track("paywall_seen", mapOf("variant" to "annual"))

// Identify a customer
cd.identify(userId = "user_847", email = "jane@example.com", traits = mapOf("plan" to "pro"))

// Synchronous paywall gate (safe from any thread, never blocks on network)
if (cd.isEntitled("pro_features")) {
    showProUI()
} else {
    showPaywall()
}

// Manual error capture
try {
    riskyOperation()
} catch (e: Throwable) {
    cd.captureError(e)
}

// Drain before app shutdown (suspend — call from a coroutine)
runBlocking { cd.flush() }
```

## Google Play Billing

Crossdeck verifies every Google Play purchase on the server and turns it
into entitlements on the customer's record. The SDK does not depend on the
Play Billing Library: your app keeps its own `BillingClient` and hands each
result to Crossdeck.

**1. Connect Google Play in the dashboard.** Upload a Play Console service
account and point Real-Time Developer Notifications at your Crossdeck topic.
Step by step: [Connect Google Play](https://cross-deck.com/docs/connect-google/).

**2. Forward purchase updates.**

```kotlin
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.crossdeck.BillingPurchase
import com.crossdeck.handleBillingResult

private fun Purchase.toCrossdeck() = BillingPurchase(
    productId = products.first(),
    orderId = orderId,
    purchaseToken = purchaseToken,
    purchaseTimeMillis = purchaseTime,
    signature = signature,
    isAcknowledged = isAcknowledged,
)

val listener = PurchasesUpdatedListener { result, purchases ->
    cd.handleBillingResult(
        responseCode = result.responseCode,
        purchases = purchases?.map { it.toCrossdeck() },
    ) { purchase, outcome ->
        outcome.onSuccess { /* verified; acknowledge the purchase with Play now */ }
        outcome.onFailure { err -> Log.w("billing", "sync failed", err) }
    }
}
```

`handleBillingResult` records `purchase.completed` immediately, then calls
`POST /purchases/sync` with the purchase token and product ID for every
purchase that has a token. The backend checks the token
against the Google Play Developer API and returns the customer's updated
entitlements. Renewals, cancellations, refunds and grace periods after that
arrive through Real-Time Developer Notifications, with no app code.

Crossdeck never acknowledges or consumes on your behalf: acknowledge each
purchase with Play after the sync succeeds, as Google requires.

**Restoring a purchase** on a new device:

```kotlin
import com.crossdeck.AuditRail

val result = cd.syncPurchases(
    rail = AuditRail.GOOGLE,
    purchaseToken = purchase.purchaseToken,
    productId = purchase.products.first(),
)
result.entitlements   // List<PublicEntitlement>, verified by the server
```

Pass `productId`: Google needs it to look up a one-time product. The same
purchase sent through `handleBillingResult` and `syncPurchases` produces the
same request body and idempotency key, so the second call replays the first.

The full flow, including one-time products, acknowledgement and testing with
license testers, is in the [Google Play purchases guide](https://cross-deck.com/docs/google-play-purchases/).

## Bank-grade contracts

These are the data-integrity guarantees the SDK ships with, and the
patterns it enforces. They are the SAME contracts that govern the
Web, Node, React Native, and Swift SDKs.

### Events

- **Never lost.** Buffered events are persisted to
  `SharedPreferences` on every enqueue. The in-flight batch is held
  in a dedicated `pendingBatch` slot so a crash mid-HTTP-request
  leaves the batch intact on disk for the next launch.
- **Never double-inserted.** Each batch gets a stable
  `Idempotency-Key` reused across retries. Server-side dedup
  collapses retries to a single insert.
- **4xx hard stop.** A permanent 4xx (auth, payload broken) is
  routed to the `onPermanentFailure` callback and dropped — it
  will never block newer events behind a dead batch. The 408
  (Request Timeout) and 429 (Rate Limit) carve-outs stay retryable.
- **`Retry-After` honoured.** Server is authoritative on its own
  rate budget. Clamped at 24h as a sanity cap.
- **Auto-flush on app background.** `ActivityLifecycleCallbacks`
  ships pending events when any activity pauses, so the few
  seconds Android gives before suspension always include a drain.

### Errors

- **`beforeSend` hook.** Final filter before an error event leaves
  the device. Return `null` to drop. Replaceable at runtime via
  `setErrorBeforeSend(...)`.
- **Self-request skip.** The SDK's own HTTP errors against its own
  ingest endpoint are skipped — no feedback loops.
- **Chains into prior `UncaughtExceptionHandler`.** When you turn
  on `captureUncaughtExceptions`, Crossdeck captures the handler
  that was registered before us (Crashlytics, Sentry, Bugsnag) and
  forwards every uncaught throw to it AFTER our snapshot. Both
  reporters keep working.
- **Breadcrumbs.** Ring buffer of the user's last 50 actions
  attached to every captured error. Scrubbed for PII.

### Entitlements

- **Customer-scoped.** The cache key is `(developerUserId, entitlements)`.
  A read for a different customer returns `null` — never leaks a
  prior user's entitlements after identify.
- **Synchronous read.** `isEntitled(...)` returns instantly from
  cache. Paywall gates do not block on network.
- **Outage = preserve.** A Crossdeck outage MUST NOT fail a paying
  customer down to free. `markRefreshFailed` records the failure
  WITHOUT invalidating the cache — last-known-good wins until the
  next successful refresh.

### Purchases

- **Single backend contract.** Auto-track (`handleBillingResult`)
  and manual (`syncPurchases`) share `POST /purchases/sync` —
  one wire shape, no drift between paths.
- **Canonical rail token.** Android emits `rail = "google"` on the
  wire — matches `PaymentRail` in `backend/src/lib/types.ts`. The
  backend verifies the purchase token with the Google Play
  Developer API and the entitlement is live on return.
- **Typed errors — no silent swallow.** A failed `/purchases/sync`
  surfaces on THREE independent channels:
  1. `purchase.sync_failed` analytics event with `errorType`,
     `errorCode`, `statusCode`, `requestId`, `productId` —
     visible in dashboards.
  2. Optional `onSyncResult: (BillingPurchase, Result<Unit>) ->
     Unit` callback on `handleBillingResult` — `Result.failure`
     carries the [CrossdeckError] with the typed envelope.
  3. `options.debugLogger` with the full typed structure
     (`error_type`, `error_code`, `status_code`, `request_id`,
     `product_id`) — visible in dev-mode logs.
- **Funnel event before sync.** `purchase.completed` /
  `purchase.refunded` fires immediately on a successful billing
  result; the dashboard row appears even if the backend sync is
  still in flight.

### Identity

- **`anonymousId` persists across launches** until `reset()`.
- **`reset()` after an identified user regenerates `anonymousId`**,
  so the next anonymous session is not linked to that user.
- **Per-user entitlement cache isolation (v1.4.1).** Bank-grade
  three-layer contract — a freshly identified user must never
  observe the prior user's entitlements via any sync read path:
  - **(a) Physical key separation.** Each user's cache lives under
    `crossdeck:entitlements:<sha256(userId)>` — distinct from
    every other user on the device. A botched in-memory wipe
    cannot cross-read because the storage keys differ.
  - **(b) Unconditional in-memory wipe on identify.** Every
    `identify(userId)` flips the active suffix, nilling the
    snapshot before returning. Even same-id re-identify wipes;
    a tiny redundant rebuild is cheaper than a leak.
  - **(c) Logout-grade `reset()` wipe.** `reset()` reads the
    persisted index and removes every per-user slot on the
    device — a shared-device logout can never leave another
    user's entitlements readable.

### Privacy

- **PII scrubber on by default.** `<email>` and `<card>` tokens
  replace anything that looks like an email or payment card. Walks
  nested maps and lists recursively, depth-guarded.
- **Default-grant consent.** Both analytics and errors on by
  default — matches the platform-wide contract. Wire opt-out via
  `setConsent(ConsentState(analytics = false))` for cookie-banner
  / EU AGE-gate flows.
- **`respectDnt = true` denies all consent before auto-tracking
  starts**, so nothing is sent, not even the first `session.started`.
  It cannot be undone at runtime: `setConsent` is ignored.

### `CrossdeckContracts` — typed access to the bundled contract registry

The SDK ships the full bank-grade contract registry as an indexed
JAR resource. Query it at runtime:

```kotlin
import com.crossdeck.CrossdeckContracts
import com.crossdeck.ContractPillar
import com.crossdeck.ContractStatus

for (contract in CrossdeckContracts.all()) {
    Log.i("crossdeck", "${contract.id} (${contract.pillar.wire})")
}

val isolation = CrossdeckContracts.byId("per-user-cache-isolation")
    ?: error("entitlement isolation contract missing")
check(isolation.status == ContractStatus.ENFORCED)

CrossdeckContracts.byPillar(ContractPillar.ENTITLEMENTS)
CrossdeckContracts.withStatus(ContractStatus.PROPOSED)
CrossdeckContracts.findByTestName("identify B makes A entitlements unreachable from in-memory")
CrossdeckContracts.sdkVersion       // "2.0.2"
CrossdeckContracts.bundledIn        // "com.cross-deck:crossdeck:2.0.2"
```

The `Contract` data class + `ContractPillar`/`ContractStatus`/`ContractAppliesTo` enums are public. The binary-stability promise (which fields are guaranteed across patch/minor releases) is documented inline on [`Contracts.kt`](./crossdeck/src/main/kotlin/com/crossdeck/Contracts.kt) and at [cross-deck.com/docs/contracts](https://cross-deck.com/docs/contracts/).

### `cd.reportContractFailure(input)` — surface contract test failures

When a contract test asserts and fails — in your CI, a dogfood run, or a customer integration test — fire a typed `crossdeck.contract_failed` event over the **Crossdeck reliability channel**. This is one-way operational telemetry to the Crossdeck operations team (Privacy Policy §6, "Flow B"); it never enters your `track(...)` pipeline, never shows in your dashboard, never bills against your event quota. The wire shape is schema-locked:

```kotlin
import com.crossdeck.ContractFailureInput
import com.crossdeck.ContractFailureRunContext
import com.crossdeck.ContractTestRef

cd.reportContractFailure(ContractFailureInput(
    contractId = "per-user-cache-isolation",
    failureReason = "expected isolation across user switch, got cross-read",
    runContext = if (System.getenv("CI") != null)
        ContractFailureRunContext.CI
    else
        ContractFailureRunContext.DOGFOOD,
    runId = System.getenv("GITHUB_RUN_ID") ?: java.util.UUID.randomUUID().toString(),
    testRef = ContractTestRef(
        file = "EntitlementCacheIsolationTest.kt",
        name = "identify B makes A entitlements unreachable from in-memory",
    ),
))
```

The report travels on the reliability channel, separate from your own events: it never appears in your dashboard and never counts against your event quota.

Properties stamped on the wire:

| Property | Source |
|----------|--------|
| `contract_id` | caller |
| `sdk_version`, `sdk_platform` | auto-stamped (Android ships `sdk_platform: "android"`) |
| `failure_reason`, `run_context`, `run_id` | caller |
| `test_file`, `test_name` | set when `testRef` is provided |
| `device_class` | optional, set by caller (categorical bucket — e.g. `"phone"`, `"tablet"`, `"tv"`, `"emulator"`) |

The wire shape is schema-locked; per-SDK assertion tests gate it on every release. Free-form `extra` keys are not accepted — adding a field requires an amendment to the schema-lock contract first.

`runContext` is one of `CI`, `DOGFOOD`, `CUSTOMER_APP` — the wire vocabulary matches the other SDKs so dashboards collapse cleanly across platforms. For a JUnit `TestWatcher`-driven reporter that emits one event per failed contract test, see [Contracts](https://cross-deck.com/docs/contracts/).

## Platforms

- Android 5.0+ (API 21+)
- Kotlin 1.9+, Java 17 toolchain
- Google Play Billing (any Play Billing Library version; the SDK takes plain
  purchase fields, so there is no version coupling)

## Dependencies

Three small, ubiquitous runtime dependencies:
`kotlinx-coroutines-android` and AndroidX `lifecycle-process` /
`lifecycle-common` (for foreground/background detection). HTTP goes through
`java.net.HttpURLConnection` and JSON through `org.json`, both on the
platform. No OkHttp, Moshi or kotlinx-serialization, so your build never
inherits a version pin from us.

## License

MIT — see [LICENSE](./LICENSE).

---

## Support

Bugs and feature requests belong in this repository's
[issues](https://github.com/Crossdeckhq/crossdeck-android/issues). For anything touching your
account or data, [contact us](https://cross-deck.com/contact/) rather than opening a public issue.

**Security:** report vulnerabilities privately to **security@cross-deck.com** — see
[SECURITY.md](SECURITY.md).

Crossdeck is an independent product created and operated by
[Cross Constellation](https://crossconstellation.com/).
