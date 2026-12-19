# Room rules
-keepclassmembers class * extends androidx.room.RoomDatabase {
    <init>();
}
-dontwarn androidx.room.paging.**

# SQLCipher (JNI-bound classes must keep their names)
-keep class net.zetetic.database.** { *; }
-dontwarn net.zetetic.database.**
