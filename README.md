# OpenKey Android — Large-Screen One UI IME

[![Android CI/CD](https://github.com/1quachuoi9vang/openkey-thanghoang/actions/workflows/android-ci.yml/badge.svg)](https://github.com/1quachuoi9vang/openkey-thanghoang/actions)
[![Download APK](https://img.shields.io/badge/Download-OpenKey--Android.apk-green?logo=android&logoColor=white)](https://github.com/1quachuoi9vang/openkey-thanghoang/releases/latest/download/OpenKey-Android.apk)
[![Agent Guide](https://img.shields.io/badge/Guide-AGENTS.md-blue)](AGENTS.md)

OpenKey Android is a 100% offline, privacy-first Vietnamese + English Input Method Editor (IME) engineered in **Pure Kotlin 2.x + Jetpack Compose** for **modern large-screen Android phones** (`6.7"+` FHD+/QHD+ `19.5:9`–`20:9` `120Hz` displays; reference benchmark: **Samsung Galaxy A37**) with 1:1 Stock Samsung One UI 6/7 Keyboard layout parity and zero proprietary vendor SDK dependencies.

> **macOS Pure Swift 6 Version (`OpenKeySwift`)**: Available at [`vinhthang/OpenKey`](https://github.com/vinhthang/OpenKey) ([Download `OpenKeySwift.dmg`](https://github.com/vinhthang/OpenKey/releases/download/v2.0.6/OpenKeySwift.dmg)).

---

## 📦 Direct APK Download & CI Runs

- **Download Latest Pre-built APK**: [OpenKey-Android.apk](https://github.com/1quachuoi9vang/openkey-thanghoang/releases/latest/download/OpenKey-Android.apk) (latest published release; every push to `main` builds a signed private draft)
- **GitHub Actions Pipeline Status**: [View CI/CD Workflow Runs](https://github.com/1quachuoi9vang/openkey-thanghoang/actions)
- **Agent & Engineering Guide**: See [AGENTS.md](AGENTS.md) for full architecture invariants, single-source lexicon editing workflows, and Mac-to-Linux cross-platform test commands.

---

## 🌟 Key Architecture & Invariants

- **100% Offline & Zero Network (`REQ-001`)**: Zero network permissions declared in `AndroidManifest.xml` (`android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` are strictly forbidden). Direct-Boot aware (`android:directBootAware="true"`) using device-protected storage.
- **Large-Screen Ergonomics & One UI Geometry**: Precision keycap and gap metrics matching Samsung One UI 6/7 Keyboard for 6.7"+ 19.5:9–20:9 120Hz displays using pure Jetpack Compose (`minSdk = 29`) — runs on any Android 10+ phone.
- **Zero-Underline Atomic Direct Replacement**: Keystroke mutations committed atomically via `deleteSurroundingText` and `commitText` with zero composing underline flicker, UTF-16 surrogate-pair safety, single-fire `keyCodeSender` hardware dispatch, and `CAP_CHARACTERS` / `getCursorCapsMode` auto-Shift synchronization.
- **One UI Touch Conventions**: `300ms` long-press + hold-slide-release diacritic/punctuation popups, `350ms` double-tap `CapsLock`, spacebar cursor trackpad, backspace swipe-delete, and Globe long-press IME picker.
- **Bilingual Auto-Switch & Homograph Disambiguation**: Context-ordered `V` / `E` disambiguation for Telex keystroke collisions (e.g. `sex`/`sẽ`, `max`/`mã`, `six`/`sĩ`, `own`/`ơn`, `its`/`ít`) with configurable `bilingualAutoRestore`.
- **Single-Source Shared Lexicon**: Canonical lexicon datasets in `shared-data/` synchronized to Kotlin corpus via `scripts/sync_shared_lexicon.py`.

---

## 🛠️ Build & Test Commands

### 1. Synchronize / Verify Shared Lexicon
```bash
python3 scripts/sync_shared_lexicon.py --check
```

To regenerate the Kotlin corpus from `shared-data/`:
```bash
python3 scripts/sync_shared_lexicon.py --write
```

### 2. Fast Pure-JVM Core Unit Tests (requires JDK 17)
```bash
# On Antigravity Remote Linux VM, source the helper first:
source scripts/setup_remote_vm.sh

./gradlew :openkey-core:test --no-daemon
```

### 3. Run Full Android Unit Tests & Assemble Debug APK (requires JDK 17 & Android SDK 35)
```bash
./gradlew :openkey-core:test :openkey-core:replayTest :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

The debug APK installs as `com.tuyenmai.openkey.android.debug`, beside the released app:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 📁 Repository Structure

```text
.
├── .github/workflows/android-ci.yml   # Automated CI/CD, tests, APK build & GitHub release
├── AGENTS.md                          # Comprehensive agent & contributor engineering guide
├── README.md                          # Quick start and project overview
├── app/                               # Android IME application & Jetpack Compose UI
│   ├── src/main/                      # OpenKeyImeService, InputConnectionCommitter, Compose UI
│   ├── src/test/                      # Android unit tests & architectural verification
│   └── openkey-debug.keystore         # Public keystore: debug builds, and releases until the release lineage is committed
├── openkey-core/                      # Zero-Android-dependency Pure JVM Kotlin linguistic engine
│   ├── src/main/kotlin/               # VietnameseEngine, BilingualAutoSwitchEngine, Lexicon
│   └── src/test/kotlin/               # Pure JVM unit tests and typing baselines
├── shared-data/                       # Canonical human-readable TSV/TXT linguistic datasets
├── scripts/sync_shared_lexicon.py     # Shared lexicon synchronization script
├── scripts/update_engine_baseline.sh  # Regenerates the typing baselines
├── scripts/release_signing.sh         # Release signing in CI (tested by test_release_signing.sh)
├── scripts/setup_remote_vm.sh         # One-command Antigravity Remote Linux VM bootstrap
└── build.gradle.kts / settings...     # Gradle root build definitions
```

---

## 📜 License

Licensed under GNU General Public License v3.0 (GPL-3.0).
