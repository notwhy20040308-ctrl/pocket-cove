plugins { `java-library` }
java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}
dependencies { testImplementation(libs.junit) }
sourceSets.test { resources.srcDir("../../theme-kit/vectors") }
