package dev.skillmanager.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.agent.AgentHomes;
import dev.skillmanager.commands.HomeCommand;
import dev.skillmanager.model.UnitKind;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-4 (#467, #460): one enablement of a plugin in force for a checkout, no
 * enablement of a plugin its marketplace stopped listing, and a read-only
 * account of what a session in a directory would load.
 *
 * <p>Every file here is under a temp directory: the harness redirects the two
 * agent config directories, and each case that reads the user scope redirects
 * {@code HOME} as well.
 */
public final class PluginEnablementsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A driver that records what it was asked to prune and edits nothing. */
    private static class RecordingDriver implements HarnessPluginCli.Driver {
        final String agent;
        final boolean available;
        final List<String> pruned = new ArrayList<>();

        RecordingDriver(String agent, boolean available) {
            this.agent = agent;
            this.available = available;
        }

        @Override public String agentId() { return agent; }
        @Override public String binary() { return agent; }
        @Override public String installHint() { return "install " + agent; }
        @Override public boolean available() { return available; }
        @Override public HarnessPluginCli.Result ensureMarketplaceAdded(Path root, String name) { return ok(); }
        @Override public HarnessPluginCli.Result refreshMarketplace(Path root, String name) { return ok(); }
        @Override public HarnessPluginCli.Result reinstallPlugin(String plugin, String name) { return ok(); }
        @Override public HarnessPluginCli.Result uninstallPlugin(String plugin, String name) { return ok(); }
        @Override public HarnessPluginCli.Result pruneStale(String plugin, String name) {
            pruned.add(plugin + "@" + name);
            return ok();
        }
        private static HarnessPluginCli.Result ok() { return new HarnessPluginCli.Result(0, "", ""); }
    }

    /** One non-root home with plugin {@code alpha}, its own agent config, and a scratch user scope. */
    private record Fixture(TestHarness h, String identity, Path settings, Path codex, Path userHome,
                           Path userSettings, Path userCodex, Map<String, Path> displaced) {

        static Fixture create() throws IOException {
            Map<String, Path> displaced = AgentHomes.snapshotOverrides();
            TestHarness h = TestHarness.create();
            h.scaffoldUnitDir("alpha", UnitKind.PLUGIN);
            h.seedUnit("alpha", UnitKind.PLUGIN);
            Path userHome = Files.createTempDirectory("pe-user-");
            AgentHomes.setOverride(AgentHomes.HOME, userHome);
            PluginMarketplace mp = new PluginMarketplace(h.store());
            mp.regenerate();
            return new Fixture(h, mp.name(),
                    MarketplaceRegistrations.claudeSettings(h.claudeHome().resolve(".claude")),
                    MarketplaceRegistrations.codexConfig(h.codexHome()),
                    userHome,
                    userHome.resolve(".claude/settings.json"),
                    userHome.resolve(".codex/config.toml"),
                    displaced);
        }

        PluginEnablements.Reconciled reconcile(HarnessPluginCli.Driver... drivers) {
            return PluginEnablements.reconcile(h.store(), List.of("alpha"), List.of(drivers));
        }

        void close() {
            h.close();
            AgentHomes.restoreOverrides(displaced);
        }
    }

    /** A driver that records every registration it is asked to make. */
    private static HarnessPluginCli.Driver registering(String agent, List<String> asked) {
        return new RecordingDriver(agent, true) {
            @Override public HarnessPluginCli.Result ensureMarketplaceAdded(Path root, String name) {
                asked.add(agent + ":add");
                return new HarnessPluginCli.Result(0, "", "");
            }
            @Override public HarnessPluginCli.Result reinstallPlugin(String plugin, String name) {
                asked.add(agent + ":install " + plugin);
                return new HarnessPluginCli.Result(0, "", "");
            }
        };
    }

    private record Captured(int rc, String text) {}

    private static Captured capture(java.util.concurrent.Callable<Integer> body) throws Exception {
        java.io.PrintStream out = System.out;
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            java.io.PrintStream both = new java.io.PrintStream(buf, true, java.nio.charset.StandardCharsets.UTF_8);
            System.setOut(both);
            System.setErr(both);
            int rc = body.call();
            both.flush();
            return new Captured(rc, buf.toString(java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("PluginEnablementsTest");

        suite.test("a project home switches off the root's copy of a plugin it enables, in its own config", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), """
                        model = "gpt-5"   # the operator's own setting

                        [plugins."alpha@%s"]
                        enabled = true
                        """.formatted(f.identity()));
                write(f.userSettings(), """
                        {
                          "enabledPlugins": {
                            "alpha@skill-manager": true
                          }
                        }""");
                String userBefore = Files.readString(f.userSettings());

                PluginEnablements.Reconciled first = f.reconcile();
                assertEquals(List.of("claude:alpha@skill-manager", "codex:alpha@skill-manager"),
                        first.disabled(), "the root's copy is disabled for both agents");
                JsonNode enabled = JSON.readTree(Files.readString(f.settings())).path("enabledPlugins");
                assertTrue(enabled.path("alpha@" + f.identity()).asBoolean(), "this home's own stays enabled");
                assertTrue(enabled.has("alpha@skill-manager") && !enabled.path("alpha@skill-manager").asBoolean(),
                        "the root's is false in this home's settings: " + enabled);
                String codex = Files.readString(f.codex());
                assertTrue(codex.startsWith("model = \"gpt-5\"   # the operator's own setting\n"),
                        "the operator's line and comment survive: " + codex);
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.codexPlugins(f.codex())
                        .get("alpha@skill-manager"), "codex: the root's copy is enabled = false");
                assertEquals(Boolean.TRUE, MarketplaceRegistrations.codexPlugins(f.codex())
                        .get("alpha@" + f.identity()), "codex: this home's own stays enabled");
                assertEquals(userBefore, Files.readString(f.userSettings()),
                        "the operator's user-scope settings are not written");
                assertTrue(!Files.exists(f.userCodex()), "no user-scope codex config is created");

                PluginEnablements.Reconciled second = f.reconcile();
                assertTrue(!second.changed(), "a second reconcile changes nothing: " + second);
            } finally {
                f.close();
            }
        });

        suite.test("a disabling entry is not an enablement: home repair's judge does not call it FOREIGN", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), "[plugins.\"alpha@%s\"]\nenabled = true\n".formatted(f.identity()));
                f.reconcile();
                List<MarketplaceRegistrations.Entry> entries = MarketplaceRegistrations.read(
                        f.settings().getParent(), f.codex().getParent());
                assertTrue(entries.stream().noneMatch(e -> e.key().equals("alpha@skill-manager")),
                        "read() leaves the disabled entries out: " + entries);
                assertEquals(2, (int) MarketplaceRegistrations.readWithDisabled(
                                f.settings().getParent(), f.codex().getParent()).stream()
                        .filter(e -> e.key().equals("alpha@skill-manager")).count(),
                        "readWithDisabled() returns them");
            } finally {
                f.close();
            }
        });

        suite.test("a plugin this config does not enable keeps the root's copy", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {}\n}");
                write(f.codex(), "model = \"gpt-5\"\n");
                PluginEnablements.Reconciled r = f.reconcile();
                assertTrue(r.disabled().isEmpty(), "nothing is switched off: " + r);
                assertTrue(!Files.readString(f.settings()).contains("alpha@skill-manager"),
                        "no disabling entry written");
            } finally {
                f.close();
            }
        });

        suite.test("another home's marketplace the user scope enables the plugin from is switched off too", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true
                          }
                        }""".formatted(f.identity()));
                write(f.userSettings(), """
                        {
                          "enabledPlugins": {
                            "alpha@skill-manager-0fd46eec": true,
                            "alpha@claude-plugins-official": true,
                            "beta@skill-manager-0fd46eec": true
                          }
                        }""");
                f.reconcile();
                Map<String, Boolean> own = MarketplaceRegistrations.claudeEnabledPlugins(f.settings());
                assertEquals(Boolean.FALSE, own.get("alpha@skill-manager-0fd46eec"), "the leaked copy is off");
                assertEquals(Boolean.FALSE, own.get("alpha@skill-manager"), "the root's copy is off");
                assertTrue(!own.containsKey("alpha@claude-plugins-official"),
                        "another publisher's marketplace is not skill-manager's to switch off");
                assertTrue(!own.containsKey("beta@skill-manager-0fd46eec"),
                        "a plugin this home does not hold is left alone");
            } finally {
                f.close();
            }
        });

        suite.test("an enablement of a plugin the marketplace no longer lists is pruned, with its hook state", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "skt@%1$s": true,
                            "alpha@%1$s": true,
                            "jdtls-lsp@claude-plugins-official": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), """
                        model = "gpt-5"   # the operator's own setting

                        [plugins."skt@%1$s"]
                        enabled = true

                        [plugins."alpha@%1$s"]
                        enabled = true

                        [plugins."github@openai-curated"]
                        enabled = true

                        [hooks.state."skt@%1$s:hooks/hooks.json:session_start:0:0"]
                        trusted_hash = "sha256:aa"
                        enabled = false

                        [hooks.state."skt@%1$s:hooks/hooks.json:post_tool_use:0:0"]
                        trusted_hash = "sha256:bb"

                        [hooks.state."alpha@%1$s:hooks/hooks.json:session_start:0:0"]
                        trusted_hash = "sha256:cc"

                        [hooks.state."skt@skill-manager-919db26e:hooks/hooks.json:session_start:0:0"]
                        trusted_hash = "sha256:dd"
                        """.formatted(f.identity()));
                RecordingDriver claude = new RecordingDriver("claude", true);
                RecordingDriver codex = new RecordingDriver("codex", false);
                PluginEnablements.Reconciled r = f.reconcile(claude, codex);

                assertTrue(r.pruned().contains("claude:skt@" + f.identity()), "claude entry pruned: " + r);
                assertTrue(r.pruned().contains("codex:skt@" + f.identity()), "codex entry pruned: " + r);
                assertEquals(List.of("skt@" + f.identity()), claude.pruned, "the available CLI is asked first");
                assertTrue(codex.pruned.isEmpty(), "an unavailable CLI is not started");

                JsonNode enabled = JSON.readTree(Files.readString(f.settings())).path("enabledPlugins");
                assertTrue(!enabled.has("skt@" + f.identity()), "the stale key is gone: " + enabled);
                assertTrue(enabled.path("alpha@" + f.identity()).asBoolean()
                                && enabled.path("jdtls-lsp@claude-plugins-official").asBoolean(),
                        "the listed plugin and another publisher's survive: " + enabled);

                String toml = Files.readString(f.codex());
                assertTrue(!toml.contains("skt@" + f.identity()),
                        "the plugin table and both hook states are gone:\n" + toml);
                assertTrue(toml.startsWith("model = \"gpt-5\"   # the operator's own setting\n")
                                && toml.contains("[plugins.\"github@openai-curated\"]")
                                && toml.contains("[hooks.state.\"alpha@" + f.identity() + ":hooks/hooks.json:session_start:0:0\"]")
                                && toml.contains("[hooks.state.\"skt@skill-manager-919db26e:hooks/hooks.json:session_start:0:0\"]"),
                        "everything that is not this identity's stale plugin survives:\n" + toml);
            } finally {
                f.close();
            }
        });

        suite.test("a disabling entry is released when the plugin leaves this home; the operator's own is kept", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true,
                            "iterm@skill-manager": false
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), "[plugins.\"alpha@%s\"]\nenabled = true\n".formatted(f.identity()));
                f.reconcile();
                assertTrue(Files.isRegularFile(new PluginMarketplace(f.h().store()).root()
                        .resolve(PluginEnablements.OVERRIDES_FILENAME)), "what was written is recorded");

                // alpha leaves the home: nothing lists it and nothing enables it.
                // MRC-23 (#508, #481-1): leaving means its directory is gone; a
                // plugin still installed but unlisted is unknown, not gone.
                dev.skillmanager.shared.util.Fs.deleteRecursive(f.h().store().pluginsDir().resolve("alpha"));
                PluginEnablements.Reconciled gone = PluginEnablements.reconcile(
                        f.h().store(), List.of(), List.of());
                assertTrue(gone.released().contains("claude:alpha@skill-manager")
                        && gone.released().contains("codex:alpha@skill-manager"), "both released: " + gone);
                Map<String, Boolean> own = MarketplaceRegistrations.claudeEnabledPlugins(f.settings());
                assertTrue(!own.containsKey("alpha@skill-manager"), "the root's copy is in force again");
                assertEquals(Boolean.FALSE, own.get("iterm@skill-manager"),
                        "a false the operator wrote is not this home's to remove");
                assertTrue(!Files.readString(f.codex()).contains("alpha@skill-manager"), "codex table cut");
            } finally {
                f.close();
            }
        });

        suite.test("the root home prunes its stale enablement and writes no disabling entry", () -> {
            Map<String, Path> displaced = AgentHomes.snapshotOverrides();
            Path userHome = Files.createTempDirectory("pe-root-");
            TestHarness h = TestHarness.createIn(userHome.resolve(".skill-manager"));
            String realUserHome = System.getProperty("user.home");
            try {
                // PluginMarketplace.name() anchors the root on user.home.
                System.setProperty("user.home", userHome.toString());
                AgentHomes.setOverride(AgentHomes.HOME, userHome);
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, userHome.resolve(".claude"));
                AgentHomes.setOverride(AgentHomes.CODEX_HOME, userHome.resolve(".codex"));
                h.scaffoldUnitDir("alpha", UnitKind.PLUGIN);
                h.seedUnit("alpha", UnitKind.PLUGIN);
                assertEquals(PluginMarketplace.NAME, new PluginMarketplace(h.store()).name(), "root identity");
                Path settings = userHome.resolve(".claude/settings.json");
                write(settings, """
                        {
                          "enabledPlugins": {
                            "skt@skill-manager": true,
                            "alpha@skill-manager": true
                          }
                        }""");
                PluginEnablements.Reconciled r = PluginEnablements.reconcile(
                        h.store(), List.of("alpha"), List.of());
                assertEquals(List.of("claude:skt@skill-manager"), r.pruned(), "pruned");
                assertTrue(r.disabled().isEmpty(), "the root has nothing less specific to switch off");
                assertEquals(Map.of("alpha@skill-manager", true),
                        MarketplaceRegistrations.claudeEnabledPlugins(settings), "what is left");
            } finally {
                System.setProperty("user.home", realUserHome);
                h.close();
                AgentHomes.restoreOverrides(displaced);
            }
        });

        suite.test("a non-root home whose config IS the user scope gets no disabling entry", () -> {
            Fixture f = Fixture.create();
            try {
                // The operator pointed this home's agent config at their own ~/.claude.
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, f.userHome().resolve(".claude"));
                write(f.userSettings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true,
                            "alpha@skill-manager": true
                          }
                        }""".formatted(f.identity()));
                PluginEnablements.Reconciled r = f.reconcile();
                assertTrue(r.disabled().stream().noneMatch(k -> k.startsWith("claude:")),
                        "nothing disabled in the user scope: " + r);
                assertEquals(Boolean.TRUE, MarketplaceRegistrations.claudeEnabledPlugins(f.userSettings())
                        .get("alpha@skill-manager"), "the root's plugin stays on everywhere");
                assertTrue(r.notes().stream().anyMatch(n -> n.contains("user-scope")), "and it says why: " + r);
            } finally {
                f.close();
            }
        });

        // MRC-21 (#504), MAN-11.
        suite.test("MAN-11: refresh-plugins refuses to register a non-root home's plugins at the user scope", () -> {
            Fixture f = Fixture.create();
            try {
                // An operator shell that exports the user-scope directories.
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, f.userHome().resolve(".claude"));
                AgentHomes.setOverride(AgentHomes.CODEX_HOME, f.userHome().resolve(".codex"));
                List<String> asked = new ArrayList<>();
                HarnessPluginCli.Driver claude = registering("claude", asked);
                HarnessPluginCli.Driver codex = registering("codex", asked);
                assertEquals(List.of("claude", "codex"), PluginEnablements.misdirected(f.h().store()).stream()
                        .map(PluginEnablements.Misdirected::agent).toList(), "both agents are detected");
                HarnessPluginCli.overrideDriversForTesting(List.of(claude, codex));
                Captured out;
                try {
                    out = capture(() -> new HomeCommand.RefreshPluginsCmd(f.h().store()).call());
                } finally {
                    HarnessPluginCli.clearDriverOverrideForTesting();
                }
                assertEquals(1, out.rc(), "the command refuses: " + out.text());
                assertEquals(List.of(), asked, "no driver was asked to add a marketplace or install a plugin");
                assertContains(out.text(), "CLAUDE_CONFIG_DIR", "naming the variable");
                assertContains(out.text(), AgentHomes.homeRootFor(f.h().store().root()).resolve(".claude").toString(),
                        "and the directory that is this home's own");
                assertTrue(!Files.exists(f.userSettings()), "the user-scope settings were not created");

                // The same home with its own agent directories registers as before.
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, f.h().claudeHome().resolve(".claude"));
                AgentHomes.setOverride(AgentHomes.CODEX_HOME, f.h().codexHome());
                assertEquals(List.of(), PluginEnablements.misdirected(f.h().store()), "its own directories are fine");
                HarnessPluginCli.overrideDriversForTesting(List.of(claude, codex));
                try {
                    assertEquals(0, capture(() -> new HomeCommand.RefreshPluginsCmd(f.h().store()).call()).rc(), "exit 0");
                } finally {
                    HarnessPluginCli.clearDriverOverrideForTesting();
                }
                assertTrue(asked.contains("claude:add") && asked.contains("claude:install alpha")
                        && asked.contains("codex:add"), "and both drivers registered: " + asked);
            } finally {
                f.close();
            }
        });

        suite.test("MAN-11: the session report names a plugin enabled at user scope from several homes", () -> {
            Fixture f = Fixture.create();
            try {
                Path other = Files.createTempDirectory("pe-other-");
                for (String name : List.of("skill-manager", "skill-manager-aaaa1111", "skill-manager-bbbb2222")) {
                    write(other.resolve(name + "/.claude-plugin/marketplace.json"), """
                            {"name":"%s","owner":{"name":"skill-manager"},"plugins":[{"name":"alpha","source":"./plugins/alpha"}]}"""
                            .formatted(name));
                }
                write(f.userSettings(), """
                        {
                          "enabledPlugins": {
                            "alpha@skill-manager": true,
                            "alpha@skill-manager-aaaa1111": true,
                            "alpha@skill-manager-bbbb2222": true
                          },
                          "extraKnownMarketplaces": {
                            "skill-manager": {"source": {"source": "directory", "path": "%1$s/skill-manager"}},
                            "skill-manager-aaaa1111": {"source": {"source": "directory", "path": "%1$s/skill-manager-aaaa1111"}},
                            "skill-manager-bbbb2222": {"source": {"source": "directory", "path": "%1$s/skill-manager-bbbb2222"}}
                          }
                        }""".formatted(other));
                PluginEnablements.Session session = PluginEnablements.session(f.userHome(), f.userHome(),
                        f.userHome().resolve(".claude"), f.userHome().resolve(".codex"));
                assertEquals(1, session.severalAtUserScope().size(), "one line: " + session.severalAtUserScope()
                        + " copies=" + session.copies());
                assertContains(session.severalAtUserScope().get(0), "3 skill-manager marketplaces", "with the count");
                assertContains(session.toJson(), "\"plugins_with_several_user_scope_copies\" : 1", "and a metric");
            } finally {
                f.close();
            }
        });

        suite.test("home refresh-plugins reconciles: one copy in force, the stale one gone", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "skt@%1$s": true,
                            "alpha@%1$s": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), "[plugins.\"alpha@%s\"]\nenabled = true\n".formatted(f.identity()));
                HarnessPluginCli.overrideDriversForTesting(List.of());
                try {
                    assertEquals(0, (int) new HomeCommand.RefreshPluginsCmd(f.h().store()).call(), "exit");
                } finally {
                    HarnessPluginCli.clearDriverOverrideForTesting();
                }
                Map<String, Boolean> own = MarketplaceRegistrations.claudeEnabledPlugins(f.settings());
                assertTrue(!own.containsKey("skt@" + f.identity()), "stale pruned: " + own);
                assertEquals(Boolean.FALSE, own.get("alpha@skill-manager"), "root copy off: " + own);
            } finally {
                f.close();
            }
        });

        suite.test("session report: user and project scope merge; a project false wins; stale entries are named", () -> {
            Path tmp = Files.createTempDirectory("pe-session-");
            Path user = tmp.resolve("user");
            Path rootStore = user.resolve(".skill-manager");
            Path proj = user.resolve("work/proj");
            Path projStore = proj.resolve(".skill-manager");
            Files.createDirectories(proj.resolve(".git"));
            Files.createDirectories(rootStore.resolve("installed"));
            Files.createDirectories(projStore.resolve("installed"));
            marketplace(rootStore, "skill-manager", "tla-spec-dev");
            marketplace(projStore, "skill-manager-aaaa1111", "tla-spec-dev");
            write(user.resolve(".claude/settings.json"), """
                    {
                      "extraKnownMarketplaces": {
                        "skill-manager": {"source": {"source": "directory", "path": "%s"}}
                      },
                      "enabledPlugins": {
                        "tla-spec-dev@skill-manager": true,
                        "skt@skill-manager": true
                      }
                    }""".formatted(rootStore.resolve("plugin-marketplace")));
            write(proj.resolve(".claude/settings.json"), """
                    {
                      "extraKnownMarketplaces": {
                        "skill-manager-aaaa1111": {"source": {"source": "directory", "path": "%s"}}
                      },
                      "enabledPlugins": {
                        "tla-spec-dev@skill-manager-aaaa1111": true
                      }
                    }""".formatted(projStore.resolve("plugin-marketplace")));
            write(user.resolve(".codex/config.toml"), """
                    [marketplaces.skill-manager]
                    source_type = "local"
                    source = "%s"

                    [plugins."tla-spec-dev@skill-manager"]
                    enabled = true

                    [hooks.state."skt@skill-manager:hooks/hooks.json:session_start:0:0"]
                    trusted_hash = "sha256:aa"
                    """.formatted(rootStore.resolve("plugin-marketplace")));
            write(proj.resolve(".codex/config.toml"), """
                    [marketplaces.skill-manager-aaaa1111]
                    source_type = "local"
                    source = "%s"

                    [plugins."tla-spec-dev@skill-manager-aaaa1111"]
                    enabled = true
                    """.formatted(projStore.resolve("plugin-marketplace")));

            PluginEnablements.Session before = PluginEnablements.session(
                    proj, user, user.resolve(".claude"), user.resolve(".codex"));
            assertEquals("project", before.tier(), "tier");
            assertEquals(projStore.toAbsolutePath().normalize(), before.owningHome(), "owning home");
            assertEquals(2L, before.sktHooks("claude", "SessionStart"), "claude loads both copies");
            assertEquals(2L, before.sktHooks("codex", "SessionStart"), "codex loads both copies");
            assertEquals(2L, before.sktHooks("claude", "PostToolUse"), "PostToolUse too");
            assertEquals(1, before.staleEnablements().size(), "skt@skill-manager is stale: "
                    + before.staleEnablements());
            assertEquals("skt@skill-manager", before.staleEnablements().get(0).key(), "its key");
            assertEquals(1, before.staleHookStates().size(), "and so is its codex hook state");

            // The project switches the root's copy off, the way reconcile does.
            MarketplaceRegistrations.setClaudeEnabled(proj.resolve(".claude/settings.json"),
                    "tla-spec-dev@skill-manager", false);
            MarketplaceRegistrations.setCodexEnabled(proj.resolve(".codex/config.toml"),
                    "tla-spec-dev@skill-manager", false);
            PluginEnablements.Session after = PluginEnablements.session(
                    proj, user, user.resolve(".claude"), user.resolve(".codex"));
            assertEquals(1L, after.sktHooks("claude", "SessionStart"), "claude: one");
            assertEquals(1L, after.sktHooks("codex", "SessionStart"), "codex: one");
            assertTrue(after.hooks().stream().filter(PluginEnablements.Hook::skt)
                            .allMatch(hk -> hk.source().endsWith("@skill-manager-aaaa1111")),
                    "and it is the project's own: " + after.hooks());

            PluginEnablements.Session sub = PluginEnablements.session(
                    Files.createDirectories(proj.resolve("src")), user, user.resolve(".claude"),
                    user.resolve(".codex"));
            assertEquals(1L, sub.sktHooks("codex", "SessionStart"),
                    "codex applies the project's config in a subdirectory");
            assertTrue(sub.hooks().stream().filter(hk -> hk.agent().equals("claude") && hk.skt())
                            .allMatch(hk -> hk.source().endsWith("@skill-manager")),
                    "claude does not: a subdirectory session gets the user scope only");

            PluginEnablements.Session root = PluginEnablements.session(
                    user, user, user.resolve(".claude"), user.resolve(".codex"));
            assertEquals("root", root.tier(), "the home directory is the root tier");
            assertEquals(1L, root.sktHooks("claude", "SessionStart"), "read once, not as user and project");
            JsonNode json = JSON.readTree(root.toJson());
            assertEquals(1, json.path("metrics").path("session_start_skt_hook_registrations")
                    .path("claude").asInt(), "the metric name the graph reads");
            assertEquals(1, json.path("metrics").path("stale_enablements").asInt(), "stale metric");
        });

        suite.test("TOML edits: enabled is set in place, appended when absent, and only that table moves", () -> {
            String text = "a = 1\n\n[plugins.\"p@m\"]\nenabled = true\nx = 2\n\n[plugins.\"p@m2\"]\nenabled = true\n";
            String off = MarketplaceRegistrations.setTableBoolean(text, "plugins", "p@m", "enabled", false);
            assertEquals("a = 1\n\n[plugins.\"p@m\"]\nenabled = false\nx = 2\n\n[plugins.\"p@m2\"]\nenabled = true\n",
                    off, "in place");
            assertEquals(off, MarketplaceRegistrations.setTableBoolean(off, "plugins", "p@m", "enabled", false),
                    "idempotent");
            assertEquals("a = 1\n\n[plugins.\"q@m\"]\nenabled = false\n",
                    MarketplaceRegistrations.setTableBoolean("a = 1\n", "plugins", "q@m", "enabled", false),
                    "appended");
            assertEquals("[plugins.\"p@m\"]\nenabled = false\n",
                    MarketplaceRegistrations.setTableBoolean("[plugins.\"p@m\"]\n", "plugins", "p@m", "enabled", false),
                    "a table with no enabled line gets one");
        });

        // ------------------------------------------------ MRC-23 (#508): review of #481

        suite.test("#481-1: a plugin whose plugin.json cannot be read is unknown, not gone: nothing is pruned", () -> {
            Fixture f = Fixture.create();
            try {
                f.h().scaffoldUnitDir("beta", UnitKind.PLUGIN);
                f.h().seedUnit("beta", UnitKind.PLUGIN);
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%1$s": true,
                            "beta@%1$s": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), "[plugins.\"beta@%s\"]\nenabled = true\n".formatted(f.identity()));
                Files.writeString(f.h().store().pluginsDir().resolve("beta/.claude-plugin/plugin.json"), "{ not json");
                PluginMarketplace.RegenerateResult regen = new PluginMarketplace(f.h().store()).regenerate();
                assertTrue(!regen.pluginNames().contains("beta"), "beta is left out of the marketplace: " + regen.pluginNames());
                RecordingDriver claude = new RecordingDriver("claude", true);

                PluginEnablements.Reconciled r = PluginEnablements.reconcile(f.h().store(), regen.pluginNames(),
                        List.of(claude));

                assertEquals(List.of(), r.pruned(), "nothing pruned: " + r);
                assertEquals(List.of(), claude.pruned, "the harness was not asked to uninstall beta");
                assertTrue(MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .getOrDefault("beta@" + f.identity(), false), "beta is still enabled");
                assertContains(Files.readString(f.codex()), "beta@" + f.identity(), "codex keeps it too");
                assertContains(String.join("\n", r.notes()), "beta is installed in this home but its "
                        + "marketplace does not list it", "and the note says why");
            } finally {
                f.close();
            }
        });

        suite.test("#481-1 COMPANION: a plugin that is no longer installed is still pruned", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"gone@%s\": true\n  }\n}".formatted(f.identity()));
                PluginEnablements.Reconciled r = f.reconcile();
                assertEquals(List.of("claude:gone@" + f.identity()), r.pruned(), "pruned: " + r);
            } finally {
                f.close();
            }
        });

        suite.test("#481-2: an operator's own false entry is not recorded as this home's, and is never deleted", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true,
                            "alpha@skill-manager": false
                          }
                        }""".formatted(f.identity()));
                write(f.userSettings(), "{\n  \"enabledPlugins\": {\n    \"alpha@skill-manager\": true\n  }\n}");
                PluginEnablements.Reconciled first = PluginEnablements.reconcile(f.h().store(), List.of("alpha"), List.of());
                assertEquals(List.of(), first.disabled(), "nothing written: the entry was already false");
                Path record = new PluginMarketplace(f.h().store()).root().resolve(PluginEnablements.OVERRIDES_FILENAME);
                assertTrue(!Files.exists(record) || !Files.readString(record).contains("alpha@skill-manager"),
                        "and the operator's entry is not recorded as this home's");

                PluginEnablements.Reconciled second = PluginEnablements.reconcile(f.h().store(), List.of(), List.of());
                assertEquals(List.of(), second.released(), "nothing released");
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "the operator's false survives");
            } finally {
                f.close();
            }
        });

        suite.test("#481-3: a record that cannot be written takes the entries written in that run out again", () -> {
            Fixture f = Fixture.create();
            try {
                String before = """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true
                          }
                        }""".formatted(f.identity());
                write(f.settings(), before);
                write(f.codex(), "[plugins.\"alpha@%s\"]\nenabled = true\n".formatted(f.identity()));
                String codexBefore = Files.readString(f.codex());
                // The record's path is a directory: the write fails.
                Path record = new PluginMarketplace(f.h().store()).root().resolve(PluginEnablements.OVERRIDES_FILENAME);
                Files.createDirectories(record.resolve("in-the-way"));

                PluginEnablements.Reconciled r = f.reconcile();

                assertTrue(r.failed(), "reported as a failure: " + r);
                assertContains(String.join("\n", r.failures()), "could not record the disabling entries", "why");
                assertEquals(List.of(), r.disabled(), "and nothing is reported as disabled: " + r);
                assertTrue(!MarketplaceRegistrations.claudeEnabledPlugins(f.settings()).containsKey("alpha@skill-manager"),
                        "no disabling entry left behind with no record: " + Files.readString(f.settings()));
                assertEquals(codexBefore, Files.readString(f.codex()), "codex as it was");
            } finally {
                f.close();
            }
        });

        suite.test("#481-3: refresh-plugins exits 1 when the reconciliation failed", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"alpha@%s\": true\n  }\n}".formatted(f.identity()));
                Files.createDirectories(new PluginMarketplace(f.h().store()).root()
                        .resolve(PluginEnablements.OVERRIDES_FILENAME).resolve("in-the-way"));
                HarnessPluginCli.overrideDriversForTesting(List.of());
                Captured out;
                try {
                    out = capture(() -> new HomeCommand.RefreshPluginsCmd(f.h().store()).call());
                } finally {
                    HarnessPluginCli.clearDriverOverrideForTesting();
                }
                assertEquals(1, out.rc(), "exit 1: " + out.text());
                assertContains(out.text(), "could not record the disabling entries", "the failure is printed");
            } finally {
                f.close();
            }
        });

        suite.test("#481-5: a harness that fails to uninstall keeps the enablement, and the failure is reported", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"gone@%s\": true\n  }\n}".formatted(f.identity()));
                RecordingDriver failing = new RecordingDriver("claude", true) {
                    @Override public HarnessPluginCli.Result pruneStale(String plugin, String name) {
                        pruned.add(plugin + "@" + name);
                        return new HarnessPluginCli.Result(1, "", "permission denied writing the plugin cache");
                    }
                };
                PluginEnablements.Reconciled r = f.reconcile(failing);
                assertEquals(List.of(), r.pruned(), "not reported as pruned: " + r);
                assertTrue(r.failed(), "a failure: " + r);
                assertContains(String.join("\n", r.failures()), "permission denied", "with the CLI's words");
                assertTrue(MarketplaceRegistrations.claudeEnabledPlugins(f.settings()).containsKey("gone@" + f.identity()),
                        "the enablement stays, so the next refresh tries again");

                RecordingDriver notInstalled = new RecordingDriver("claude", true) {
                    @Override public HarnessPluginCli.Result pruneStale(String plugin, String name) {
                        return new HarnessPluginCli.Result(1, "", "✘ Failed to uninstall plugin \"" + plugin + "@" + name
                                + "\": Plugin \"" + plugin + "@" + name + "\" not found in installed plugins");
                    }
                };
                PluginEnablements.Reconciled again = f.reconcile(notInstalled);
                assertEquals(List.of("claude:gone@" + f.identity()), again.pruned(),
                        "a CLI that has no copy is no failure: " + again);
                assertTrue(!again.failed(), "no failure: " + again);
            } finally {
                f.close();
            }
        });

        suite.test("#481-4: a settings.json that is a link is written through; the link stays", () -> {
            Path dir = Files.createTempDirectory("pe-link-");
            Path shared = dir.resolve("shared-settings.json");
            Files.writeString(shared, "{\n  \"enabledPlugins\": {}\n}");
            Path link = dir.resolve("proj/.claude/settings.json");
            Files.createDirectories(link.getParent());
            Files.createSymbolicLink(link, shared);

            assertTrue(MarketplaceRegistrations.setClaudeEnabled(link, "x@y", false), "written");
            assertTrue(Files.isSymbolicLink(link), "the link is still a link");
            assertContains(Files.readString(shared), "\"x@y\": false", "the target holds the entry");
            assertTrue(MarketplaceRegistrations.removeClaudeDisabled(link, "x@y"), "released");
            assertTrue(Files.isSymbolicLink(link), "still a link");
            assertTrue(!Files.readString(shared).contains("x@y"), "the target lost it again");
            try (var entries = Files.list(dir.resolve("proj/.claude"))) {
                assertEquals(List.of(link), entries.toList(), "no temp file or copy left beside the link");
            }
        });

        suite.test("MAN2-18: sync projects nothing and writes no MCP entry at the user scope from a non-root home", () -> {
            Fixture f = Fixture.create();
            try {
                f.h().scaffoldUnitDir("solo", UnitKind.SKILL);
                f.h().seedUnit("solo", UnitKind.SKILL);
                dev.skillmanager.model.AgentUnit unit = new dev.skillmanager.model.Skill("solo", "fixture", "0.0.1",
                        List.of(), List.of(), List.of(), Map.of(), "body",
                        f.h().store().skillsDir().resolve("solo")).asUnit();
                dev.skillmanager.mcp.GatewayConfig gw = dev.skillmanager.mcp.GatewayConfig.of(
                        java.net.URI.create("http://127.0.0.1:1"));
                // An operator shell that exports the user-scope directories.
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, f.userHome().resolve(".claude"));
                AgentHomes.setOverride(AgentHomes.CLAUDE_HOME, f.userHome());
                AgentHomes.setOverride(AgentHomes.CODEX_HOME, f.userHome().resolve(".codex"));
                AgentHomes.setOverride(AgentHomes.GEMINI_HOME, f.userHome().resolve(".gemini"));
                assertEquals(List.of("claude", "codex", "gemini"),
                        PluginEnablements.misdirectedAgentConfig(f.h().store()).stream()
                                .map(PluginEnablements.Misdirected::agent).toList(), "all three are detected");

                dev.skillmanager.effects.EffectReceipt r = f.h().run(
                        new dev.skillmanager.effects.SkillEffect.SyncAgents(List.of(unit), gw));

                assertEquals(dev.skillmanager.effects.EffectStatus.PARTIAL, r.status(),
                        "the step fails, so sync exits non-zero: " + r);
                try (var walk = Files.walk(f.userHome())) {
                    assertEquals(List.of(f.userHome()), walk.toList(),
                            "nothing was written under the user scope");
                }
                assertContains(r.facts().toString(), "CLAUDE_CONFIG_DIR", "the refusal names the variable");

                // The same home with its own agent directories projects as before.
                AgentHomes.setOverride(AgentHomes.CLAUDE_CONFIG_DIR, f.h().claudeHome().resolve(".claude"));
                AgentHomes.setOverride(AgentHomes.CLAUDE_HOME, f.h().claudeHome());
                AgentHomes.setOverride(AgentHomes.CODEX_HOME, f.h().codexHome());
                AgentHomes.setOverride(AgentHomes.GEMINI_HOME, f.h().geminiHome());
                assertEquals(List.of(), PluginEnablements.misdirectedAgentConfig(f.h().store()), "its own are fine");
                f.h().run(new dev.skillmanager.effects.SkillEffect.SyncAgents(List.of(unit), gw));
                assertTrue(Files.isSymbolicLink(f.h().claudeHome().resolve(".claude/skills/solo")),
                        "projected into the home's own directory");
            } finally {
                f.close();
            }
        });

        // ------------------------------------------------ MRC-23 review of #512

        suite.test("R1: a failed record write puts back the value each entry had, an operator's true included", () -> {
            Fixture f = Fixture.create();
            try {
                String before = """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true,
                            "alpha@skill-manager": true
                          }
                        }""".formatted(f.identity());
                write(f.settings(), before);
                Files.createDirectories(new PluginMarketplace(f.h().store()).root()
                        .resolve(PluginEnablements.OVERRIDES_FILENAME).resolve("in-the-way"));

                PluginEnablements.Reconciled r = f.reconcile();

                assertTrue(r.failed(), "a failure: " + r);
                assertEquals(Boolean.TRUE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "the operator's true is back: " + Files.readString(f.settings()));
                assertEquals(before, Files.readString(f.settings()), "the file is as it was");
            } finally {
                f.close();
            }
        });

        suite.test("R2: a 0600 settings file stays 0600, also behind a link", () -> {
            Path dir = Files.createTempDirectory("pe-mode-");
            Path settings = dir.resolve("settings.json");
            Files.writeString(settings, "{\n  \"enabledPlugins\": {}\n}");
            var owner = java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(settings, owner);
            assertTrue(MarketplaceRegistrations.setClaudeEnabled(settings, "x@y", false), "written");
            assertEquals(owner, Files.getPosixFilePermissions(settings), "mode kept");

            Path link = dir.resolve("proj/.claude/settings.json");
            Files.createDirectories(link.getParent());
            Files.createSymbolicLink(link, settings);
            assertTrue(MarketplaceRegistrations.removeClaudeDisabled(link, "x@y"), "written through");
            assertTrue(Files.isSymbolicLink(link) && Files.isRegularFile(settings, java.nio.file.LinkOption.NOFOLLOW_LINKS),
                    "link stays a link, the target a regular file");
            assertEquals(owner, Files.getPosixFilePermissions(settings), "the target's mode kept");
        });

        suite.test("R3: only the CLI's own not-installed answer for this plugin counts as already gone", () -> {
            Fixture f = Fixture.create();
            try {
                for (String said : List.of(
                        "Error: cache directory /x/plugins/cache not found",
                        "✘ Failed to uninstall plugin \"other@" + f.identity() + "\": Plugin \"other@"
                                + f.identity() + "\" not found in installed plugins")) {
                    write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"gone@%s\": true\n  }\n}".formatted(f.identity()));
                    RecordingDriver failing = new RecordingDriver("claude", true) {
                        @Override public HarnessPluginCli.Result pruneStale(String plugin, String name) {
                            return new HarnessPluginCli.Result(1, "", said);
                        }
                    };
                    PluginEnablements.Reconciled r = f.reconcile(failing);
                    assertEquals(List.of(), r.pruned(), "not pruned on: " + said + " -> " + r);
                    assertTrue(r.failed(), "a failure on: " + said);
                    assertTrue(MarketplaceRegistrations.claudeEnabledPlugins(f.settings()).containsKey("gone@" + f.identity()),
                            "the enablement stays");
                }
                // Measured: claude-code's answer for a plugin it has no copy of.
                RecordingDriver absent = new RecordingDriver("claude", true) {
                    @Override public HarnessPluginCli.Result pruneStale(String plugin, String name) {
                        return new HarnessPluginCli.Result(1, "", "✘ Failed to uninstall plugin \"" + plugin + "@" + name
                                + "\": Plugin \"" + plugin + "@" + name + "\" not found in installed plugins");
                    }
                };
                assertEquals(List.of("claude:gone@" + f.identity()), f.reconcile(absent).pruned(), "that one prunes");
            } finally {
                f.close();
            }
        });

        suite.test("R5: a release puts back the value the entry had before this home wrote it", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), """
                        {
                          "enabledPlugins": {
                            "alpha@%s": true,
                            "alpha@skill-manager": true
                          }
                        }""".formatted(f.identity()));
                write(f.codex(), "[plugins.\"alpha@%s\"]\nenabled = true\n\n[plugins.\"alpha@skill-manager\"]\nenabled = true\n"
                        .formatted(f.identity()));
                f.reconcile();
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "disabled while this home holds alpha");
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.codexPlugins(f.codex()).get("alpha@skill-manager"),
                        "codex too");

                dev.skillmanager.shared.util.Fs.deleteRecursive(f.h().store().pluginsDir().resolve("alpha"));
                PluginEnablements.Reconciled gone = PluginEnablements.reconcile(f.h().store(), List.of(), List.of());
                assertTrue(gone.released().contains("claude:alpha@skill-manager")
                        && gone.released().contains("codex:alpha@skill-manager"), "released: " + gone);
                assertEquals(Boolean.TRUE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "the operator's true is back: " + Files.readString(f.settings()));
                assertEquals(Boolean.TRUE, MarketplaceRegistrations.codexPlugins(f.codex()).get("alpha@skill-manager"),
                        "codex's true is back: " + Files.readString(f.codex()));
            } finally {
                f.close();
            }
        });

        suite.test("R5: a record from before prior values were kept leaves its entries as they are, and says so", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"alpha@skill-manager\": false\n  }\n}");
                Path record = new PluginMarketplace(f.h().store()).root().resolve(PluginEnablements.OVERRIDES_FILENAME);
                Files.createDirectories(record.getParent());
                Files.writeString(record, "{\n  \"claude\" : [ \"alpha@skill-manager\" ],\n  \"codex\" : [ ]\n}\n");

                dev.skillmanager.shared.util.Fs.deleteRecursive(f.h().store().pluginsDir().resolve("alpha"));
                PluginEnablements.Reconciled r = PluginEnablements.reconcile(f.h().store(), List.of(), List.of());
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "not deleted: its value before is unknown");
                assertTrue(!r.released().contains("claude:alpha@skill-manager"), "not counted as released: " + r);
                assertTrue(r.notes().stream().anyMatch(n -> n.contains("alpha@skill-manager") && n.contains("left as it is")),
                        "said so: " + r.notes());
            } finally {
                f.close();
            }
        });

        suite.test("MRC-23-DF-11: an old record's entry left as it is stays in the record, so it is never stranded untracked", () -> {
            Fixture f = Fixture.create();
            try {
                write(f.settings(), "{\n  \"enabledPlugins\": {\n    \"alpha@skill-manager\": false\n  }\n}");
                Path record = new PluginMarketplace(f.h().store()).root().resolve(PluginEnablements.OVERRIDES_FILENAME);
                Files.createDirectories(record.getParent());
                Files.writeString(record, "{\n  \"claude\" : [ \"alpha@skill-manager\" ],\n  \"codex\" : [ ]\n}\n");

                dev.skillmanager.shared.util.Fs.deleteRecursive(f.h().store().pluginsDir().resolve("alpha"));
                PluginEnablements.reconcile(f.h().store(), List.of(), List.of());
                assertEquals(Boolean.FALSE, MarketplaceRegistrations.claudeEnabledPlugins(f.settings())
                        .get("alpha@skill-manager"), "still not deleted: its value before is unknown");
                assertContains(Files.readString(record), "alpha@skill-manager",
                        "the record still names it as this home's, so a later run can see it");
                PluginEnablements.Reconciled again = PluginEnablements.reconcile(f.h().store(), List.of(), List.of());
                assertTrue(again.notes().stream().anyMatch(n -> n.contains("alpha@skill-manager") && n.contains("left as it is")),
                        "and the next run says so again instead of forgetting it: " + again.notes());
                assertContains(Files.readString(record), "alpha@skill-manager", "still recorded");
            } finally {
                f.close();
            }
        });

        return suite.runAll();
    }

    private static void marketplace(Path store, String name, String plugin) throws IOException {
        Path root = store.resolve("plugin-marketplace");
        write(root.resolve(".claude-plugin/marketplace.json"), """
                {"name": "%s", "plugins": [{"name": "%s", "source": "./plugins/%s"}]}
                """.formatted(name, plugin, plugin));
        write(store.resolve("plugins").resolve(plugin).resolve("hooks/hooks.json"), """
                {"hooks": {
                  "SessionStart": [{"hooks": [{"type": "command", "command": "\\"${CLAUDE_PLUGIN_ROOT}/hooks/skt-session-start.sh\\""}]}],
                  "PostToolUse": [{"matcher": "*", "hooks": [{"type": "command", "command": "\\"${CLAUDE_PLUGIN_ROOT}/hooks/skt-post-tool.sh\\""}]}]
                }}
                """);
        Files.createDirectories(root.resolve("plugins"));
        Files.createSymbolicLink(root.resolve("plugins").resolve(plugin),
                Path.of("../../plugins").resolve(plugin));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private PluginEnablementsTest() {}
}
