# Version migration implementation plan

Goal: let users move settings and optional conversations/API credentials between co-installed DSHA identities without finding a backup file manually.

Architecture: reuse NativeBackupJobs verified Downloads export and NativeDataActivity restore preflight/confirmation. A native migration activity requests an export from another installed migration-capable DSHA, offers explicit data/key choices, and hands the verified archive URI directly to the chosen recipient with a temporary read grant. No private filesystem access, automatic restore, signing changes, or permission transfer.

Tech stack: existing Java Android UI, Android content URI grants, host v5 archives, JUnit/Robolectric.

User instruction: “干活去” opts out of further design questions; proceed with existing project mechanisms. Windows host is not the in-app proroot environment described by dsha-gradle instructions; use local wrapper and existing SDK/cache.

## Review focus

- Invalid or multiple URIs must never reach restore.
- Migration only offers installed, enabled, exported migration-capable DSHA activities, excluding self.
- Credentials default off; completed exports remain sensitive unencrypted Downloads files and this must be explained.
- Only the current accepted export job, with verified readback and a successful result, may enable handoff.
- Rotation must retain operation ownership; process restart must not silently repeat export or restore.

## Task 1: Intent and export-result contracts

- [x] Add behavior tests for exact URI forwarding/read-only grants, invalid payloads, target filtering, and incomplete/foreign jobs.
- [x] Observe missing-feature compile failures, implement the migration contract, observe GREEN.

## Task 2: Native flow

- [x] Add VersionMigrationActivity with explicit source/recipient selection, settings default, optional application scope and native API key consent, existing jobs and restore UI.
- [x] Link from backup page and first-run welcome; register narrow content URI receive and migration request filters.
- [x] Test actual receiving activity forwarding, request-mode safety, and malformed input rejection.

## Task 3: Verification and delivery

- [x] Run targeted Android tests (23 passed), attempt source-only suite (4353 tests, 40 failed, 25 skipped); run formatting and diff checks.
- [x] Request independent read-only whole-diff review; fix all reported material issues. Original review was REQUEST_CHANGES; author regression checks do not relabel it as an independent APPROVE.
- [x] Record results and limitations in docs/version-data-migration.md; no APK publication/installation or device-acceptance claim.
- [ ] Obtain passing Linux CI and real-device migration evidence before treating this as release-ready.

## Decisions and review fixes

- Reused an existing finished, isolated worktree on a new branch based on official main; preserved the older .SESSION-DONE and unrelated branches.
- Kept the existing unencrypted Downloads exporter with explicit disclosure, instead of introducing a new private transfer/crypto protocol. This leaves a sensitive copy for the user to manage.
- Replaced the initial system chooser with a complete native list, avoiding Android's additional-target limit.
- Replaced Activity metadata reads/background posts with the job's immutable verified URI receipt, avoiding missing readback metadata, archive-move races and stale-result delivery.
- Explicit package identities limit discovery; signatures are not authenticated across independently signed builds. The target list states this and requires user selection.
- Fixed credential/scope invalidation and receiver rotation/busy handling. System URI permission behavior is explicitly simulated in Robolectric, whose default ActivityManager otherwise returns success.
- Native Gradle/JDK21 compiles Java17 target bytecode on this Windows host; formatter artifact matches the repository's pinned SHA256. No source or security rule was weakened to make Windows-only failures disappear.
