import org.junit.BeforeClass;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;

/** Check production bindings after Kotlin compilation, before dexing or packaging. */
public class ClientBoundaryTest {
    private static final String APP = "me/yummydroid/app/";
    // Platform calls from the shared UI must be explicit, reviewed bindings on both hosts.
    private static final Set<String> UI_ADAPTERS = Set.of(
        "deviceLanguageCodes", "rememberClientInput", "PosterImage",
        "CollectionPageHost", "profileImageBitmap", "rememberProfileImagePicker", "withoutFontPadding",
        "EpisodeControlEffect", "ArtworkWindow", "SectionPageFrame",
        "DialogBackdrop", "bindDialogInput", "SocialDraftLifecycle", "softwareTabRecording", "uiText",
        "navigationFocusBoundary", "navigationFocusTarget", "navigationKeyPolicy", "navigationScrollRegion",
        "navigationVerticalScroll", "platformWindowHints"
    );
    // Every entry needs a caller outside shared/ui in each host.
    private static final Set<String> REQUIRED = Set.of(
        "ClientConnectionMonitor.start",
        "ClientConnectionMonitor.retryConnection",
        "ClientScreensKt.siteRecovery",
        "ClientUpdateChecks.checkOnStartup",
        "ClientUpdateChecks.checkManually",
        "data/ProfileImagePlan.<init>",
        "DownloadPlanMember.request",
        "DownloadExecutionStatus.taskUpdate",
        "ui/ClientDownloadSelectionStateKt.DownloadPlanDialog",
        "DownloadSelectionPlanKt.resolveExecution",
        "data/DownloadResolutionKt.resolveSampledDownloadQualities",
        "data/DownloadResolutionKt.resolveDownloadPlaybacks",
        "data/DownloadResolutionKt.transferDownloadPlaybacks",
        "data/DownloadSourceCooldownsKt.withDownloadSource",
        "DownloadRetrySources.forAttempt",
        "DownloadExecutionLimits.execute",
        "ClientDownloadTransitionsKt.applyUpdate",
        "ClientDownloadTransitionsKt.shouldPause",
        "ClientDownloadQueueKt.reservedDownloadIds",
        "ClientProgressDelivery.record",
        "ClientProgressDelivery.awaitRecorded",
        "ClientHistoryWriteKt.sendPendingPosition",
        "ClientTitleAccessKt.titleAccess",
        "ClientVerificationKt.loginVerification",
        "data/ClientCatalogRequestsKt.signInWithPassword",
        "PlaybackRecovery.afterFailure",
        "ClientDownloadQueueKt.admitDownload",
        "data/DownloadSourcePolicyKt.supportsDownload",
        "data/ClientDirectTransfer.download",
        "data/OfflinePlaybackFilesKt.withOfflineDownloads",
        "data/CollectionAccess.<init>",
        "data/PlaybackHistoryKt.normalizedHistoryByTitle",
        "data/PlaybackHistoryKt.withPendingHistory",
        "data/PlaybackSourceResolver.resolveBestPlayback",
        "data/PlaybackSourceResolver.resolvePlaybackMetadata",
        "data/ClientHlsSubtitlesKt.loadRemoteSubtitle",
        "ui/PlayerSubtitlesKt.resolveSubtitleTrack",
        "player/PlaybackWatchdog.observe",
        "player/VideoEngineKt.mergePlaybackRequestHeaders"
    );
    private static final Set<String> sources = new TreeSet<>();
    private static final Set<String> modules = new HashSet<>();
    private static Snapshot android;
    private static Snapshot desktop;

    private record Snapshot(Set<String> files, Set<String> calls, Set<String> bindings) {}

    @BeforeClass
    public static void inspect() throws IOException {
        Path ui = Path.of(System.getProperty("ui"));
        try (var files = Files.walk(ui)) {
            files.filter(path -> path.toString().endsWith(".kt"))
                .map(path -> ui.relativize(path).toString().replace('\\', '/'))
                .forEach(sources::add);
        }
        assertFalse("No shared UI sources", sources.isEmpty());
        for (String module : List.of("client-core", "client-data", "client-player")) {
            visitClasses(module, (archive, entry) -> {
                String name = entry.getName();
                modules.add(name.substring(0, name.length() - ".class".length()));
            });
        }
        android = scan("app", "data");
        desktop = scan("desktop");
    }

    @FunctionalInterface
    private interface ClassFileVisitor {
        void visit(ZipFile archive, ZipEntry entry) throws IOException;
    }

    private static void visitClasses(String module, ClassFileVisitor visitor) throws IOException {
        try (ZipFile archive = new ZipFile(System.getProperty(module))) {
            var entries = archive.entries();
            int found = 0;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith(APP) && name.endsWith(".class")) {
                    visitor.visit(archive, entry);
                    found++;
                }
            }
            assertTrue("No production classes in " + module, found > 0);
        }
    }

    private static String withoutDefaultSuffix(String name) {
        return name.endsWith("$default") ? name.substring(0, name.length() - "$default".length()) : name;
    }

    private static Snapshot scan(String... hosts) throws IOException {
        Snapshot result = new Snapshot(new TreeSet<>(), new TreeSet<>(), new TreeSet<>());
        Set<String> hostClasses = new HashSet<>();
        var uiTargets = new HashMap<String, Set<String>>();
        for (String host : hosts) {
            visitClasses(host, (archive, entry) -> {
                ClassReader reader;
                try (var input = archive.getInputStream(entry)) {
                    reader = new ClassReader(input);
                }
                String caller = reader.getClassName();
                assertFalse("Host shadows a shared class: " + caller, modules.contains(caller));
                reader.accept(new ClassVisitor(Opcodes.ASM9) {
                    private String source;

                    @Override public void visitSource(String name, String debug) {
                        source = caller.substring(0, caller.lastIndexOf('/') + 1) + name;
                        if (sources.contains(source)) result.files.add(source);
                        else if (!caller.contains("$$inlined$")) hostClasses.add(caller);
                    }

                    @Override public MethodVisitor visitMethod(int flags, String name, String desc,
                                                              String signature, String[] exceptions) {
                        boolean ui = source != null && sources.contains(source);
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override public void visitMethodInsn(int opcode, String owner, String method,
                                                                  String descriptor, boolean isInterface) {
                                if (!owner.startsWith(APP)) return;
                                // Generated continuations and resource classes can lack a SourceFile.
                                // They cannot prove an explicit host binding or silently call shared code.
                                if (source == null) {
                                    assertFalse("Unattributed shared call: " + caller + " -> " + owner + "." + method,
                                        modules.contains(owner));
                                    return;
                                }
                                String target = owner.substring(APP.length()) + "." + method;
                                if (ui && modules.contains(owner)) {
                                    result.calls.add(source + " -> " + target + descriptor);
                                } else if (ui) {
                                    // Kotlin mangles value-class arguments differently across Compose ABIs.
                                    String adapter = withoutDefaultSuffix(method);
                                    int dash = adapter.indexOf('-');
                                    uiTargets.computeIfAbsent(owner, key -> new TreeSet<>())
                                        .add(dash < 0 ? adapter : adapter.substring(0, dash));
                                } else {
                                    String binding = withoutDefaultSuffix(target);
                                    if (REQUIRED.contains(binding)) result.bindings.add(binding);
                                }
                            }
                        };
                    }
                }, ClassReader.SKIP_FRAMES);
            });
        }
        var adapters = new TreeSet<String>();
        uiTargets.forEach((owner, entries) -> {
            if (hostClasses.contains(owner)) adapters.addAll(entries);
        });
        verifyAdapters(hosts[0], adapters);
        for (String binding : result.bindings) {
            String owner = APP + binding.substring(0, binding.indexOf('.'));
            assertFalse("Expected a shared target, found a host class: " + binding, hostClasses.contains(owner));
        }
        return result;
    }

    private static void verifyAdapters(String host, Set<String> adapters) {
        requireAll(host + " UI adapters", UI_ADAPTERS, adapters);
        requireAll("Approved UI adapters", adapters, UI_ADAPTERS);
    }

    private static void requireAll(String label, Set<String> expected, Set<String> actual) {
        if (actual.containsAll(expected)) return;
        String missing = expected.stream().filter(item -> !actual.contains(item)).sorted()
            .limit(12).collect(Collectors.joining("\n"));
        fail(label + " missing:\n" + missing);
    }

    private static void verify(Snapshot a, Snapshot w) {
        requireAll("Android UI", sources, a.files);
        requireAll("Desktop UI", sources, w.files);
        assertFalse("No shared module calls", a.calls.isEmpty());
        requireAll("Android UI calls", w.calls, a.calls);
        requireAll("Desktop UI calls", a.calls, w.calls);
        requireAll("Android bindings", REQUIRED, a.bindings);
        requireAll("Desktop bindings", REQUIRED, w.bindings);
    }

    @Test public void bothHostsCompileTheCommonUiAndCallTheCommonModules() {
        verify(android, desktop);
        System.out.printf("Matched %d shared UI files, %d UI-to-module calls, %d host bindings and %d UI adapters.%n",
            sources.size(), android.calls.size(), REQUIRED.size(), UI_ADAPTERS.size());
    }

    private static Set<String> withoutOne(Set<String> entries) {
        Set<String> reduced = new TreeSet<>(entries);
        reduced.remove(reduced.iterator().next());
        return reduced;
    }

    @Test public void rejectsMissingUiFile() {
        Snapshot incomplete = new Snapshot(withoutOne(android.files), android.calls, android.bindings);
        assertThrows(AssertionError.class, () -> verify(incomplete, desktop));
    }

    @Test public void rejectsDifferentModuleCalls() {
        Snapshot incomplete = new Snapshot(desktop.files, withoutOne(desktop.calls), desktop.bindings);
        assertThrows(AssertionError.class, () -> verify(android, incomplete));
    }

    @Test public void rejectsUnwiredHost() {
        Snapshot incomplete = new Snapshot(android.files, android.calls, withoutOne(android.bindings));
        assertThrows(AssertionError.class, () -> verify(incomplete, desktop));
    }

    @Test public void rejectsMissingOrUnreviewedAdapters() {
        assertThrows(AssertionError.class, () -> verifyAdapters("Android", withoutOne(UI_ADAPTERS)));
        var extra = new TreeSet<>(UI_ADAPTERS);
        extra.add("resolveEpisode");
        assertThrows(AssertionError.class, () -> verifyAdapters("Desktop", extra));
    }
}
