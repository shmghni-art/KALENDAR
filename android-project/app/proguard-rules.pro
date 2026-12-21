# Preserve Room generated implementations and entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Preserve BiometricPrompt callbacks
-keep class androidx.biometric.** { *; }

# Preserve SQLCipher native JNI bindings
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**
