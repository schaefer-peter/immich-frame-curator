package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.ImmichAsset;
import java.util.List;

public interface ImmichAssetSource {

    List<ImmichAsset> fetchAssets();
}
