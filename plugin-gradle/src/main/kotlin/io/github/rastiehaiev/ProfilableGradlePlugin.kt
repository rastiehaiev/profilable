package io.github.rastiehaiev

import org.gradle.api.Plugin
import org.gradle.api.Project

@Suppress("unused")
class ProfilableGradlePlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.plugins.apply(ProfilableGradleSupportPlugin::class.java)
    }
}
