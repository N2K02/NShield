# Development standards

## Android code quality and lint (all projects)

- Target zero actionable lint errors and warnings. Prioritize security/permissions, leaks/lifecycle, threading/coroutines, Compose performance/recomposition, deprecated APIs and accessibility; then unused code/resources, hardcoded strings/colors and formatting.
- Review Android Lint, Kotlin/Compose, Gradle, manifests and Rust Clippy wherever applicable. Fix root causes; never disable checks, hide warnings, or expand a baseline merely to make CI green. Document narrowly justified false positives.
- Keep lint, unit tests and build/package verification mandatory in CI. Enforce no new actionable warnings against a reviewed existing baseline while progressively removing legacy warnings; do not treat a green APK build alone as lint-clean. Keep emulator tests optional/manual; prefer real-device validation when authorized.
- Fix reusable issues in shared libraries first and validate consumers against approved artifacts. Add regression tests for changed logic. Reuse the single existing experimental PR per project; do not merge stable without approval.
