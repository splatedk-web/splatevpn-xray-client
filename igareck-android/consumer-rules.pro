# Splate loads the bridge by reflection; shell app_process loads the worker's main.
# The native engine also resolves JNI classes/methods by their original names.
-keep class com.igareck.antidpi.** { *; }
# ADB pairing loads this provider by name when available.
-keep class org.conscrypt.** { *; }
# Wireless pairing uses JNI entry points from the SPAKE2 dependency.
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
-keep class io.github.muntashirakon.adb.PRNGFixes$* { *; }
