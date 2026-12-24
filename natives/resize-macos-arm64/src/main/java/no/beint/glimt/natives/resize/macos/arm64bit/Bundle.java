package no.beint.glimt.natives.resize.macos.arm64bit;
/** Bundled resize native resources for macos-arm64. */
public final class Bundle implements no.beint.glimt.spi.NativeBundle {
    /** Creates the service provider discovered by {@link java.util.ServiceLoader}. */
    public Bundle() {}
    /** {@inheritDoc} */
    public String codec() { return "resize"; }
    /** {@inheritDoc} */
    public String platform() { return "macos-arm64"; }
    /** {@inheritDoc} */
    public java.io.InputStream open(String filename) {
        return Bundle.class.getResourceAsStream("/no/beint/glimt/natives/resize/macos-arm64/" + filename);
    }
}
