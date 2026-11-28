# GlassKeys

Native, English-layout Android keyboard. Minimum Android 7.0 (API 24).
Original vector icons; emoji come from the device's own emoji font (only glyphs your Android version can draw are shown). No network permission.

## Get the APK and source
In GitHub Actions, run **Build GlassKeys** on the default branch.
A successful run publishes `glasskeys-debug.apk`, `glasskeys-source.zip`,
and `SHA256SUMS` under Releases. Pushing a `v*` tag also publishes.
Ordinary pushes to main and pull requests build artifacts without publishing.

## Build locally
Install JDK 17, Android SDK platform 35, and build-tools 35.0.0.
The release source ZIP includes the Gradle wrapper:
`./gradlew :app:assembleDebug` (Windows: `gradlew.bat :app:assembleDebug`).
In the initial generated source, use Gradle 8.9 to bootstrap the wrapper first:
`gradle wrapper --gradle-version 8.9 --distribution-type bin`.
APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Enable
Install the APK. Open GlassKeys, tap Enable keyboard, enable GlassKeys,
then tap Choose keyboard and select GlassKeys. Android requires the user
to approve a new keyboard; the app cannot silently make itself default.

## Scope
Tap Shift twice to lock caps, hold a vowel for accents, hold Backspace
to repeat, and use the smile key for emoji. Voice input is delegated only
to an available enabled voice IME on Android 9+; GlassKeys does not record.
Typing is committed on touch-down in the order fingers land, so fast rolling taps stay in order.
There is a tiny built-in suggestion list, no learning, no swipe typing, and no cloud sync.
The blur option (Android 12+) is experimental and off by default.
