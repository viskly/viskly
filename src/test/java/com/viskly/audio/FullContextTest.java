// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import javax.sound.sampled.AudioFormat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import com.viskly.VisklyApplication;
import com.viskly.asr.SpeechEngine;
import com.viskly.config.VisklyProperties;
import com.viskly.history.HistoryStore;
import com.viskly.hotkey.HotkeyConfiguration;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.inject.InjectionConfiguration;
import com.viskly.model.ModelStore;
import com.viskly.settings.Settings;
import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;
import com.viskly.ui.RecordingIndicator;
import com.viskly.ui.SettingsWindow;
import com.viskly.ui.TrayUi;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.util.ContextInitializer;

/**
 * The application as Spring starts it: {@code SpringApplication(VisklyApplication.class)},
 * the real {@code application.yml}, every bean, the lifecycle and the listeners to
 * "ready", and the close that quitting runs.
 *
 * <p>Nothing else builds the menu bar item, the windows, the microphone, the two
 * {@code @Configuration} classes or the properties through Spring, so a mistake in their
 * wiring (a second constructor without its marker, a bean nobody provides, a key in the
 * yml that no longer binds) used to show for the first time when the packaged application
 * died at launch. {@code WiringTest} covers a handful of beans by name; this covers
 * whatever is annotated, found by scanning, so a bean added later is covered without
 * anybody remembering to list it.
 *
 * <p>Two beans are replaced, and only those, because they are the two that reach hardware
 * a test must leave alone: the microphone gets input lines that are not Java Sound's and a
 * consent nobody asks macOS for, and the shortcut bean is one that installs no monitor.
 * The home directory is a temporary one, so nothing of the user's is read or written. No
 * display is needed: without one the menu bar item, the indicator and the settings window
 * each say so in the log and carry on, which is also what is asserted here. It lives in
 * this package for the microphone's package-private constructor.
 */
class FullContextTest {

    static {
        // Before anything touches AWT: no Dock icon, no menu bar item, no window.
        System.setProperty("java.awt.headless", "true");
    }

    @TempDir
    Path home;

    private final List<String> hotkey = new CopyOnWriteArrayList<>();
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final AtomicReference<MicrophoneCapture> microphone = new AtomicReference<>();

    @Test
    void theWholeApplicationStartsAsConfiguredAndStops() throws Exception {
        String realHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        ConfigurableApplicationContext context = null;
        try {
            AtomicBoolean ready = new AtomicBoolean();
            SpringApplication application = new SpringApplication(VisklyApplication.class);
            application.setHeadless(true);
            // The hook is for a JVM that Viskly owns; this one belongs to the tests.
            application.setRegisterShutdownHook(false);
            application.addInitializers(starting -> starting.addBeanFactoryPostProcessor(replacements()));
            application.addListeners((ApplicationListener<ApplicationReadyEvent>) event -> ready.set(true));

            context = application.run();

            assertThat(context.isRunning()).isTrue();
            assertThat(ready).as("ready was published, and no listener to it threw").isTrue();
            everyAnnotatedClassIsABean(context);
            thePropertiesAreTheOnesInTheYml(context.getBean(VisklyProperties.class));
            everythingIsKeptUnderTheTemporaryHome(context);
            theHardwareWasLeftAlone(context);
            assertThat(context.getBean(TrayUi.class).isRunning()).isTrue();
            assertThat(context.getBean(RecordingIndicator.class).isRunning()).isTrue();
            assertThat(context.getBean(SpeechEngine.class).isReady())
                    .as("no model in the temporary home: it has to come up anyway").isFalse();

            TrayUi tray = context.getBean(TrayUi.class);
            RecordingIndicator indicator = context.getBean(RecordingIndicator.class);
            // What quitting runs, on a thread of its own as there; it must come back.
            CompletableFuture.runAsync(context::close).get(20, TimeUnit.SECONDS);

            assertThat(context.isActive()).isFalse();
            assertThat(tray.isRunning()).isFalse();
            assertThat(indicator.isRunning()).isFalse();
            assertThat(hotkey).as("the shortcut was let go of").contains("close");
            assertThat(lines).as("and so was the line").contains("close");
        } finally {
            System.setProperty("user.home", realHome);
            if (context != null) {
                context.close();
            }
            defaultLogging();
        }
    }

    // ---------- the beans ----------

    /**
     * Everything annotated as a component, a configuration or a set of properties under
     * com.viskly, and everything a {@code @Bean} method there makes.
     */
    private static void everyAnnotatedClassIsABean(ConfigurableApplicationContext context)
            throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        // Configuration and the like carry Component themselves, so this finds them too.
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(ConfigurationProperties.class));
        Object shipped = VisklyApplication.class.getProtectionDomain().getCodeSource().getLocation();

        List<Class<?>> found = new ArrayList<>();
        List<String> factoryMethods = new ArrayList<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents("com.viskly")) {
            Class<?> type = Class.forName(candidate.getBeanClassName());
            if (!shipped.equals(type.getProtectionDomain().getCodeSource().getLocation())) {
                continue; // a class of the tests, not of the application
            }
            found.add(type);
            assertThat(context.getBeanNamesForType(type))
                    .as("%s is annotated and has to be a bean", type.getName()).isNotEmpty();
            for (Method method : type.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Bean.class)) {
                    factoryMethods.add(method.getName());
                    assertThat(context.containsBean(method.getName()))
                            .as("the bean of %s.%s", type.getSimpleName(), method.getName()).isTrue();
                    assertThat(context.getBean(method.getName())).isInstanceOf(method.getReturnType());
                }
            }
        }
        // That the scan looks where the beans are: the ones this test was written for.
        assertThat(found).contains(VisklyApplication.class, VisklyProperties.class,
                MicrophoneCapture.class, SettingsWindow.class, TrayUi.class, RecordingIndicator.class,
                HotkeyConfiguration.class, InjectionConfiguration.class);
        assertThat(factoryMethods).contains("hotkeyListener", "textInjector");
        List<String> ours = Arrays.stream(context.getBeanDefinitionNames())
                .filter(name -> context.getType(name) != null
                        && context.getType(name).getName().startsWith("com.viskly"))
                .toList();
        assertThat(ours).as("and no bean of ours that the scan does not account for")
                .hasSize(found.size() + factoryMethods.size());
    }

    /** The documented defaults, bound from the file that ships and not from a test's copy. */
    private void thePropertiesAreTheOnesInTheYml(VisklyProperties props) {
        assertThat(props.modelPath())
                .isEqualTo(home.resolve(".viskly/models/ggml-large-v3-turbo-q5_0.bin"));
        assertThat(props.language()).isEqualTo("pl");
        assertThat(props.threads()).isZero();
        assertThat(props.hotkey()).isEqualTo(new VisklyProperties.Hotkey("RIGHT_COMMAND"));
        assertThat(props.audio()).isEqualTo(new VisklyProperties.Audio(16_000, 300, 300));
        assertThat(props.inject()).isEqualTo(new VisklyProperties.Inject(true, 40, 200));
        assertThat(props.ui()).isEqualTo(new VisklyProperties.Ui(40));
        assertThat(props.asr()).isEqualTo(new VisklyProperties.Asr(true, 96, false));
    }

    // ---------- where things are kept ----------

    private void everythingIsKeptUnderTheTemporaryHome(ConfigurableApplicationContext context)
            throws Exception {
        Path data = home.resolve(".viskly");
        assertThat(context.getBean(Settings.class).file()).startsWithRaw(data);
        assertThat(context.getBean(HistoryStore.class).file()).startsWithRaw(data);
        assertThat(context.getBean(Dictionary.class).file()).startsWithRaw(data);
        assertThat(context.getBean(Snippets.class).file()).startsWithRaw(data);
        assertThat(context.getBean(ModelStore.class).directory()).startsWithRaw(data);
        assertThat(Path.of(context.getEnvironment().getRequiredProperty("logging.file.name")))
                .isEqualTo(data.resolve("viskly.log"));
        // And that is where they were written: the log and the database exist by now.
        assertThat(data.resolve("viskly.log")).isNotEmptyFile();
        assertThat(data.resolve("history.db")).exists();
        try (Stream<Path> written = Files.walk(home)) {
            assertThat(written.filter(Files::isRegularFile))
                    .as("nothing beside the data directory").allMatch(file -> file.startsWith(data));
        }
    }

    // ---------- the two beans that are replaced ----------

    private void theHardwareWasLeftAlone(ConfigurableApplicationContext context) throws Exception {
        assertThat(context.getBeansOfType(HotkeyListener.class).values())
                .as("the one shortcut bean is the one that installs no monitor")
                .singleElement().isInstanceOf(NoMonitor.class);
        assertThat(hotkey).as("and the session did subscribe to it").contains("listen");
        assertThat(context.getBeansOfType(MicrophoneCapture.class).values())
                .as("the one microphone is the one built over lines that are not Java Sound's")
                .singleElement().isSameAs(microphone.get());
        await("the microphone to open its line", () -> lines.contains("open"));
    }

    private BeanFactoryPostProcessor replacements() {
        return factory -> {
            BeanDefinitionRegistry registry = (BeanDefinitionRegistry) factory;
            registry.removeBeanDefinition("microphoneCapture");
            registry.registerBeanDefinition("microphoneCapture",
                    new RootBeanDefinition(MicrophoneCapture.class, () -> {
                        Settings settings = factory.getBean(Settings.class);
                        MicrophoneCapture capture = new MicrophoneCapture(
                                factory.getBean(VisklyProperties.class), settings::microphone,
                                new NoDevices(), () -> MicrophoneConsent.UNKNOWN, Runnable::run);
                        microphone.set(capture);
                        return capture;
                    }));
            registry.removeBeanDefinition("hotkeyListener");
            RootBeanDefinition monitor = new RootBeanDefinition(HotkeyListener.class, NoMonitor::new);
            monitor.setDestroyMethodName("close");
            registry.registerBeanDefinition("hotkeyListener", monitor);
        };
    }

    /** A shortcut nobody can press. */
    private final class NoMonitor implements HotkeyListener {

        @Override
        public void listen(Callbacks callbacks) {
            hotkey.add("listen");
        }

        @Override
        public void setKey(String name) {
            hotkey.add("setKey " + name);
        }

        @Override
        public boolean isActive() {
            return true;
        }

        @Override
        public void close() {
            hotkey.add("close");
        }
    }

    /** No inputs but a default one, which delivers silence at the pace of a real line. */
    private final class NoDevices implements AudioInputs {

        @Override
        public List<String> names(AudioFormat format) {
            return List.of();
        }

        @Override
        public InputLine open(String name, AudioFormat format, int bufferBytes) {
            lines.add("open");
            return new InputLine() {
                @Override
                public void start() {
                }

                @Override
                public void stop() {
                }

                @Override
                public void flush() {
                }

                @Override
                public int read(byte[] into, int offset, int length) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return 0;
                    }
                    Arrays.fill(into, offset, offset + length, (byte) 0);
                    return length;
                }

                @Override
                public void close() {
                    lines.add("close");
                }
            };
        }
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(10);
        }
    }

    /**
     * Starting the application configures logging as application.yml says, for the whole
     * JVM, with a file in a directory that is about to be deleted. The tests after this
     * one get back what they had before it: logback's own default.
     */
    private static void defaultLogging() throws Exception {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext logging) {
            logging.reset();
            new ContextInitializer(logging).autoConfig();
        }
    }
}
