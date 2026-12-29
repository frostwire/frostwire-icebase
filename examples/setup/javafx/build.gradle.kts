plugins { application }

// BEGIN repository
repositories {
    mavenCentral()
    maven {
        url = uri("https://dl.frostwire.com/maven")
        content { includeGroup("com.frostwire") }
    }
}
// END repository

val os = System.getProperty("os.name")
val platform = when {
    os.startsWith("Mac") -> "mac"
    os.startsWith("Windows") -> "win"
    else -> "linux"
}
val fx = platform + if (System.getProperty("os.arch") == "aarch64") "-aarch64" else ""

dependencies {
    // BEGIN dependency
    implementation("com.frostwire:icebase-client:1.2.0")
    // END dependency
    implementation("org.openjfx:javafx-base:17.0.12:$fx")
    implementation("org.openjfx:javafx-graphics:17.0.12:$fx")
}

application { mainClass.set("demo.Main") }
