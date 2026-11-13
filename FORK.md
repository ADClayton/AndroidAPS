# ADClayton/AndroidAPS fork: developer guide

This file covers this fork only: how it differs from upstream, how to set up a new Windows PC, and
how to build, test, sign, install and release. For AAPS itself, see the upstream
[README](README.md), [CONTRIBUTING](CONTRIBUTING.md) and the wiki at https://wiki.aaps.app.

Facts here were checked against the repo and the original dev machine on 2026-11-13. Anything
marked **(unverified)** could not be confirmed from files, git history or the machine.

**Never commit secrets.** No password, key alias value, token or keystore file belongs in this repo.
Wherever this guide needs one, it gives the *name* of the value and where it is stored.

---

## 1. What this fork is

| | |
|---|---|
| Fork | https://github.com/ADClayton/AndroidAPS (remote `origin`) |
| Upstream | https://github.com/nightscout/AndroidAPS (remote `upstream`) |
| Default branch | `master` |
| Base | upstream `master` at release **3.4.2.6** (merge commit `9fef8cdc53`, 2026-08-18) |

**What `master` contains.** Upstream 3.4.2.6, plus one thing that should not be there: a `.vs/`
folder (Visual Studio/Copilot index files) that was committed by accident in `a89c21a31b`
("Removed maui app"). The earlier MAUI companion app (`maui/`, PRs #1 to #3) was added and then
removed again, so no MAUI code is left on `master`.

**Fork feature work** happens on feature branches that open PRs into `master`:

- `feature/dash-tempbasal-sync-and-glucose-alarms` (PR #7, open, 17 commits ahead of `master`).
  Design notes and status are in `docs/plan-dash-tbr-and-glucose-alarms.md` on that branch.
  - **Part 1: Omnipod Dash.** `OmnipodDashPumpPlugin.verifyPumpState()` no longer always raises
    the modal "Temp basal status not as expected" alarm. It raises the loud modal only when the
    mismatch cannot self-correct *and* fresh BG predicts a low. Otherwise it posts a silent INFO
    notice. The branch adds a shared, unit-tested `GlucosePredictor` in
    `core/interfaces/.../aps/GlucosePredictor.kt`.
  - **Part 2: a new General plugin, "Glucose alarm".** It lives in
    `plugins/main/.../general/glucosealarm/` and gives local, on-phone predictive high/low alarms:
    two tiers (warning is 2 beeps, urgent is 3), time-of-day blocks with per-block thresholds,
    prediction windows and enables, a 1-minute repeat until snoozed, and bundled WAV tones in
    `plugins/main/src/main/res/raw/glucose_alarm_*.wav`.
  - Build changes on the branch: `gradle.properties` raises `kotlin.daemon.jvm.options` to
    `-Xmx6g` and adds `org.gradle.tooling.parallel=true`. `.gitignore` adds `/keystore/`.
- `codex/create-dotnet-maui-app-for-omnipod-pump` (PR #6, open since 2025-12-16): a stale MAUI
  scaffold. It is not part of the current work.

> These items exist on the feature branch, not yet on `master`: the `/keystore/` ignore rule, the
> 6g Kotlin heap and the plan doc. Until PR #7 is merged, apply the same settings by hand on any
> other branch (see section 9).

---

## 2. Machine prerequisites

These are the versions in use on the original dev machine. The repo pins most of them.

| Tool | Version | Source of truth / notes |
|---|---|---|
| Git for Windows | any recent | **Required.** The app build fails if `git --version` cannot run (`app/build.gradle.kts`, `gitAvailable()`). Original machine: `core.autocrlf=true`, `pull.rebase=false`. |
| Android Studio | 2026.1.3 (build 261.26222.65) | Its bundled JBR is **JDK 25**, which is not the Gradle JDK (see next row). |
| JDK for Gradle | **JDK 21** (JetBrains Runtime `jbr-21.0.11`) | `Versions.javaVersion = VERSION_21`, and `.github/jdk-map.json` maps 3.4.x to 21. In Android Studio: *Settings > Build Tools > Gradle > Gradle JDK*. Download jbr-21 there; it installs to `%USERPROFILE%\.jdks\jbr-21.x`. Studio saves the choice as `java.home` in the git-ignored `.gradle/config.properties`. |
| Gradle | 9.0.0 (wrapper) | `gradle/wrapper/gradle-wrapper.properties`. Always use `gradlew`. |
| Android Gradle Plugin | 8.13.2 | `gradle/libs.versions.toml` |
| Kotlin | 2.2.21, KSP 2.3.4 | `gradle/libs.versions.toml` |
| Android SDK Platform | API **36** (compileSdk 36; app minSdk 31 / targetSdk 32; wear minSdk 30 / targetSdk 30) | `buildSrc/src/main/kotlin/Versions.kt` |
| Build-tools | 36.0.0 (has `apksigner`) | Installed on the original machine: 34.0.0, 35.0.0, 36.0.0 |
| Platform-tools | any recent | `adb` |
| Emulator + system image | optional | Used to test the alarm plugin with the "Random BG" source. |
| RAM | 32 GB or more recommended | `gradle.properties` gives Gradle `-Xmx8g`. The feature branch gives the Kotlin daemon `-Xmx6g`. The original machine hit native OOM crashes in the Kotlin compiler at lower settings. |
| GitHub CLI `gh` | optional | Used for PRs and for setting secrets. |

The original machine had the SDK at `D:\Android\Sdk`. Any location works, as long as
`local.properties` points to it.

> After the upstream 4.0.0 sync (section 8), these change. Upstream `master` at 4.0.0 uses
> **compileSdk 37** and **Gradle 9.8.2** and stays on JDK 21. Install Platform 37 when you take
> that sync.

---

## 3. First-time setup on a new PC

```powershell
# 1. Clone the fork and add upstream
git clone https://github.com/ADClayton/AndroidAPS.git D:\Projects\Personal\AndroidAPS
cd D:\Projects\Personal\AndroidAPS
git remote add upstream https://github.com/nightscout/AndroidAPS.git
git fetch upstream --tags

# 2. Check out the branch you are working on
git checkout feature/dash-tempbasal-sync-and-glucose-alarms   # or master
```

3. **Open the project in Android Studio.** Let it install any SDK components it asks for. Set
   *Gradle JDK* to a JDK 21 (jbr-21). Do **not** accept prompts to upgrade the Gradle wrapper or
   AGP. If you change a tracked file, the release build guard fails (section 9).
4. **`local.properties`** (git-ignored, at the repo root). Studio normally writes it. If it does
   not, create it. The only key in use on the original machine:

   | Key | Value |
   |---|---|
   | `sdk.dir` | Path to the Android SDK, escaped. For example `D\:\\Android\\Sdk` |

   There are **no signing keys** in `local.properties`. Signing is a separate, manual step
   (section 6).
5. **Restore the release keystore** (needed only for builds you install on a real phone):
   - Put the file at `<repo>\keystore\aaps-release.keystore`. `/keystore/` is git-ignored on the
     feature branch. On other branches, add that line to `.git/info/exclude` so it can never be
     committed.
   - Get the file from your backup: the user's password manager or secure file store
     **(unverified: confirm where the backup lives)**. If the GitHub secrets in section 7 are ever
     set, the `CI Keystore Export` workflow can also recreate it.
   - The store password, key alias and key password are in the user's password manager, under the
     names `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
   - Check it is the right key: a correctly signed APK has certificate DN
     `CN=AndroidAPS Personal, OU=Personal, O=Personal, L=NA, ST=NA, C=GB` and SHA-256 certificate
     digest `137e98ac54eca048c5e7223e491443144b398b5a336f4ed98194b22f0be39ae6`. These are public,
     not secret. See section 6 for the verify command.
   - **If this keystore is lost**, any APK signed with a new key cannot update the app installed on
     the phone. You would have to uninstall, which wipes AAPS data, so export settings first.
6. Run a first build: `.\gradlew.bat :app:assembleFullDebug`.

---

## 4. Build, run and test

All commands run from the repo root in PowerShell or cmd (`gradlew.bat`). In Git Bash, use
`./gradlew`.

| Task | Command |
|---|---|
| Debug APK (phone app) | `.\gradlew.bat :app:assembleFullDebug` (output: `app\build\outputs\apk\full\debug\app-full-debug.apk`) |
| Release APK, unsigned | `.\gradlew.bat :app:assembleFullRelease` (output: `app\build\outputs\apk\full\release\app-full-release-unsigned.apk`) |
| Wear APK | `.\gradlew.bat :wear:assembleFullRelease` (output under `wear\build\outputs\apk\full\release\`). Never built on the original machine **(unverified)**. |
| All unit tests | `runtests.bat` (runs `gradlew -Pcoverage -PfirebaseDisable testFullDebugUnitTest`). The two `-P` flags are not read by any build script today, so they are harmless leftovers. |
| All unit tests (IDE) | The shared run config `.run/Run all tests.run.xml` runs `testFullDebugUnitTest` with `-Xmx6g`. |
| Fork's own tests | `.\gradlew.bat :core:interfaces:testFullDebugUnitTest --tests "*GlucosePredictorTest"` and `.\gradlew.bat :plugins:main:testFullDebugUnitTest --tests "*GlucoseAlarm*"`. Module paths come from `settings.gradle`. Library modules have the same flavours (`buildSrc/.../android-module-dependencies.gradle.kts`), so `testFullDebugUnitTest` exists for each one. These two commands have not been run **(unverified)**. |
| Module dependency graph | `dependencyGraph.bat` writes `build\reports\project-dependency-graph\project-dependency-graph.png` |
| Stop daemons (after OOM) | `.\gradlew.bat --stop` |

Product flavours are `full` (the closed-loop app, `info.nightscout.androidaps`), `pumpcontrol`,
`aapsclient` and `aapsclient2`. This fork only uses `full`.

**Testing on an emulator.** In AAPS, select the "Random BG" BG source. This is how the glucose
alarm plugin was checked (see PR #7).

**`connectwsa.bat`** runs `adb connect 127.0.0.1:58526` (Windows Subsystem for Android). It comes
from upstream. WSA has been discontinued, so the script is probably not useful.

---

## 5. Installing to devices

- **Phone, debug build:** use Run in Android Studio, or
  `adb install -r app\build\outputs\apk\full\debug\app-full-debug.apk`.
- **Phone, real use:** install the **signed release APK** (section 6) with `adb install -r <apk>`,
  or copy it to the phone and open it.
- A debug-signed or newly-keyed APK cannot update an install signed with the personal keystore,
  and the reverse is also true. Android rejects the update because the signatures differ, so the
  only fix is to uninstall, which loses data. Always update the phone with APKs signed by
  `aaps-release.keystore`.
- The package ID (`info.nightscout.androidaps`) is the same as official AAPS. The phone can hold
  only one of the two at a time.
- **Closed loop needs a non-`-dev` version.** `ConfigImpl.isDev()` is true for any version that
  contains `-`. On a dev build, closed loop and other features are limited unless engineering mode
  is on (`isEngineeringModeOrRelease()`). Engineering mode is a file named `engineering_mode` in
  the AAPS extra directory on the phone. This is why `b6c1d451b3` set the version back to plain
  `3.4.2.6`.
- **Wear OS watch:** build `:wear:assembleFullRelease`, sign it with the **same** keystore, and
  install it through `adb` connected to the watch. Whether a watch is in use is **(unverified)**:
  no wear APK was ever built on the original machine.

---

## 6. Release process (local signed APK)

This is how the APK running on the phone was produced. The steps are inferred from the build
outputs and APK signature on the original machine; nothing scripts it.

1. **Set the version.** In `buildSrc/src/main/kotlin/Versions.kt`, set `appVersion` without a
   `-dev` suffix, for example `3.4.2.6`. Bump `versionCode` if Android has to treat the build as
   an upgrade. So far the fork has kept upstream's version numbers (`3.4.2.6` / `1500`).
   Fork-specific version naming is **(unverified / not established)**.
2. **Commit everything.** With a non-dev version, `isMaster()` is true, and the app build throws
   *"There are uncommitted changes..."* if `git status -s` shows any modified or staged tracked
   file. Untracked files and `.idea/codeStyles` changes are ignored.
3. Build: `.\gradlew.bat :app:assembleFullRelease`. The release build type has no
   `signingConfig`, so this produces `app-full-release-unsigned.apk`.
4. **Sign with `apksigner`** from build-tools 36.0.0. It needs a JDK on `PATH`/`JAVA_HOME`, for
   example Studio's `jbr`:

   ```powershell
   $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
   & "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" sign `
       --ks keystore\aaps-release.keystore `
       --out app\build\outputs\apk\full\release\AndroidAPS-<version>-release.apk `
       app\build\outputs\apk\full\release\app-full-release-unsigned.apk
   # apksigner prompts for the keystore and key passwords (from the password manager).
   # If the keystore has more than one alias, add --ks-key-alias <KEY_ALIAS value>.
   ```

   Change the SDK path if yours differs. The original machine used `D:\Android\Sdk`. The phone APK
   is signed with v3 only and has a `.idsig` (v4) file next to it, which is `apksigner`'s default
   output for minSdk 31. The exact command line used before is **(unverified)**.

   As an alternative, Gradle can sign directly using the same properties CI uses:
   `-Pandroid.injected.signing.store.file=... -Pandroid.injected.signing.store.password=...
   -Pandroid.injected.signing.key.alias=... -Pandroid.injected.signing.key.password=...`
   (see `aaps-ci.yml`). Do not leave passwords in your shell history.
5. **Verify:**
   `apksigner verify --print-certs AndroidAPS-<version>-release.apk` and check that the DN and
   SHA-256 digest match section 3.
6. Install it (section 5). There are no GitHub releases or tags for fork builds at present.

---

## 7. CI (GitHub Actions) and secrets

**None of the workflows in `.github/workflows/` are fork-specific.** They all come from upstream
`master`, and the fork has no workflow changes of its own. `gh secret list` on the fork returns
**no secrets**, so every secret-dependent workflow currently fails or would fail.

| Workflow | Trigger | What it does | Secrets |
|---|---|---|---|
| `claude.yml` (Claude Code) | `@claude` in an issue, PR comment or review | Runs `anthropics/claude-code-action` | `CLAUDE_CODE_OAUTH_TOKEN` |
| `claude-code-review.yml` | `pull_request_target` opened/synchronize | Posts an automated Claude review on the PR. It **has failed on every PR #7 push** because the token is missing. | `CLAUDE_CODE_OAUTH_TOKEN` |
| `aaps-ci.yml` (AAPS CI) | manual | Builds an **upstream tag** (not fork code), signs it, and uploads app and wear APKs to Google Drive `AAPS/<version>/` | keystore set + `GDRIVE_OAUTH2` |
| `branch-ci.yml` (Branch CI) | manual | Builds the **selected fork branch** (version from `Versions.kt`), signs it, and uploads app and wear APKs to Google Drive. This is the one to use for CI-built fork releases. | keystore set + `GDRIVE_OAUTH2` |
| `pr-ci.yml` | manual | Builds a given PR number from a given repo and uploads it | keystore set + `GDRIVE_OAUTH2` |
| `cherry-pick-ci.yml` | manual | Cherry-picks upstream commits onto the current branch, then builds and uploads | keystore set + `GDRIVE_OAUTH2` |
| `keystore-export.yml` | manual | Puts the keystore and its passwords in a password-protected zip in Google Drive `AAPS/KeyStore/` | keystore set + `GDRIVE_OAUTH2` + `ZIP_PASSWORD` |
| `cleanup-workflow-runs.yml` | called by others | Deletes old workflow runs | none |

The keystore set is either one secret, `KEYSTORE_SET`, or four separate ones.
`KEYSTORE_SET` is `base64( KEYSTORE_BASE64 | KEYSTORE_PASSWORD | KEY_ALIAS | KEY_PASSWORD )`: the
four values joined with `|` and then base64-encoded. The four separate secrets are
`KEYSTORE_BASE64` (the base64 of `aaps-release.keystore`), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and
`KEY_PASSWORD`.

`GDRIVE_OAUTH2` is `base64( GDRIVE_CLIENT_ID | GDRIVE_REFRESH_TOKEN )`. Its values come from a
Google OAuth client the user would create. None exists yet **(unverified)**.

To enable a workflow, set the secrets from the password manager. Never echo them:
`gh secret set KEYSTORE_PASSWORD -R ADClayton/AndroidAPS` reads the value from stdin.

Other upstream CI that does not apply to the fork: `.circleci/` and `.travis.yml` (no evidence they
run for the fork, **unverified**), and `dependabot.yml` (targets the `dev` branch, which the fork
does not have).

---

## 8. Syncing with upstream

The fork follows upstream **`master`**, which is upstream's release branch (it is tagged for each
release, for example `3.4.2.6`). Upstream does day-to-day development on `dev`. Earlier syncs
**merged** (rather than rebased) upstream into the fork's master; see `9fef8cdc53` "Merge
remote-tracking branch 'upstream/master'".

```powershell
git fetch upstream --tags
git checkout master
git merge upstream/master          # resolve conflicts; keep fork-only changes
.\gradlew.bat :app:assembleFullDebug  # plus runtests.bat
git push origin master
# then update each feature branch:
git checkout feature/<name>
git merge master
```

**Pending large sync.** As of 2026-11-13, upstream `master` is **4.0.0** (merged 2026-10-31,
about 3,700 commits ahead of the fork). It moves to compileSdk 37 and Gradle 9.8.2. Expect
conflicts in `OmnipodDashPumpPlugin.kt`, `plugins/main` DI modules and `gradle.properties`. After
merging, check whether the feature branch's `gradle.properties` changes are still needed.

---

## 9. Branch and commit conventions (from the git history)

- `master` = upstream release + merged fork PRs. Work goes on `feature/<short-name>` branches with
  a PR into `master`. Codex-created branches use `codex/<name>`.
- Commit messages use Conventional Commits with a scope, for example
  `feat(glucose-alarm): ...`, `fix(omnipod-dash): ...`, `chore: ...`, `build: ...` and `docs: ...`.
  AI-assisted commits end with a `Co-Authored-By: Claude ... <noreply@anthropic.com>` trailer.
- **Codex review step:** each sizeable change is reviewed by OpenAI Codex before merge, and the
  findings are fixed in follow-up commits titled `fix(<scope>): address Codex review of <thing>`.
  Design plans are kept in `docs/plan-*.md` and also go through Codex review. That review gets a
  section in the plan.
- Toggling the `-dev` version suffix in `Versions.kt` is a deliberate, separately committed step:
  - `-dev` turns off the clean-tree guard, so you can build with uncommitted edits.
  - Non-dev allows closed loop on the phone.
- PR descriptions include a Testing section: unit tests, a full `:app` build, and emulator checks.

---

## 10. Known gotchas

1. **"There are uncommitted changes. Clone sources again..."** You are building a non-`-dev`
   version with a modified tracked file. Commit or stash the change, or temporarily use `-dev`.
2. **"GIT system is not available"**: `git` is not on the `PATH` that Studio/Gradle sees.
3. **Native OOM / `hs_err_pid*.log` / `replay_pid*.log`** in the repo root during the Kotlin
   compile. Raise `kotlin.daemon.jvm.options` to `-Xmx6g` (as the feature branch does), close
   other apps, run `gradlew --stop`, and rebuild. These log files are git-ignored (`/*.log`), but
   you can delete them.
4. **JDK mismatch.** Studio's own JBR is JDK 25, and the build targets JDK 21. Set the Gradle JDK
   to 21, or you will see Kotlin "fallback" warnings or failures.
5. **Do not let Studio upgrade Gradle or AGP.** The upgrade dirties tracked files (gotcha 1) and
   moves the fork away from upstream. The fork did accept the `org.gradle.tooling.parallel=true`
   line that Studio added (`2c60b5baf1`).
6. **The signing key can update only APKs it signed** (section 5). Keep `aaps-release.keystore`
   and its passwords backed up in two places.
7. **`.vs/` is committed on `master` by mistake.** It is harmless but noisy. Remove it in its own
   commit (`git rm -r --cached .vs` and add `.vs/` to `.gitignore`).
8. **`aaps-ci.yml` does not build fork code.** It checks out an upstream tag. Use `branch-ci.yml`
   instead.
9. Windows line endings: the original machine has `core.autocrlf=true`, and `gradlew` keeps its
   executable bit only in git.
