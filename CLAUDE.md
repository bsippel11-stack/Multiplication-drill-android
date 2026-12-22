# Brett's Android side projects

One app per folder (`invoicing/` is the Sippel Plumbing invoice app, `audiobooks/` the audiobook player). Plain Kotlin views, built in code.
Work goes on the session's branch; build, copy the APK to `dist/`, commit, push, send the APK.

## Rule for every app build: built-in problem reports (where / what / why + Copy)

Every app built from this repo must ship with a problem report the user can copy and paste back to Claude.
The user is not at a computer: the report is the only way to see what went wrong on the phone.

**What it must do**
- Catch crashes (a default uncaught-exception handler), save the report, and on the next start show
  "The app closed unexpectedly last time" with a **Copy details** button.
- Every error dialog the app shows gets a **Copy details** button with the full report.
- Settings has a **Problem reports** section: the last few reports, each one tap to copy, plus Clear.
- Steps that do several things (a network call, a scan, a search) log each step with timings into the report.

**What a report contains**
- Header: app name, versionName (versionCode), date/time, phone make/model, Android version.
- **WHERE**: the screen/step in plain words, plus `code:` the first stack frame in the app's own package (Class.method (File.kt:line)).
- **WHAT**: the exception class and message, and its "caused by" chain.
- **WHY (likely)**: a plain-English guess from the error type (no internet, key refused, permission off, the
  shrinker removed code, unexpected data, app bug…).
- **STEPS**: the last ~25 screens/actions, timestamped.
- **DETAILS**: the step log of the operation, then **STACK**.
- Never put secrets in it: API keys show only their prefix and length; no passwords or tokens.

**Where it lives**
- Reference implementation: `invoicing/app/src/main/java/com/sippel/invoice/Problems.kt`
  (`Problems.install`, `step`, `report`, `why`, `show`, `save`, `all`, `takeCrash`, `copy`), tested in
  `invoicing/app/src/test/java/com/sippel/invoice/ProblemsTest.kt`. Copy it into a new app (change the package
  and `APP_PACKAGE`), call `Problems.install(this)` in every Activity's `onCreate`, `Problems.step(...)` when a
  screen opens, and `Problems.show(...)` in place of a bare error dialog.
- Build with readable stacks: in `proguard-rules.pro` keep `-dontobfuscate` and
  `-keepattributes SourceFile,LineNumberTable`, and `buildFeatures { buildConfig = true }` (for the version).

**Why**
- v2.21–2.23 of the invoice app: Claude part search failed on the phone with only "No luck". The copied report
  showed `KotlinReflectionInternalError: Unresolved class ServerToolUseBlock$Name`: R8 had stripped Kotlin
  metadata from the Anthropic SDK's classes. Tests passed on the computer, because they didn't run the shrunk code
  and the fake server never sent a web-search answer. One pasted report found it.

## Rule for every app: turning the phone never resets a screen

Every `<activity>` in every app's AndroidManifest.xml declares
`android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|keyboard|navigation|uiMode"`,
so Android keeps the activity (and a search, a form, a WebView, a running background job) instead of restarting it.
Screens are built in code with match_parent/weights, so they re-flow to landscape by themselves.
Why: turning the phone restarted the invoice app's price check and lost the Claude part search (v2.25).
Test it: a Robolectric test calls `controller.configurationChange(landscape)` and checks the activity and its views
are the same objects (`invoicing/.../RotationTest.kt`).

## Lessons for shrunk (R8) builds
- Libraries read by reflection (Jackson + Kotlin, like the Anthropic SDK) need their classes matched by a keep rule
  so `@kotlin.Metadata` survives: `-keep,allowshrinking,allowoptimization class com.anthropic.**`.
- Don't exclude `META-INF/*.kotlin_module` from packaging when kotlin-reflect is used.
- Fake servers in tests should return real-shaped answers (tool-use blocks, citations), not only plain text.
- Check a release-style APK with `dexdump -a` when reflection is involved.
