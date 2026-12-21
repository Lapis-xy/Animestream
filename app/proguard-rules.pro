# JSON models and disk-cache payloads (episode cache, watch store, sync snapshot).
# Field names are written as JSON keys, so keeping the package intact also guarantees
# that a cache written by an older version still decodes after an app update.
-keep class com.animestream.tv.data.** { *; }

# Room / cache rules (harmless while the cache is JSON; keeps the model classes if the
# disk cache is ever migrated to Room without touching this file).
-dontwarn androidx.room.**
-keep class * extends androidx.room.RoomDatabase { *; }

# Media3 / ExoPlayer + HLS + OkHttp data source.
-dontwarn androidx.media3.**
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.datasource.okhttp.** { *; }

# OkHttp / Okio / Conscrypt (TLS provider installed only on API 22-23).
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-keep class org.conscrypt.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
