# F-Droid specific ProGuard rules for reproducible builds

# Additional optimizations for F-Droid builds
-optimizations !code/simplification/arithmetic,!field/*,!class/merging/*
-optimizationpasses 5
-allowaccessmodification

# Ensure reproducible builds by removing debug info
-keepattributes !SourceFile,!LineNumberTable

# Keep version information
-keep class io.github.tabssh.BuildConfig { *; }

# F-Droid specific keeps
-keep class io.github.tabssh.TabSSHApplication { *; }

# Keep package names stable for reproducible builds
-keeppackagenames doNotKeepAThing

# R8 seed, usage, and mapping outputs are appended at Gradle configuration
# time under the project-scoped temp build directory (AI.md PART 3).
