// BEGIN repository
repositories {
    mavenCentral()
    maven {
        url = uri("https://dl.frostwire.com/maven")
        content { includeGroup("com.frostwire") }
    }
}
// END repository

dependencies {
    // BEGIN dependency
    implementation("com.frostwire:icebase-android:1.3.0")
    // END dependency
}
