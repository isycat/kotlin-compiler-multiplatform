package com.isycat.kotlin.compiler.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.attributes.Attribute;
import org.gradle.api.attributes.AttributeContainer;
import org.gradle.api.plugins.JavaApplication;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;

/**
 * Compiles a JVM program that uses Kotlin's compiler ahead of time: `nativeImage` for the system it runs on, `webImage` for
 * WebAssembly. The program is the project's own main source set, and starts where the `application` plugin says it does.
 */
public class ImagesPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        project.getPlugins().withType(JavaPlugin.class, java -> {
            SourceSet main = project.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);
            var tools = project.getGradle().getGradleUserHomeDir().toPath().resolve("kotlin-compiler-multiplatform").toFile();
            // What the program runs with, and what GraalVM needs to compile the compiler in it, at the same versions.
            var runtime = project.getConfigurations().named(main.getRuntimeClasspathConfigurationName());
            var image = project.getConfigurations().register("imageClasspath", it -> {
                it.setCanBeConsumed(false);
                it.extendsFrom(runtime.get());
                it.shouldResolveConsistentlyWith(runtime.get());
                it.getDependencies().add(project.getDependencies().create("com.isycat:kotlin-compiler-multiplatform:" + version()));
                var asked = runtime.get().getAttributes();
                for (Attribute<?> attribute : asked.keySet()) copy(project, attribute, asked, it.getAttributes());
            });
            project.getTasks().withType(ImageTask.class).configureEach(task -> {
                task.setGroup("build");
                // Its jars only: GraalVM reads what they say of themselves, and a directory of classes says nothing.
                task.getClasspath().from(project.getTasks().named(main.getJarTaskName()), image);
                task.getImageName().convention(project.getName());
                task.getTools().set(tools);
            });
            project.getTasks().register("nativeImage", NativeImage.class, task -> {
                task.setDescription("Compiles the program for this system: an executable, or a library of its C functions.");
                task.getSharedLibrary().convention(false);
                task.getLoadsPlugins().convention(false);
                task.getOutput().convention(project.getLayout().getBuildDirectory().dir("nativeImage"));
            });
            project.getTasks().register("webImage", WebImage.class, task -> {
                task.setDescription("Compiles the program to WebAssembly, for a web page.");
                task.getOutput().convention(project.getLayout().getBuildDirectory().dir("webImage"));
            });
            project.getPlugins().withId("application", application -> project.getTasks().withType(ImageTask.class).configureEach(task ->
                task.getMainClass().convention(project.getExtensions().getByType(JavaApplication.class).getMainClass())));
        });
    }

    private static <T> void copy(Project project, Attribute<T> attribute, AttributeContainer from, AttributeContainer to) {
        to.attributeProvider(attribute, project.provider(() -> from.getAttribute(attribute)));
    }

    /** This plugin's own version, which is the compiler package's too. */
    private static String version() {
        try (var text = ImagesPlugin.class.getResourceAsStream("version.txt")) {
            return new String(text.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
