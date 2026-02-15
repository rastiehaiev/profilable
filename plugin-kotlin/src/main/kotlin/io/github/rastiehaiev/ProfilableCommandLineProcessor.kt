package io.github.rastiehaiev

import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey

@OptIn(ExperimentalCompilerApi::class)
class ProfilableCommandLineProcessor : CommandLineProcessor {
    override val pluginId = with(PluginConfiguration) { "$GROUP_ID:$ARTIFACT_ID_GRADLE" }

    override val pluginOptions = listOf(
        CliOption(
            optionName = "enabled",
            valueDescription = "<true|false>",
            description = "Specifies whether the profiler plugin is enabled.",
            required = false,
            allowMultipleOccurrences = false,
        ),
    )

    override fun processOption(
        option: AbstractCliOption,
        value: String,
        configuration: CompilerConfiguration,
    ) {
        when (option.optionName) {
            "enabled" -> configuration.put(CompilerConfigurationKey.create("enabled"), value.toBoolean())
            else -> error("Unexpected config option: ${option.optionName}.")
        }
    }
}
