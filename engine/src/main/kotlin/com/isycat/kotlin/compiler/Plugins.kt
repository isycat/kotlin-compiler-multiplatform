package com.isycat.kotlin.compiler

import androidx.compose.compiler.plugins.kotlin.ComposeCommandLineProcessor
import androidx.compose.compiler.plugins.kotlin.k2.ComposeFirExtensionRegistrar
import org.jetbrains.kotlin.allopen.AllOpenCommandLineProcessor
import org.jetbrains.kotlin.allopen.AllOpenConfigurationKeys
import org.jetbrains.kotlin.allopen.AllOpenPluginNames
import org.jetbrains.kotlin.allopen.fir.FirAllOpenExtensionRegistrar
import org.jetbrains.kotlin.assignment.plugin.AssignmentCommandLineProcessor
import org.jetbrains.kotlin.assignment.plugin.AssignmentConfigurationKeys
import org.jetbrains.kotlin.assignment.plugin.k2.FirAssignmentPluginExtensionRegistrar
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.noarg.NoArgCommandLineProcessor
import org.jetbrains.kotlin.noarg.NoArgConfigurationKeys
import org.jetbrains.kotlin.noarg.NoArgPluginNames
import org.jetbrains.kotlin.noarg.fir.FirNoArgExtensionRegistrar
import org.jetbrains.kotlin.samWithReceiver.SamWithReceiverCommandLineProcessor
import org.jetbrains.kotlin.samWithReceiver.SamWithReceiverConfigurationKeys
import org.jetbrains.kotlin.samWithReceiver.k2.FirSamWithReceiverExtensionRegistrar
import org.jetbrains.kotlinx.serialization.compiler.extensions.SerializationPluginOptions
import org.jetbrains.kotlinx.serialization.compiler.fir.FirSerializationExtensionRegistrar

/**
 * The compiler plugins built in: Kotlin's own, at the compiler's version. Each is only what it does as code is resolved and
 * checked, as no code is generated here.
 */
@OptIn(ExperimentalCompilerApi::class)
internal object Plugins {
    private class Plugin(val options: CommandLineProcessor, val registrar: (CompilerConfiguration) -> FirExtensionRegistrar)

    private val plugins = listOf(
        Plugin(ComposeCommandLineProcessor()) { ComposeFirExtensionRegistrar() },
        Plugin(SerializationPluginOptions()) { FirSerializationExtensionRegistrar() },
        Plugin(SamWithReceiverCommandLineProcessor()) { FirSamWithReceiverExtensionRegistrar(it.getList(SamWithReceiverConfigurationKeys.SAM_WITH_RECEIVER_ANNOTATION)) },
        Plugin(AssignmentCommandLineProcessor()) { FirAssignmentPluginExtensionRegistrar(it.getList(AssignmentConfigurationKeys.ASSIGNMENT_ANNOTATION)) },
        Plugin(AllOpenCommandLineProcessor()) {
            FirAllOpenExtensionRegistrar(it.getList(AllOpenConfigurationKeys.ALLOPEN_ANNOTATION) +
                it.getList(AllOpenConfigurationKeys.ALLOPEN_PRESET).flatMap { preset -> AllOpenPluginNames.SUPPORTED_PRESETS[preset].orEmpty() })
        },
        Plugin(NoArgCommandLineProcessor()) {
            FirNoArgExtensionRegistrar(it.getList(NoArgConfigurationKeys.NOARG_ANNOTATION) +
                it.getList(NoArgConfigurationKeys.NOARG_PRESET).flatMap { preset -> NoArgPluginNames.SUPPORTED_PRESETS[preset].orEmpty() })
        },
    ).associateBy { it.options.pluginId }

    /**
     * What turns on the plugins [options] name, as `kotlinc -P` has them: `plugin:<id>:<key>=<value>`, or `plugin:<id>` for
     * one without options. An option the plugin does not have is passed over; a plugin that is not built in fails.
     */
    fun registrars(options: List<String>, configuration: CompilerConfiguration): List<FirExtensionRegistrar> =
        options.map { it.removePrefix("plugin:") }.distinct().groupBy { it.substringBefore(':') }.map { (id, given) ->
            val plugin = requireNotNull(plugins[id]) { "The compiler plugin $id is not built in" }
            for (option in given.filter { ':' in it }) {
                val (key, value) = option.substringAfter(':').split('=', limit = 2).takeIf { it.size == 2 } ?: continue
                plugin.options.processOption(plugin.options.pluginOptions.firstOrNull { it.optionName == key } ?: continue, value, configuration)
            }
            plugin.registrar(configuration)
        }
}
