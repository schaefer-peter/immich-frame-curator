package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

@ConfigMapping(prefix = "curator")
public interface CuratorConfig {

    @WithDefault("./staging")
    Path stagingDir();

    @WithDefault("true")
    boolean dryRun();

    @WithDefault("./data/state.json")
    Path stateFile();

    @WithDefault("UTC")
    String timezone();

    @WithDefault("30")
    int cooldownDays();

    @WithDefault("10")
    int dedupWindowMinutes();

    @WithDefault("1")
    int maxPerSeries();

    @WithDefault("14")
    int windowDays();

    @WithDefault("30")
    int batchSize();

    @WithDefault("3")
    int maxPerDay();

    @WithDefault("10")
    int maxPerYear();

    @WithDefault("false")
    boolean includeFavoritesOnly();

    @WithDefault("true")
    boolean excludeVideos();

    @WithDefault("true")
    boolean excludeScreenshots();

    @WithDefault(
            "nef,cr2,cr3,arw,dng,rw2,orf,raf,pef,srw,3fr,ari,cap,cin,crw,dcr,erf,fff,"
                    + "iiq,k25,kdc,mrw,nrw,ori,raw,rwl,sr2,srf,x3f,heic,heif,hif,webp,avif,jxl,jp2,psd,svg")
    List<String> excludedExtensions();

    @WithDefault("800")
    Optional<Integer> minWidth();

    @WithDefault("600")
    Optional<Integer> minHeight();

    @WithDefault("1600")
    int preferredWidth();

    @WithDefault("1200")
    int preferredHeight();

    @WithDefault("replace-tracked")
    String cleanupPolicy();
}
