package dev.schaefer.immich.curator;

import dev.schaefer.immich.curator.application.CuratorRunResult;
import dev.schaefer.immich.curator.application.SeasonalCuratorService;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import java.io.PrintStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

@QuarkusMain
public class CuratorMain implements QuarkusApplication {

    private static final String DRY_RUN_FLAG = "--dry-run";
    private static final String DISCARD_OPEN_BATCH_FLAG = "--discard-open-batch";

    private final SeasonalCuratorService curatorService;
    private final CuratorConfig curatorConfig;
    private final ImmichConfig immichConfig;
    private final PrintStream out;
    private final PrintStream err;

    @Inject
    public CuratorMain(
            SeasonalCuratorService curatorService,
            CuratorConfig curatorConfig,
            ImmichConfig immichConfig) {
        this(curatorService, curatorConfig, immichConfig, System.out, System.err);
    }

    CuratorMain(
            SeasonalCuratorService curatorService,
            CuratorConfig curatorConfig,
            ImmichConfig immichConfig,
            PrintStream out,
            PrintStream err) {
        this.curatorService = Objects.requireNonNull(curatorService, "curatorService");
        this.curatorConfig = Objects.requireNonNull(curatorConfig, "curatorConfig");
        this.immichConfig = Objects.requireNonNull(immichConfig, "immichConfig");
        this.out = Objects.requireNonNull(out, "out");
        this.err = Objects.requireNonNull(err, "err");
    }

    @Override
    public int run(String... args) {
        Options options;
        try {
            options = parseOptions(args);
        } catch (IllegalArgumentException failure) {
            err.println(failure.getMessage());
            err.println("Usage: immich-frame-curator [" + DRY_RUN_FLAG + "] ["
                    + DISCARD_OPEN_BATCH_FLAG + "]");
            return 1;
        }
        try {
            CuratorRunResult result = curatorService.run(
                    options.dryRun(), false, options.discardOpenBatch());
            printSummary(result);
            return result.skippedDueToOpenBatch() ? 3 : 0;
        } catch (RuntimeException failure) {
            err.println("Curation failed: " + failure.getMessage());
            return 1;
        }
    }

    private Options parseOptions(String... args) {
        boolean dryRun = curatorConfig.dryRun();
        boolean discardOpenBatch = false;
        if (args == null) {
            return new Options(dryRun, discardOpenBatch);
        }
        for (String arg : args) {
            if (DRY_RUN_FLAG.equals(arg)) {
                dryRun = true;
            } else if (DISCARD_OPEN_BATCH_FLAG.equals(arg)) {
                discardOpenBatch = true;
            } else {
                throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }
        return new Options(dryRun, discardOpenBatch);
    }

    private record Options(boolean dryRun, boolean discardOpenBatch) {
    }

    private void printSummary(CuratorRunResult result) {
        ZoneId zone = ZoneId.of(curatorConfig.timezone());
        out.println("Immich base URL: " + immichConfig.baseUrl());
        out.println("Dry run: " + result.dryRun());
        if (result.skippedDueToOpenBatch()) {
            out.println("Open batch: " + result.openBatchId());
            out.println("Skipped because a batch is open");
            return;
        }
        out.println("Already ran today: " + result.alreadyRanToday());
        out.println("Fetched candidates: " + result.fetchedCandidates());
        out.println("Seasonal matches: " + result.seasonalMatches());
        out.println("After deduplication: " + result.deduplicatedCandidates());
        out.println("Available after cooldown: " + result.availableAfterCooldownCandidates());
        out.println("Selected batch items: " + result.selectedAssets().size());
        if (result.selectedAssets().isEmpty()) {
            out.println("  (none)");
            return;
        }
        for (ScoredAsset scored : result.selectedAssets()) {
            ImmichAsset asset = scored.asset();
            LocalDate captureDate = asset.localDateTime() != null
                    ? asset.localDateTime().toLocalDate()
                    : LocalDate.ofInstant(asset.takenAt(), zone);
            out.printf("  - %s  %s  %s%n", captureDate, asset.id(), asset.fileName());
        }
    }
}
