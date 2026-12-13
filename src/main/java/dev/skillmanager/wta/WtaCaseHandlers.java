package dev.skillmanager.wta;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * The cases whose effect skill-manager has to act on, each with its {@link WtaCaseHandler}.
 *
 * <p><b>Adding a case</b> is one entry in {@code wta/catalog/cases.yaml} (then
 * {@code uv run --project wta python wta/tools/gen_catalog.py}), one test, and -- only if the
 * case's effect is new to skill-manager -- one {@code put} here. Rendering, the receipt
 * status and the exit code need nothing: they are derived from the catalog for every case.
 *
 * <p>Empty while no command is migrated onto wta (MRC-32); MRC-34..37 add the handlers their
 * migrations need.
 */
public final class WtaCaseHandlers {

    private final Map<WtaCase, WtaCaseHandler> handlers;

    private static final WtaCaseHandlers DEFAULT = new WtaCaseHandlers(defaults());

    private static Map<WtaCase, WtaCaseHandler> defaults() {
        Map<WtaCase, WtaCaseHandler> m = new EnumMap<>(WtaCase.class);
        // One line per case whose effect is new to skill-manager, e.g.
        //   m.put(WtaCase.ADOPT_FULL_CLONE, (finding, result, ctx) -> List.of(...));
        return m;
    }

    private WtaCaseHandlers(Map<WtaCase, WtaCaseHandler> handlers) {
        this.handlers = handlers.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new EnumMap<>(handlers));
    }

    /** The handlers production runs. */
    public static WtaCaseHandlers defaultHandlers() { return DEFAULT; }

    /** A copy with one more handler (tests, and a caller composing its own set). */
    public WtaCaseHandlers with(WtaCase c, WtaCaseHandler h) {
        Map<WtaCase, WtaCaseHandler> m = new EnumMap<>(WtaCase.class);
        m.putAll(handlers);
        m.put(c, h);
        return new WtaCaseHandlers(m);
    }

    public Optional<WtaCaseHandler> forCase(WtaCase c) {
        return Optional.ofNullable(handlers.get(c));
    }

    public Map<WtaCase, WtaCaseHandler> all() { return handlers; }
}
