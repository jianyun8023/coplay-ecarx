fn main() {
    let source = std::path::PathBuf::from(
        std::env::var_os("CARGO_MANIFEST_DIR").expect("Cargo must set CARGO_MANIFEST_DIR"),
    )
    .join("../../shared/src/main/jni");
    println!(
        "cargo:rerun-if-changed={}",
        source.join("speex_echo.c").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        source.join("speex_echo.h").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        source.join("speexdsp").display()
    );
    let mut build = cc::Build::new();
    build
        .include(source.join("speexdsp"))
        .include(source.join("speexdsp/include"))
        .define("FLOATING_POINT", None)
        .define("USE_KISS_FFT", None)
        .define("EXPORT", Some(""))
        .opt_level(2)
        .warnings(false)
        .file(source.join("speex_echo.c"));
    for name in [
        "mdf",
        "preprocess",
        "fftwrap",
        "kiss_fft",
        "kiss_fftr",
        "filterbank",
    ] {
        build.file(source.join(format!("speexdsp/{name}.c")));
    }
    build.compile("coplay_speex");
}
