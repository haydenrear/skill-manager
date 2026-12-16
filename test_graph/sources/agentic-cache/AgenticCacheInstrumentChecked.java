///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the two instruments can and cannot see on this host, read before
 * anything is measured with them.
 *
 * <h2>Asserted: the probe's two controls</h2>
 *
 * <p>A hard link must come back shared and a byte-for-byte copy must come back
 * unshared, through {@code classprobe.py} — the wrapper every per-class figure
 * in the report goes through — and through {@code StorageSharing} directly, so
 * a wrapper that changed the probe's answer is caught here rather than read as
 * a cost. {@code StorageSharing}'s javadoc is why both: a probe that goes blind
 * and a probe that reports sharing for everything were each observed, and
 * neither is detectable from a measurement alone.
 *
 * <h2>The volume</h2>
 *
 * <p>This node records which volume the run is measured on — the host's, or
 * one of its own handed to it through {@code AGENTIC_CACHE_VOLUME}
 * ({@code AgenticCacheSupport.describeVolume}) — and fails when a dedicated
 * volume was asked for and the directory named is not a mount of its own.
 * Every free-space figure in the report is about that volume.
 *
 * <h2>Recorded, not asserted: free space</h2>
 *
 * <p>Free space is a volume-wide number on a host other processes write to, so
 * nothing about it is a verdict here. Two things are written down for whoever
 * reads a delta later:
 *
 * <ul>
 *   <li><b>Idle noise.</b> Ten samples a second apart with this graph doing
 *       nothing: how far the number moves by itself — on the measuring volume,
 *       and on the host volume beside it.</li>
 *   <li><b>A known write.</b> {@value #CALIBRATION_BYTES} incompressible bytes,
 *       then the same file removed: what the instrument reports for a cost
 *       whose true value is known, and whether deleting gives it back within
 *       the window a later step would be read in.</li>
 * </ul>
 */
public class AgenticCacheInstrumentChecked {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.instrument.checked")
            .kind(NodeSpec.Kind.EVIDENCE)
            .dependsOn("env.prepared")
            .tags("agentic-cache", "instrument")
            .timeout("300s");

    private static final long CONTROL_BYTES = 4L * 1024 * 1024;
    private static final long CALIBRATION_BYTES = 32L * 1024 * 1024;

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            Map<String, Object> volume = AgenticCacheSupport.describeVolume(ctx);
            Path root = AgenticCacheSupport.root(ctx);
            Path host = Path.of(ctx.get("env.prepared", "home").orElseThrow());
            boolean a_requested_dedicated_volume_is_a_mount_of_its_own =
                    !Boolean.TRUE.equals(volume.get("dedicated_requested"))
                            || AgenticCacheSupport.VOLUME_DEDICATED.equals(volume.get("kind"));
            Path work = root.resolve("instrument");
            Files.createDirectories(work);

            String python = StorageSharing.python();
            boolean the_extent_probe_is_present = python != null
                    && Files.isReadable(StorageSharing.script())
                    && Files.isReadable(AgenticCacheSupport.classProbe());
            if (!the_extent_probe_is_present) {
                return NodeResult.fail(SPEC.id(), "no python3, or the extent probe is missing: "
                                + StorageSharing.script() + ", " + AgenticCacheSupport.classProbe())
                        .assertion("the_extent_probe_is_present", false);
            }

            // ---- controls ---------------------------------------------
            Path payloadDir = work.resolve("payload");
            Path payload = payloadDir.resolve("payload.bin");
            StorageSharing.writeIncompressible(payload, CONTROL_BYTES);
            Path hardlink = work.resolve("control-hardlink");
            Path bytecopy = work.resolve("control-bytecopy");
            Path reflink = work.resolve("control-reflink");
            StorageSharing.hardLink(payload, hardlink.resolve("payload.bin"));
            StorageSharing.streamCopy(payload, bytecopy.resolve("payload.bin"));
            StorageSharing.attributedCopy(payload, reflink.resolve("payload.bin"));

            StorageSharing.Measurement direct = StorageSharing.measure(python, payloadDir,
                    List.of(hardlink, bytecopy, reflink));
            Map<String, Path> targets = new LinkedHashMap<>();
            targets.put("hardlink", hardlink);
            targets.put("bytecopy", bytecopy);
            targets.put("reflink", reflink);
            Map<String, Object> wrapped = AgenticCacheSupport.classProbe(
                    Map.of("payload", payloadDir), targets);
            Map<String, Object> wrappedTargets = (Map<String, Object>) wrapped.get("targets");

            long wrappedHardlink = sharedAny(wrappedTargets, "hardlink");
            long wrappedBytecopy = sharedAny(wrappedTargets, "bytecopy");
            long wrappedReflink = sharedAny(wrappedTargets, "reflink");
            boolean the_probe_sees_a_hard_link_as_shared =
                    !direct.target(0).nothingShared() && wrappedHardlink == CONTROL_BYTES;
            boolean the_probe_sees_a_plain_byte_copy_as_not_shared =
                    direct.target(1).nothingShared() && wrappedBytecopy == 0;
            boolean the_wrapper_agrees_with_the_probe =
                    wrappedHardlink == direct.target(0).sharedBytes()
                            && wrappedBytecopy == direct.target(1).sharedBytes()
                            && wrappedReflink == direct.target(2).sharedBytes();
            boolean the_probe_answered_for_every_file = direct.probeAnsweredEverything();
            boolean jdkCopySharesBlocksHere = !direct.target(2).nothingShared();

            // ---- free space: idle noise, then a known write ------------
            Map<String, Object> idle = AgenticCacheSupport.idle(root, 10, 1000);
            // The volume the run would have been measured on without one of
            // its own, sampled the same way, so the report shows what the
            // dedicated volume is keeping out. Identical to `idle` in kind on
            // a shared-volume run.
            Map<String, Object> hostIdle = AgenticCacheSupport.idle(host, 10, 1000);

            long before = AgenticCacheSupport.freeKib(root);
            Path known = work.resolve("calibration.bin");
            StorageSharing.writeIncompressible(known, CALIBRATION_BYTES);
            long afterWrite = AgenticCacheSupport.freeKib(root);
            Files.delete(known);
            long afterDelete = AgenticCacheSupport.freeKib(root);
            boolean free_space_is_readable = before > 0 && afterWrite > 0 && afterDelete > 0;

            Map<String, Object> calibration = new LinkedHashMap<>();
            calibration.put("written_kib", CALIBRATION_BYTES / 1024);
            calibration.put("df_delta_kib", before - afterWrite);
            calibration.put("error_kib", (before - afterWrite) - CALIBRATION_BYTES / 1024);
            calibration.put("reclaimed_on_delete_kib", afterDelete - afterWrite);

            Map<String, Object> controls = new LinkedHashMap<>();
            controls.put("hardlink_seen_shared", the_probe_sees_a_hard_link_as_shared);
            controls.put("bytecopy_seen_unshared", the_probe_sees_a_plain_byte_copy_as_not_shared);
            controls.put("jdk_copy_shares_blocks", jdkCopySharesBlocksHere);

            Map<String, Object> platform = new LinkedHashMap<>();
            platform.put("os", System.getProperty("os.name"));
            platform.put("arch", System.getProperty("os.arch"));
            platform.put("filesystem", Files.getFileStore(root).type());
            platform.put("probe_platform", direct.platform());

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("platform", platform);
            fragment.put("volume", volume);
            fragment.put("free_kib_at_start", before);
            fragment.put("load_average_1m", AgenticCacheSupport.loadAverage());
            fragment.put("idle_noise", idle);
            fragment.put("host_idle_noise", hostIdle);
            fragment.put("calibration", calibration);
            fragment.put("controls", controls);
            AgenticCacheSupport.writeFragment(ctx, "instrument", fragment);

            StorageSharing.rmrf(work);
            // Read back from the fragment by every later node; see
            // AgenticCacheSupport.whyNotMeasurable.

            boolean pass = the_probe_sees_a_hard_link_as_shared
                    && the_probe_sees_a_plain_byte_copy_as_not_shared
                    && the_wrapper_agrees_with_the_probe
                    && the_probe_answered_for_every_file
                    && free_space_is_readable
                    && a_requested_dedicated_volume_is_a_mount_of_its_own;
            String detail = "direct hardlink: " + direct.target(0).describe()
                    + " | direct bytecopy: " + direct.target(1).describe()
                    + " | wrapped hardlink=" + wrappedHardlink + " bytecopy=" + wrappedBytecopy
                    + " reflink=" + wrappedReflink + " | volume=" + volume + " | idle=" + idle
                    + " | calibration=" + calibration;
            return (pass ? NodeResult.pass(SPEC.id()) : NodeResult.fail(SPEC.id(), detail))
                    .assertion("the_extent_probe_is_present", true)
                    .assertion("the_probe_sees_a_hard_link_as_shared",
                            the_probe_sees_a_hard_link_as_shared)
                    .assertion("the_probe_sees_a_plain_byte_copy_as_not_shared",
                            the_probe_sees_a_plain_byte_copy_as_not_shared)
                    .assertion("the_wrapper_agrees_with_the_probe",
                            the_wrapper_agrees_with_the_probe)
                    .assertion("the_probe_answered_for_every_file",
                            the_probe_answered_for_every_file)
                    .assertion("free_space_is_readable", free_space_is_readable)
                    .assertion("a_requested_dedicated_volume_is_a_mount_of_its_own",
                            a_requested_dedicated_volume_is_a_mount_of_its_own)
                    .metric("idleSpreadKib", AgenticCacheSupport.number(idle.get("spread_kib")))
                    .metric("idleDriftKib", AgenticCacheSupport.number(idle.get("drift_kib")))
                    .metric("hostIdleSpreadKib",
                            AgenticCacheSupport.number(hostIdle.get("spread_kib")))
                    .metric("dedicatedVolume", AgenticCacheSupport.VOLUME_DEDICATED
                            .equals(volume.get("kind")) ? 1 : 0)
                    .metric("calibrationWrittenKib", CALIBRATION_BYTES / 1024)
                    .metric("calibrationDfDeltaKib", before - afterWrite)
                    .metric("calibrationReclaimedOnDeleteKib", afterDelete - afterWrite)
                    .log(detail);
        });
    }

    @SuppressWarnings("unchecked")
    private static long sharedAny(Map<String, Object> targets, String name) {
        return AgenticCacheSupport.number(
                ((Map<String, Object>) targets.get(name)).get("sharedWithAny"));
    }
}
