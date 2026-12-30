# Keep Sanju model classes and AndroidX/OkHttp internals safe under R8 minification
-keep class com.sanju.manga.model.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
