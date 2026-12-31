import com.android.bundle.Config;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Sets resource_optimizations.sparse_encoding = DISABLED in a BundleConfig.pb.
 * Used by the release workflow so bundletool emits a single minSdk 29 APK set
 * instead of also generating an SDK 32 sparse-resource variant.
 */
public final class PatchBundleConfig {

    private PatchBundleConfig() {
    }

    public static void main(String[] args) throws Exception {
        Config.BundleConfig config =
                Config.BundleConfig.parseFrom(Files.readAllBytes(Path.of(args[0])));
        Config.Optimizations optimizations = config.getOptimizations();
        Config.ResourceOptimizations oldResourceOptimizations =
                optimizations.hasResourceOptimizations()
                        ? optimizations.getResourceOptimizations()
                        : Config.ResourceOptimizations.getDefaultInstance();
        Config.ResourceOptimizations newResourceOptimizations =
                oldResourceOptimizations.toBuilder()
                        .setSparseEncoding(
                                Config.ResourceOptimizations.SparseEncoding.DISABLED)
                        .build();
        Config.BundleConfig patched = config.toBuilder()
                .setOptimizations(
                        optimizations.toBuilder()
                                .setResourceOptimizations(newResourceOptimizations))
                .build();
        Files.write(Path.of(args[1]), patched.toByteArray());
        System.out.println("sparse_encoding: "
                + oldResourceOptimizations.getSparseEncoding()
                + " -> "
                + newResourceOptimizations.getSparseEncoding());
    }
}
