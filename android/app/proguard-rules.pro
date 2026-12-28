# DexoLink release rules

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

-keep class com.macdroid.networking.** { *; }
-keep class com.macdroid.storage.TrustedDevice { *; }
-keep class com.macdroid.core.PendingClipboardItem { *; }
-keep class com.macdroid.core.TransferItem { *; }

-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**

-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**

-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.**

-keep class org.json.** { *; }
