# JSch selects algorithm implementations by class name.
-keep class com.jcraft.jsch.** { <init>(...); }
-dontwarn org.bouncycastle.**
-dontwarn org.newsclub.net.unix.**
-dontwarn com.sun.jna.**
-dontwarn com.kohlschutter.junixsocket.**
-dontwarn org.apache.logging.log4j.**
# Android has no desktop Kerberos runtime. Remote enables only publickey authentication.
-dontwarn org.ietf.jgss.**
