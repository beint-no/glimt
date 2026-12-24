package no.beint.glimt.natives.extra.linux.x64bit.glibc;
/** Bundled extra native resources for linux-x64-glibc. */
public final class Bundle implements no.beint.glimt.spi.NativeBundle {
    /** Creates the service provider discovered by {@link java.util.ServiceLoader}. */
    public Bundle() {}
    /** {@inheritDoc} */
    public String codec() { return "extra"; }
    /** {@inheritDoc} */
    public String platform() { return "linux-x64-glibc"; }
    /** {@inheritDoc} */
    public java.io.InputStream open(String filename) {
        return Bundle.class.getResourceAsStream("/no/beint/glimt/natives/extra/linux-x64-glibc/" + filename);
    }
}
