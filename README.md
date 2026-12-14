# HFTV

A personal viewing app for an Emby server: Android TV (`tv/`, Kotlin + Compose for TV) and iPhone (`ios/`, SwiftUI).

Nothing about the server or the account is in this repository. Both apps ask for the server address,
user and password at sign-in and keep only the session token on the device. Personal lists live in the
user's own Emby display preferences.

- TV: `cd tv && ./gradlew assembleRelease`
- iPhone: built by GitHub Actions (`.github/workflows/ios.yml`) as an unsigned IPA, installed with Sideloadly.
