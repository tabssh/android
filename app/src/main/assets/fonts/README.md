# TabSSH Nerd Fonts

`make build` downloads the Regular variants of the nine fonts listed in
`IDEA.md` to `$PROJECT_TMP_DIR/android/build/generated/assets/fonts/`.
Gradle packages that generated asset directory into the APK without writing
font binaries into the checkout. If a font is unavailable, TabSSH falls back
to the system monospace font.

The fonts are Nerd Fonts v3.5.1. Each keeps its own license; notices are in
`LICENSE.md`, section 3, with the per-font record in `IDEA.md`.
