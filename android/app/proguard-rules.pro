# Rules for R8, on top of proguard-android-optimize.txt and the rules that the libraries bring themselves.
# The app's own code uses no reflection, so it needs no "keep" rules.

# Keep line numbers, so that a crash report from a release build can still be read (with mapping.txt).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Optional classes that networking and Kotlin libraries mention but never need on Android.
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
