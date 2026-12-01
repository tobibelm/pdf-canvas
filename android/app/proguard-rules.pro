-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn javax.**
# Huawei Pencil Engine: die Systembibliothek (com.huawei.penkit.impl) implementiert diese Schnittstellen, Namen müssen bleiben
-keep class com.huawei.stylus.penengine.** { *; }
-dontwarn com.huawei.penkit.**
-dontwarn com.huawei.stylus.penengine.**

# ML Kit (Handschrift) bringt WorkManager mit; dessen Room-Datenbank wird per Reflexion erzeugt.
# Ohne diese Regeln entfernt R8 WorkDatabase_Impl -> Absturz schon beim App-Start (0.27.9).
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.** { *; }
-keep class androidx.room.** { *; }
-dontwarn androidx.room.paging.**
# ML Kit findet seine Bausteine (ComponentRegistrar) per Reflexion – nichts davon umbenennen/entfernen
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.android.gms.common.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
