# Only silence references from the JVM adapters. Keep diagnostics for the host app.
-dontwarn com.frostwire.icebase.SwingWatch
-dontwarn com.frostwire.icebase.Counters
-dontwarn com.frostwire.icebase.JvmWatch
-dontwarn com.frostwire.icebase.JavaxFilter**
-dontwarn com.frostwire.icebase.JakartaFilter**
-dontwarn com.frostwire.icebase.ServletCall**
-dontwarn com.frostwire.icebase.IcebaseAutoConfiguration**
-dontwarn com.frostwire.icebase.FluxFilter**
# The core's two META-INF/services entries are consumed only by servlet containers.
-dontwarn javax.servlet.ServletContainerInitializer
-dontwarn jakarta.servlet.ServletContainerInitializer
