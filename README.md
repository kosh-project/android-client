# Kosh Android Client

Zero-knowledge encrypted Android gallery and vault client built with Jetpack Compose,
Material 3, Hilt, Room, and Tink, engineered to pair with the Kosh Rust storage server.

The server operates strictly as an untrusted blind storage relay ("Dumb Bucket"); all key
derivation, envelope wrapping, file chunking, thumbnail generation, metadata encryption, and
Delta-CRDT conflict resolution execute locally on device ("The Brain").

## Module Architecture

```
kosh-client/
├── app-gallery/      # Single-Activity Hilt host, navigation router, and Material 3 theme
├── core/
│   ├── model/        # Wire DTOs, NetworkResult taxonomy, sync/CRDT and pairing models
│   ├── crypto/       # MasterVaultKey, Argon2id KEK, AES-GCM envelopes, X25519 curve, PoW, SAS
│   ├── network/      # OkHttp + pinned TOFU TLS, mDNS discovery, blind relay/CAS/sync clients
│   ├── auth/         # Keystore-backed SessionManager, ECDH pairing, internal FIDO2 authenticator
│   └── database/     # Room entities/DAOs, Delta-CRDT engine, streaming upload, snapshots, purge
└── feature/
    ├── auth/         # Server TOFU setup, CameraX QR scanner, 24-word cold storage PDF/TXT backup
    └── gallery/      # Timeline grid, 3-tier encrypted thumbnail cache, batch uploads, folder sync
```

## Key Design Invariants

- **Zero-Knowledge Cryptography (`:core:crypto`):**
  - 32-byte `MasterVaultKey` wrapped client-side under an Argon2id-derived KEK (`AesGcmEnvelope`).
  - Ephemeral X25519 ECDH + HKDF-SHA256 key agreement over blind mailboxes (`:core:auth`).
  - Out-of-band TLS Trust-On-First-Use verification with 12-word BIP-39 SAS & QR pinning.
  - Ephemeral 32-byte per-file DEKs (`MediaUploadPipeline`) zeroized immediately after encryption.
- **Hardware-Backed Authentication (`:core:auth`):**
  - Embedded `InternalFidoAuthenticator` signs WebAuthn assertions via `AndroidKeyStore` P-256
    keys gated by `BiometricPrompt`, supporting `.local` mDNS and private LAN deployments.
- **Offline-First Sync (`:core:database`):**
  - Append-only Delta-CRDT ledger (`files` / `gallery` namespaces) with LWW-Element-Set tie
    breaking (`CrdtRemoteActionApplier`, `CrdtQueueReconciler`, `CrdtSyncEngine`).
  - Modular streaming upload & metadata extraction (`MediaUploadPipeline`,
    `MediaMetadataExtractor`, `MediaExifParser`, `MediaThumbnailPreparer`, `UploadEntityBuilder`,
    `UploadPersistenceCoordinator`).
  - Point-in-time encrypted binary state snapshots (`SnapshotSyncManager`) and strict account
    isolation via `UserDataPurgeCoordinator`.
- **UI & Performance (`:feature:gallery`, `:feature:auth`):**
  - Pure UDF ViewModels (`GalleryViewModel`, `AuthViewModel`, `ServerSetupViewModel`) backed by
    focused coordinators (`GalleryUploadQueueCoordinator`, `GalleryBatchTelemetryTracker`,
    `GallerySyncCoordinator`, `GalleryFolderCoordinator`, `GalleryThumbnailCoordinator`,
    `GalleryPairingCoordinator`, `AuthAccountCoordinator`, `AuthPasskeyCoordinator`,
    `AuthPairingCoordinator`, `PairingQrFulfiller`, `ScannedFingerprintMatcher`).
  - Stateless `*ScreenContent` splits with `@Preview` coverage across auth and gallery screens.
  - Lifecycle-aware `StateFlow` collection (`collectAsStateWithLifecycle`) and hoisted lazy-grid
    upload stage lookups (`GalleryThumbnailProvider.readUploadStage`).
  - Allocation-free `ModifierNodeElement` wheel interpolation (`SmoothWheelScrollModifier`),
    Layout/Draw-phase pull-to-refresh scaling (`PullToRefreshScaffold`, `ExpressiveWavyProgressBar`),
    and 3-tier thumbnail decoding (`EncryptedThumbnailLoader` + `ThumbnailBitmapDecoder`).

## Code & Style Conventions

- **Bounded Line Width:** Keep source lines and KDoc comments at or under 100 columns.
- **Modular Files & Flat Control Flow:** Decompose screens, coordinators, and codecs into focused
  single-responsibility files; validate preconditions with early returns / guard clauses.
- **Coroutine & Secret Hygiene:** Confine blocking I/O to `Dispatchers.IO`, CPU work to
  `Dispatchers.Default`, always rethrow `CancellationException`, and zeroize raw keys in `finally`.
- **Compose Phase Discipline:** Defer scroll/gesture/animation reads to `Modifier.layout`,
  `Modifier.graphicsLayer`, or `Canvas` Draw phase, and hoist Flow collection above lazy grids.

## Build and Verification

```bash
# Run all JVM unit tests across every module
./gradlew testDebugUnitTest --console=plain

# Run Android lint checks
./gradlew lintDebug --console=plain

# Build and install debug APK onto a connected device or Waydroid
./gradlew installDebug --console=plain
```

### Local Development & Waydroid / ADB Workflow

For local backend development against the Kosh Rust server on port `23342`:

```bash
# Forward local server port over ADB
adb reverse tcp:23342 tcp:23342

# Launch on connected Waydroid / device
adb shell am start -n project.kosh.app/.MainActivity
```

## Deep Documentation

Detailed protocol and architecture specifications live in `.agents/`:

- [`architecture.md`](.agents/architecture.md) — Android client layering, storage, and UDF design
- [`server_api.md`](.agents/server_api.md) — Canonical Rust/Axum REST & wire protocol contract
- [`ecdh_mailbox.md`](.agents/ecdh_mailbox.md) — Flow A/B device pairing and blind mailbox exchange
- [`passkey_auth.md`](.agents/passkey_auth.md) — Embedded FIDO2 / WebAuthn ceremony specification
- [`sync_and_ledger.md`](.agents/sync_and_ledger.md) — Delta-CRDT wire framing and snapshot sync
- [`design_principles.md`](.agents/design_principles.md) — 3-tier ergonomics and Compose UI rules
