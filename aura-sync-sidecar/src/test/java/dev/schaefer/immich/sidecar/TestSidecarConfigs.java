package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.sidecar.config.SidecarConfig;
import java.nio.file.Path;
import java.util.Optional;

final class TestSidecarConfigs {

    private TestSidecarConfigs() {
    }

    static SidecarConfig aura(
            Path stagingDir,
            Path stateDir,
            Path exportDir,
            String frameId,
            String frameAllowlist,
            String userId,
            String authToken,
            boolean loginEnabled,
            String email,
            String password,
            String tokenCacheFile) {
        return new Config(
                stagingDir,
                stateDir,
                exportDir,
                frameId,
                frameAllowlist,
                userId,
                authToken,
                loginEnabled,
                email,
                password,
                tokenCacheFile);
    }

    static SidecarConfig validAura(Path stateDir, Path exportDir, String frameId, String frameAllowlist) {
        return aura(
                stateDir,
                stateDir,
                exportDir,
                frameId,
                frameAllowlist,
                "user-1",
                "token-secret",
                false,
                null,
                null,
                null);
    }

    static SidecarConfig withRunSettings(
            SidecarConfig delegate,
            long delayBetweenAssetsMs,
            int maxAttempts,
            String retryBackoffMs,
            double minSuccessRatio) {
        return new SidecarConfig() {
            @Override
            public Path stagingDir() {
                return delegate.stagingDir();
            }

            @Override
            public Path stateDir() {
                return delegate.stateDir();
            }

            @Override
            public Path exportDir() {
                return delegate.exportDir();
            }

            @Override
            public Optional<String> adapter() {
                return delegate.adapter();
            }

            @Override
            public SidecarConfig.Upload upload() {
                return new SidecarConfig.Upload() {
                    @Override
                    public long delayBetweenAssetsMs() {
                        return delayBetweenAssetsMs;
                    }

                    @Override
                    public int maxAttempts() {
                        return maxAttempts;
                    }

                    @Override
                    public String retryBackoffMs() {
                        return retryBackoffMs;
                    }
                };
            }

            @Override
            public SidecarConfig.Cleanup cleanup() {
                return () -> minSuccessRatio;
            }

            @Override
            public SidecarConfig.Presentation presentation() {
                return delegate.presentation();
            }

            @Override
            public SidecarConfig.Aura aura() {
                return delegate.aura();
            }
        };
    }

    static SidecarConfig withPresentation(
            SidecarConfig delegate, String landscape, String portrait) {
        return new SidecarConfig() {
            @Override
            public Path stagingDir() {
                return delegate.stagingDir();
            }

            @Override
            public Path stateDir() {
                return delegate.stateDir();
            }

            @Override
            public Path exportDir() {
                return delegate.exportDir();
            }

            @Override
            public Optional<String> adapter() {
                return delegate.adapter();
            }

            @Override
            public SidecarConfig.Upload upload() {
                return delegate.upload();
            }

            @Override
            public SidecarConfig.Cleanup cleanup() {
                return delegate.cleanup();
            }

            @Override
            public SidecarConfig.Presentation presentation() {
                return new SidecarConfig.Presentation() {
                    @Override
                    public String landscape() {
                        return landscape;
                    }

                    @Override
                    public String portrait() {
                        return portrait;
                    }
                };
            }

            @Override
            public SidecarConfig.Aura aura() {
                return delegate.aura();
            }
        };
    }

    private record Config(
            Path stagingDir,
            Path stateDir,
            Path exportDir,
            String frameId,
            String frameAllowlist,
            String userId,
            String authToken,
            boolean loginEnabled,
            String email,
            String password,
            String tokenCacheFile)
            implements SidecarConfig {

        Config {
            stagingDir = stagingDir == null ? Path.of("/staging") : stagingDir;
            stateDir = stateDir == null ? Path.of("/state") : stateDir;
            exportDir = exportDir == null ? Path.of("/export") : exportDir;
        }

        @Override
        public Optional<String> adapter() {
            return Optional.of("aura-api");
        }

        @Override
        public SidecarConfig.Upload upload() {
            return new SidecarConfig.Upload() {
                @Override
                public long delayBetweenAssetsMs() {
                    return 2000;
                }

                @Override
                public int maxAttempts() {
                    return 3;
                }

                @Override
                public String retryBackoffMs() {
                    return "2000,4000,8000";
                }
            };
        }

        @Override
        public SidecarConfig.Cleanup cleanup() {
            return () -> 1.0;
        }

        @Override
        public SidecarConfig.Presentation presentation() {
            return new SidecarConfig.Presentation() {
                @Override
                public String landscape() {
                    return "crop";
                }

                @Override
                public String portrait() {
                    return "fit";
                }
            };
        }

        @Override
        public SidecarConfig.Aura aura() {
            return new AuraValues(
                    frameId,
                    frameAllowlist,
                    userId,
                    authToken,
                    loginEnabled,
                    email,
                    password,
                    tokenCacheFile);
        }
    }

    private static final class AuraValues implements SidecarConfig.Aura {

        private final String frameId;
        private final String frameAllowlist;
        private final String userId;
        private final String authToken;
        private final boolean loginEnabled;
        private final String email;
        private final String password;
        private final String tokenCacheFile;

        private AuraValues(
                String frameId,
                String frameAllowlist,
                String userId,
                String authToken,
                boolean loginEnabled,
                String email,
                String password,
                String tokenCacheFile) {
            this.frameId = frameId;
            this.frameAllowlist = frameAllowlist;
            this.userId = userId;
            this.authToken = authToken;
            this.loginEnabled = loginEnabled;
            this.email = email;
            this.password = password;
            this.tokenCacheFile = tokenCacheFile;
        }

        @Override
        public String apiBaseUrl() {
            return "https://api.pushd.com/v5";
        }

        @Override
        public Optional<String> userId() {
            return Optional.ofNullable(userId);
        }

        @Override
        public Optional<String> authToken() {
            return Optional.ofNullable(authToken);
        }

        @Override
        public Optional<String> frameId() {
            return Optional.ofNullable(frameId);
        }

        @Override
        public Optional<String> frameAllowlist() {
            return Optional.ofNullable(frameAllowlist);
        }

        @Override
        public Optional<String> tokenCacheFile() {
            return Optional.ofNullable(tokenCacheFile);
        }

        @Override
        public String cognitoRegion() {
            return "us-east-1";
        }

        @Override
        public String cognitoIdentityPoolId() {
            return "us-east-1:b92826c0-8274-43db-abff-136977c13598";
        }

        @Override
        public String s3Bucket() {
            return "images.senseapp.co";
        }

        @Override
        public SidecarConfig.Aura.Login login() {
            return new LoginValues(loginEnabled, email, password);
        }
    }

    private static final class LoginValues implements SidecarConfig.Aura.Login {

        private final boolean enabled;
        private final String email;
        private final String password;

        private LoginValues(boolean enabled, String email, String password) {
            this.enabled = enabled;
            this.email = email;
            this.password = password;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public Optional<String> email() {
            return Optional.ofNullable(email);
        }

        @Override
        public Optional<String> password() {
            return Optional.ofNullable(password);
        }
    }
}
