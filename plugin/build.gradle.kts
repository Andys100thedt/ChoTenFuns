taboolib {
    description {
        name("ChoTenFuns")
        desc("ChoTen chotenfun plugin.")
        contributors {
            // 作者名称
            name("AkaCandyKAngel")
        }
        dependencies {
            name("CraftEngine").optional(false)
            name("PlaceHolderAPI").optional(true)
            // name("ProtocolLib").optional(true)
            // 可选依赖.
            // name("XXX").optional(true)
        }
    }


    relocate("top.maplex.arim","io.github.zzzyyylllty.chotenfun.library.arim")
    relocate("ink.ptms.um","io.github.zzzyyylllty.chotenfun.library.um")
     relocate("!com.google.gson", "!io.github.zzzyyylllty.chotenfun.library.google.gson")
    relocate("com.alibaba", "io.github.zzzyyylllty.chotenfun.library.alibaba")
    relocate("kotlinx.serialization", "kotlinx.serialization170")
    // relocate("de.tr7zw.changeme.nbtapi","io.github.zzzyyylllty.chotenfun.library.nbtapi")
    relocate("io.github.projectunified.uniitem","io.github.zzzyyylllty.chotenfun.library.uniitem")
    relocate("com.fasterxml.jackson","io.github.zzzyyylllty.chotenfun.library.jackson")
    relocate("cn.gtemc.itembridge","io.github.zzzyyylllty.chotenfun.library.itembridge")
    relocate("com.mojang.datafixers","io.github.zzzyyylllty.chotenfun.library.datafixers")
    relocate("io.netty.handler.codec.http", "io.github.zzzyyylllty.chotenfun.library.http")
    relocate("io.netty.handler.codec.rtsp", "io.github.zzzyyylllty.chotenfun.library.rtsp")
    relocate("io.netty.handler.codec.spdy", "io.github.zzzyyylllty.chotenfun.library.spdy")
    relocate("io.netty.handler.codec.http2", "io.github.zzzyyylllty.chotenfun.library.http2")
    relocate("org.tabooproject.fluxon","io.github.zzzyyylllty.chotenfun.library.fluxon")
    relocate("com.github.benmanes.caffeine","io.github.zzzyyylllty.chotenfun.library.caffeine")
    relocate("org.kotlincrypto","io.github.zzzyyylllty.chotenfun.library.kotlincrypto")
//    relocate("com.oracle.truffle","io.github.zzzyyylllty.chotenfun.library.truffle")
//    relocate("org.graalvm.polyglot","io.github.zzzyyylllty.chotenfun.library.polyglot")
}

tasks {

    val taboolibMainTask = named("taboolibMainTask")

    val baseJarFile = layout.buildDirectory.file("libs/${rootProject.name}-${rootProject.version}-Premium.jar")

    val freeJar by registering(Jar::class) {
        group = "build"
        description = "Generate FREE version jar by filtering premium classes"

        dependsOn(taboolibMainTask)

        archiveFileName.set("${rootProject.name}-${version}-Free.jar")

        // 从taboolibMainTask产物复制并过滤premium包
        from(zipTree(baseJarFile)) {
            exclude("io/github/zzzyyylllty/chotenfun/premium/*")
        }
    }

    named("build") {
        dependsOn(freeJar)
    }


    jar {
        archiveFileName.set("${rootProject.name}-${rootProject.version}-Premium.jar")
        rootProject.subprojects.forEach { from(it.sourceSets["main"].output) }
    }
}
