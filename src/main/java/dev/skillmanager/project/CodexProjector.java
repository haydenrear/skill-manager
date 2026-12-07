package dev.skillmanager.project;

import dev.skillmanager.agent.CodexAgent;
import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

/**
 * Projects skills into Codex's tree. v1 doesn't project plugins — Codex
 * doesn't yet have a plugin loader. The interface call returns an empty
 * projection list for {@link UnitKind#PLUGIN} so the per-projector loop
 * just skips Codex on plugin installs without special-casing the caller.
 *
 * <ul>
 *   <li>{@link UnitKind#SKILL} → {@code <codexHome>/.codex/skills/<name>}</li>
 *   <li>{@link UnitKind#PLUGIN} → no projection (returns empty list)</li>
 * </ul>
 *
 * <p>Plugin support lands when Codex's plugin story stabilizes — interface
 * accepts the change without further refactoring.
 */
public final class CodexProjector implements Projector {

    private final Path skillsDir;
    private final Path pluginsDir;

    public CodexProjector(Path skillsDir, Path pluginsDir) {
        this.skillsDir = skillsDir;
        this.pluginsDir = pluginsDir;
    }

    public static CodexProjector forDefaultAgent() {
        CodexAgent agent = new CodexAgent();
        return new CodexProjector(agent.skillsDir(), agent.pluginsDir());
    }

    @Override public String agentId() { return "codex"; }
    @Override public Path skillsDir() { return skillsDir; }
    @Override public Path pluginsDir() { return pluginsDir; }

    @Override
    public List<Projection> planProjection(AgentUnit unit, SkillStore store) {
        if (unit.kind() != UnitKind.SKILL) return List.of();
        Path source = store.unitDir(unit.name(), unit.kind());
        // A mono-repo member is `<repo>/<unit>` (MRC-10); an agent's skills
        // directory is flat, so it goes by the name its own manifest gives it.
        Path target = skillsDir.resolve(dev.skillmanager.store.UnitLocator.leaf(unit.name()));
        // Several installed skills can share that name; the one installed first
        // keeps it, and the others are not projected (UnitLocator.flatNameHolder).
        if (!new dev.skillmanager.store.UnitLocator(store).holdsFlatName(unit.name(), unit.kind())) {
            return List.of();
        }
        return List.of(new Projection(agentId(), source, target, unit.kind()));
    }

    // apply/remove are Projector's — see Projector#clearForProjection.
}
