package dev.schaefer.immich.sidecar.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.nio.file.Path;
import java.util.Optional;

@ConfigMapping(prefix = "sidecar")
public interface SidecarConfig {

    @WithDefault("/staging")
    Path stagingDir();

    @WithDefault("/state")
    Path stateDir();

    @WithDefault("/export")
    Path exportDir();

    Optional<String> adapter();

    Upload upload();

    Cleanup cleanup();

    Presentation presentation();

    Aura aura();

    interface Upload {

        @WithDefault("2000")
        long delayBetweenAssetsMs();

        @WithDefault("3")
        int maxAttempts();

        @WithDefault("2000,4000,8000")
        String retryBackoffMs();
    }

    interface Cleanup {

        @WithDefault("1.0")
        double minSuccessRatio();
    }

    interface Presentation {

        @WithDefault("crop")
        String landscape();

        @WithDefault("fit")
        String portrait();
    }

    interface Aura {

        @WithDefault("https://api.pushd.com/v5")
        String apiBaseUrl();

        Optional<String> userId();

        Optional<String> authToken();

        Optional<String> frameId();

        Optional<String> frameAllowlist();

        Optional<String> tokenCacheFile();

        @WithDefault("us-east-1")
        String cognitoRegion();

        @WithDefault("us-east-1:b92826c0-8274-43db-abff-136977c13598")
        String cognitoIdentityPoolId();

        @WithDefault("images.senseapp.co")
        String s3Bucket();

        Login login();

        interface Login {

            @WithDefault("false")
            boolean enabled();

            Optional<String> email();

            Optional<String> password();
        }
    }
}
