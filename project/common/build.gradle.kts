import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

taboolib { subproject = true }

dependencies {
    // 单元测试离线解析 yml: TabooLib 的 Configuration 实现类 (ConfigSection/ConfigFile)
    // 依赖重定位后的 nightconfig (com.electronwill.nightconfig_3_6_7, 仅服务器运行时
    // 由 TabooLib 下载), 离线拿不到; 因此测试用 SnakeYAML + 自带的
    // MemoryConfigurationSection 走 ConfigurationSection 接口做解析断言。
    testImplementation("org.yaml:snakeyaml:2.2")
}
