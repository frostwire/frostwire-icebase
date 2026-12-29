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
    implementation("org.springframework.boot:spring-boot-starter-web:3.5.6")
}

application { mainClass.set("demo.Main") }
