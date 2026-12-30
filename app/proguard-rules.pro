# Evorez Vault — R8/ProGuard rules.
#
# The app has no reflection-based dependency frameworks, so the defaults are
# almost enough.  These rules keep the manifest-declared components and the
# :core model classes (which are serialised by name) intact.

-keep class in.evorez.vault.app.** { *; }
-keep class in.evorez.vault.core.** { *; }

# Keep enum names used as JSON wire values.
-keepclassmembers enum in.evorez.vault.core.** { *; }

# Strip debug logging from release builds.
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}
