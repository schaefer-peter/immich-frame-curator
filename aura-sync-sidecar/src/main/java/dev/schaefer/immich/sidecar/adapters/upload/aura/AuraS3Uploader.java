package dev.schaefer.immich.sidecar.adapters.upload.aura;

public interface AuraS3Uploader {

    AuraS3UploadResult upload(AuraS3UploadRequest request);
}
