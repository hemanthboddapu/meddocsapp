# MedDocs R8 rules

# Keep line numbers so Play Console crash reports are readable (mapping.txt is uploaded with the bundle).
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Models serialised with Gson: the recycle bin, backup files and the cloud manifest.
# Field names MUST stay stable across releases, or older data becomes unreadable.
-keep class com.example.meddocsapp.Patient { <fields>; <init>(...); }
-keep class com.example.meddocsapp.PatientFile { <fields>; <init>(...); }
-keep class com.example.meddocsapp.RecycleBinItem { <fields>; <init>(...); }
-keep class com.example.meddocsapp.PatientBinPayload { <fields>; <init>(...); }
-keep class com.example.meddocsapp.BackupManager$BackupMetadata { <fields>; <init>(...); }
-keep class com.example.meddocsapp.storage.SyncManifest { <fields>; <init>(...); }
-keep class com.example.meddocsapp.storage.drive.DriveModels$** { <fields>; <init>(...); }

# OkHttp optional platform integrations
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
