plugins {
    id("org.jetbrains.kotlinx.kover")
}

kover {
    reports {
        filters {
            excludes {
                packages(
                    "cn.ellerotta.ktproto.api",
                    "cn.ellerotta.ktproto.api.*",
                    "cn.ellerotta.ktproto.mtproto.types",
                    "cn.ellerotta.ktproto.mtproto.functions",
                    "cn.ellerotta.ktproto.secret",
                    "cn.ellerotta.ktproto.secret.*",
                    "cn.ellerotta.ktproto.testing",
                )
            }
        }
        verify {
            rule {
                minBound(80)
                minBound(72, kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH)
            }
        }
    }
}
