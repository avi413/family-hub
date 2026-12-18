# Size comes from shrinking the libraries; the app's own code is kept as is (it is small and some of it is
# reached by name: workers, receivers, the widget, Firestore field names).
-dontobfuscate
-keep class il.family.hub.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

# Credential Manager finds its Google provider by name.
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }

# Firebase and Google Play services: quiet warnings for optional classes.
-dontwarn com.google.android.gms.**
-dontwarn com.google.firebase.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
