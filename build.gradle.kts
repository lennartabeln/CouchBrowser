buildscript {
    repositories {
        google()
        mavenCentral()
    }
    configurations.classpath {
        resolutionStrategy {
            // AGP 9.5.3 references Bouncy Castle 1.80.2; keep the patched
            // 1.86 versions used by newer AGP releases.
            force(
                "org.bouncycastle:bcprov-jdk18on:1.86",
                "org.bouncycastle:bcpkix-jdk18on:1.86",
                "org.bouncycastle:bcutil-jdk18on:1.86"
            )
        }
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
