rootProject.name = "eirp"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

include("services:order-service", "services:event-processor", "services:operations-service")
