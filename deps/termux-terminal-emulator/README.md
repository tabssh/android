# Termux terminal emulator source

The Java VT emulator and `libtermux.so` PTY JNI source are vendored from
`termux/termux-app` tag `v0.118.1`, commit
`43317b78c920a48254f8846f5e14b5f873faa271`, under the Apache 2.0 license.
They are compiled by TabSSH's single `:app` Gradle module from
`app/src/main/java/com/termux/terminal/` and `app/src/main/jni/`.

TabSSH builds the JNI source with Android NDK `27.3.13750724`. Its local
`app/src/main/jni/Android.mk` change adds 16 KB ELF maximum and common
page-size linker flags while keeping the JNI ABI and Java API at the pinned
upstream revision.
