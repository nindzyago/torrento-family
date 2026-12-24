# stack traces stay readable, the code is open anyway
-dontobfuscate
# made and called by the Rust core by name
-keep class io.github.nindzyago.torrentofamily.core.** { *; }
# made and called by Media3 and by its native part by name
-keep class androidx.media3.decoder.** { *; }
