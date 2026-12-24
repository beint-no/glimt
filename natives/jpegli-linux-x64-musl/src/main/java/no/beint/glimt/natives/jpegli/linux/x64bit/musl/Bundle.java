package no.beint.glimt.natives.jpegli.linux.x64bit.musl;
/** Bundled jpegli native resources for linux-x64-musl. */
public final class Bundle implements no.beint.glimt.spi.NativeBundle {
    /** Creates the service provider discovered by {@link java.util.ServiceLoader}. */
    public Bundle() {}
    /** {@inheritDoc} */
    public String codec() { return "jpegli"; }
    /** {@inheritDoc} */
    public String platform() { return "linux-x64-musl"; }
    /** {@inheritDoc} */
    public java.io.InputStream open(String filename) {
        return Bundle.class.getResourceAsStream("/no/beint/glimt/natives/jpegli/linux-x64-musl/" + filename);
    }
}
