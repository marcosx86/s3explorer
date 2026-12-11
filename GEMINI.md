# Repository Agent Directives (`s3explorer`)

## 1. MANDATORY: Spec-Driven Development (`SPEC.md` -> `specs/` -> Implementation)

**Hard Directive:** This repository follows strict spec-driven development. High-level architecture, technology stack, data models, navigation, and non-negotiables live in [`SPEC.md`](SPEC.md), with detailed feature specifications in `specs/` (`01-bootstrap.md` and onward).

### Workflow Rules

1. **Source of Truth:**
   - Treat [`SPEC.md`](SPEC.md), `specs/*.md`, and [`README.md`](README.md) as the canonical specification for app architecture, Room schemas/migrations, DataStore preferences, S3 operations, media caching/playback, UI/UX behavior, and F-Droid reproducible build configuration.
2. **Discuss & Confirm Before Editing:**
   - Any proposed modification to behavior, architecture, Room schemas, navigation routes, preferences, or build/repository structure **MUST** first be discussed with concrete suggestions and explicitly confirmed by the user before modifying `SPEC.md` or `specs/*.md`.
3. **Propagate in Strict Order (`SPEC.md` / `specs/` -> Project):**
   - Once confirmed, **first** integrate the change into [`SPEC.md`](SPEC.md) and the affected `specs/*.md` files, **then** replicate those specifications into the codebase and tests, and keep [`README.md`](README.md) in sync when user-facing features or architecture change.
   - Do not implement un-specced behavior ahead of `specs/*.md`.

---

## 2. MANDATORY: Use-Case Driven Test Coverage & Build Verification

**Hard Directive:** Every feature and modification must have automated test coverage modeled around concrete use cases aligned with [`SPEC.md`](SPEC.md) and `specs/*.md`.

### Testing Rules

1. **Cover Real Project Use Cases:**
   - Add or update unit and instrumented tests covering:
     - Connection & profile management (validation, display name fallback, import/export `.dat`, Rclone export, `EncryptedSharedPreferences` / Android Keystore secret handling).
     - Room database schema, migrations (e.g., `S3ObjectEntity` `eTag` migration), and Paging 3 directory queries/sorting/filtering.
     - S3 operations & transfers (`SyncDirectoryUseCase`, folder creation, uploads/downloads, E2E AES-GCM payload encryption, MD5 verification, skip-same-file `HEAD` checks, `TransferManager` state).
     - Media viewer, range-based WebP thumbnail caching (`S3VideoThumbnailFetcher`), Media3 `SimpleCache` (`MediaCacheManager`), inline video playback (`InlineVideoPlayer`), axis-locked gestures, and `FLAG_KEEP_SCREEN_ON`.
     - Global & account settings (`SettingsDataStore`, `ProfilePreferencesDataStore`), biometric AppLock lifecycle, and security boundaries (no credential leakage, SSL trust toggle isolation).
2. **Verify Before Committing:**
   - Run and pass Kotlin compilation and unit tests (`.\gradlew.bat compileDebugKotlin`, `.\gradlew.bat testDebugUnitTest`) before concluding any code or behavior change.
   - When modifying `app/build.gradle.kts`, `proguard-rules.pro`, `AndroidManifest.xml`, or release packaging, also verify `.\gradlew.bat assembleRelease -Pfdroid=true` and preserve F-Droid reproducible build settings (`dependenciesInfo` disabled, `META-INF/version-control-info.textproto` excluded, `ArtProfile` disabled under `-Pfdroid=true`).

---

## 3. MANDATORY: Git Commit at End of Every Prompt Execution

**Hard Directive:** Whenever a prompt execution creates, modifies, or deletes any file in this repository, you **MUST** stage those changes and create a descriptive git commit **before finishing your final response**.

### Commit Rules & Hygiene

1. **One Logical Commit Per Prompt Round:**
   - Do not leave uncommitted changes in the working tree at the end of a prompt execution.
   - Stage only the files intended for the repository (`git add ...`) and verify `git status --short` does not contain unintended work-in-progress edits.
2. **Conventional Commits Format:**
   - `feat(<scope>): ...`, `fix(<scope>): ...`, `docs(<scope>): ...`, `refactor(<scope>): ...`, `test(<scope>): ...`, `chore(<scope>): ...`.
   - Common scopes: `ui`, `explorer`, `viewer`, `player`, `media`, `cache`, `s3`, `db`, `settings`, `security`, `transfers`, `build`, `specs`, `agent`, `ci`.
3. **Never Commit Secrets or Generated Artifacts:**
   - Never commit `*.keystore` (including `the-key.keystore`), `*.jks`, `local.properties`, `google-services.json`, S3 credentials, access/secret keys, or passphrases.
   - Never commit `build/`, `.gradle/`, `.cxx/`, or runtime cache directories.
4. **Keep `specs/` & `README.md` in Sync:**
   - Include updated [`SPEC.md`](SPEC.md), `specs/*.md`, [`README.md`](README.md), code, and tests cleanly within their logical commit(s).

---

## 4. Two-Phase Turn Protocol (Bridging Directives #1 & #3)

1. **Turn Phase A — Proposal / Discussion (Read-Only):**
   - When proposing unconfirmed changes to specs, architecture, or behavior, inspect without modifying repository files, present concrete options/test plans, and wait for user confirmation.
2. **Turn Phase B — Confirmed Execution:**
   - Execute strictly in order: update [`SPEC.md`](SPEC.md) + affected `specs/*.md` -> implement Android/Kotlin code + tests -> update [`README.md`](README.md) if needed -> run verification commands -> commit cleanly -> confirm intended files are committed.
