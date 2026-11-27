# ProTube (Phase 1)

YouTube-only, ad-free app. NewPipe Extractor v0.26.5 + Media3 player.

Phase 1: search, play, quality choose, download (video+audio, har quality), original audio download.

## GitHub se APK banane ke steps
1. GitHub par naya repository banao, is poore folder ko upload karo (`.github` folder samet).
2. Repository > Actions > "Build APK" > Run workflow.
3. Khatam hone par run kholo > Artifacts > `ProTube-debug-apk` download karo, zip kholo, APK install karo.

## AndroidIDE mein
Gradle wrapper (`gradlew`, `gradle/wrapper/gradle-wrapper.jar`) is zip mein nahi hai.
Kisi bhi AndroidIDE project se copy kar lo, ya GitHub Actions use karo.
