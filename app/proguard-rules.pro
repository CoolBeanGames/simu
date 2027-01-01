# Credential Manager finds its Google Play services part by name.
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }

# RetroArch's native code calls these by name.
-keep class com.retroarch.** { *; }
-keep class com.libretro.common.vfs.** { *; }
-keep class com.simu.app.Retro { native <methods>; }
-keep class com.simu.app.Checksums { native <methods>; }
-keepclassmembers class com.simu.app.RetroActivity { public *; }

# Its native code finds these by name.
-keep class com.github.luben.zstd.** { *; }
