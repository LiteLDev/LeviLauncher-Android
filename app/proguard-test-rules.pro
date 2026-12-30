# Only applied to the debug build type, which is minified here and is also what the
# instrumentation APK is built from. Without these the runner and JUnit are stripped
# and the test process dies before the first test runs.
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-keep class androidx.test.** { *; }
-keep class androidx.tracing.** { *; }
-keep class kotlin.** { *; }
-dontwarn org.junit.**
-dontwarn junit.**
-keep class org.levimc.launcher.util.GxCoreLoadTest { *; }
