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

dependencies {
    // BEGIN dependency
    implementation("com.frostwire:icebase-client:1.2.0")
    // END dependency
}

application { mainClass.set("demo.Main") }
