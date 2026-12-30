# Build and install

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export ANDROID_HOME=/home/shyam/Android/Sdk
./gradlew assembleDebug
./gradlew assembleRelease
```

Release signing requires `local.properties` entries for the keystore path and credentials. Keep `debug-release.jks` and `local.properties` untracked.
