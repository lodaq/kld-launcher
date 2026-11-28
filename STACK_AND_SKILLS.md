# Tech Stack & Skills

This document tracks the exact technology stack and agent skills used in `kld-launcher`. Keep it updated whenever dependencies, SDK/build versions, architecture rules, or installed skills change.

## Tech Stack

* **Language:** Java 17 (`JavaVersion.VERSION_17`), no Kotlin
* **UI & Platform APIs:** Pure Android Framework (`Activity`, `ActivityManager`, `AlarmManager`, `AppOpsManager`, `BiometricPrompt`, `KeyguardManager`, `LocationManager`, `Location`, `NotificationManager`, `UsageStatsManager`, `UsageEvents`, `ListView`, `BaseAdapter`, `LinearLayout`, `TextView`, `ImageView`, `CheckBox`, `LruCache`, `RoleManager`, `PackageManager`, `LauncherApps`, `ShortcutInfo`, `UserManager`, `SharedPreferences`) with programmatic views (no layout XML) and vector drawables for app, navigation, action, and checklist icons
* **Dependencies:** Zero third-party libraries, zero AndroidX, zero Jetpack Compose (enforced by [docs/adr/0002-java-only-zero-dependencies.md](./docs/adr/0002-java-only-zero-dependencies.md))
* **Build System:** Gradle `9.6.0` (Kotlin DSL), Android Gradle Plugin `9.5.3`
* **Android SDK Targets:** `compileSdk 35`, `minSdk 24`, `targetSdk 35`
* **Build Flags & Release Optimization:**
  * `optimization { enable = true }` (R8 code shrinking & optimization, optimized resource shrinking, and `proguard-android-optimize.txt`)
  * `buildConfig = false`
  * `android.nonTransitiveRClass=true`
  * `android.builtInKotlin=false` with `android.sync.suppressAgpWarnings=UNSUPPORTED_PROJECT_OPTION_USE` (preserves Java-only / zero-Kotlin APK per [ADR-0002](./docs/adr/0002-java-only-zero-dependencies.md))
  * `org.gradle.jvmargs=-Xmx2g`
* **Runtime Architecture & Constraints:**
  * Single `Activity` ([MainActivity.java](./app/src/main/java/app/kld/launcher/MainActivity.java), `launchMode="singleTask"`, `stateNotNeeded="true"`)
  * `allowBackup="false"`, `supportsRtl="true"`, `Theme.Black.NoTitleBar`, `KILL_BACKGROUND_PROCESSES` (used only when `Close previous app` is On), `PACKAGE_USAGE_STATS` (used only when `Show time today` is On or `App limits` are set), `REQUEST_DELETE_PACKAGES` (required on Android 9+ to launch the system uninstall prompt from App options), `USE_BIOMETRIC` (used to verify device owner before opening App limits)
  * No services, polling, or app animations. The [Reminder receiver](./app/src/main/java/app/kld/launcher/ReminderDelivery.java) and [Prayer Times receiver](./app/src/main/java/app/kld/launcher/PrayerTimes.java) are private and use `AlarmManager`, `NotificationManager`, and `WindowManager` under the scheduled delivery exception in [ADR 0003](./docs/adr/0003-scheduled-reminder-delivery.md).
  * Reminder permissions are `SYSTEM_ALERT_WINDOW` for floating pills, `POST_NOTIFICATIONS` for alerts, `SCHEDULE_EXACT_ALARM` for exact timing on Android 12 and later, and `RECEIVE_BOOT_COMPLETED` to restore alarms. Prayer times request coarse or fine location at runtime and use it only on-device.

---

## Skills Used

### Project-Local Skills (`.agents/skills/`, tracked in `skills-lock.json`)

| Skill | Source | Purpose in `kld-launcher` |
| :--- | :--- | :--- |
| [r8-analyzer](./.agents/skills/r8-analyzer/SKILL.md) | `android/skills` | Audits Gradle config and R8/ProGuard rules to keep release APK size minimal |
| [android-profiler](./.agents/skills/android-profiler/SKILL.md) | `android/skills` | Trace-backed CPU, memory, startup, and frame profiling (Perfetto / Simpleperf) |
| [anr-audit-and-fix](./.agents/skills/anr-audit-and-fix/SKILL.md) | `android/skills` | Audits main-thread work and ANR risks |
| [android-cli](./.agents/skills/android-cli/SKILL.md) | `android/skills` | Inspects built APKs/AABs, manages devices/emulators, and checks official docs |
| [android-intent-security](./.agents/skills/android-intent-security/SKILL.md) | `android/skills` | Audits `AndroidManifest.xml` exported components and `Intent` handling |
| [gradle-run](./.agents/skills/gradle-run/SKILL.md) | `chrisbanes/skills` | Runs `./gradlew` builds/checks with compact output summaries |
| [simplify-changes](./.agents/skills/simplify-changes/SKILL.md) | `chrisbanes/skills` | Reviews diffs for behavior-preserving simplifications |
| [android-benchmark-comparison](./.agents/skills/android-benchmark-comparison/SKILL.md) | `chrisbanes/skills` | Compares physical-device benchmark configurations when measuring changes |

### Global Skills Used in Workflow

* `performance-optimization` — Compare release APK size and physical-phone startup before and after removing launch tracking
* `find-skills` — Discovered and vetted Android/Java skills for this repository
* `grill-with-docs`, `grilling` — Work through feature design decisions and capture agreed terminology with `domain-modeling`
* `ponytail`, `security-and-hardening` — Keep widget implementation scoped and review local input and delivery boundaries
* `deslop`, `principle-subtract-before-you-add`, `safe-refactor`, `tech-debt`, `domain-modeling`, `grill-me` — Available globally in `~/.agents/skills/` for keeping code minimal and clean

* Collections import uses Android’s local document picker, validates JSON before merging by ID, and stores content in private SharedPreferences. No network permission or dependency is added.

* Widget types are Collection, Prayer times, and Group. Collections retain the existing local delivery engine and store reminder settings with their content; Group/Prayer widget placement lives in private `widgets` preferences. Migration preserves legacy scheduled text as Collections and moves imported azkar into Duas & Azkar. No dependencies or services are added.
* `domain-modeling` — Updated widget, collection, group, and reminder terminology for the collection-owned reminder model.

* Widget order is a per-page list of IDs in private `widgets` preferences, shared across Collection, Prayer times, and Group types. Up/Down controls reuse the Dock sorting action buttons.

* Collection repetition progress is stored with each Collection in private reminder preferences, by entry index and local day (or schedule occurrence when daily stopping is Off). No dependency, service, or polling is added.
