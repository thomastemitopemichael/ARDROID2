# Building SDCC (STM8) for Android arm64

This documents how ARDROID gets its STM8 compiler. The workflow
`.github/workflows/build-sdcc-android-toolchain.yml` (run manually via "Run workflow") builds SDCC 4.4.0 for
Android arm64 and uploads the artifact `sdcc-aarch64-linux-android`
(`ardroid-sdcc-android-arm64.tar.xz`). `build-apk.yml` then downloads the artifact from the latest successful run
and bundles it into the APK. If you change the SDCC workflow, re-run it **before** building the APK.

## Why two builds

| Stage | Runs on | Produces |
|---|---|---|
| 1. Native build | the CI machine (x86_64) | the STM8 headers and libraries (`share/sdcc/lib/stm8`, `share/sdcc/include`). They are plain data (the device libraries are compiled by the native `sdcc`). |
| 2. Cross build | CI machine, Android NDK 27.3.13750724, API 24, target `aarch64-linux-android` | the compiler programs that run on the tablet |

The Android programs cannot be executed on the CI machine, so the device libraries are **not** rebuilt in stage 2.
`make -k ... || true` keeps going past that stage. The errors it prints are expected and harmless:
`-std=c23 unrecognized`, `Error 126`, `ELF...: not found`.

## Steps in the workflow

1. **Dependencies:** `build-essential bison flex texinfo curl bzip2 xz-utils zlib1g-dev libboost-dev gawk`.
2. **Source:** `sdcc-src-4.4.0.tar.bz2` from SourceForge.
3. **Native build:** `configure --prefix=/tmp/sdcc-host` with every port disabled except STM8
   (`--disable-mcs51-port ... --disable-ucsim --disable-doc`), then `make` and `make install`.
4. **Cross build:**
   - Install the NDK with `sdkmanager "ndk;27.3.13750724"`.
   - `CC`/`CXX` = `aarch64-linux-android24-clang(++)`, `AR`, `RANLIB`, `STRIP` = the NDK `llvm-*` tools.
   - `CC_FOR_BUILD=gcc CXX_FOR_BUILD=g++`, so build-time helper programs run on the CI machine.
   - Boost is header-only and the NDK has none, so copy the host's `/usr/include/boost` to `/tmp/boost-inc` and
     add `-I/tmp/boost-inc`.
   - `CFLAGS="-O2 -fPIE"` and `LDFLAGS="-pie -static-libstdc++ -Wl,-z,max-page-size=16384"`. Android needs
     position-independent executables, and the 16 KB page size keeps the binaries valid on newer devices.
   - `configure --build=x86_64-linux-gnu --host=aarch64-linux-android --prefix=/tmp/sdcc-android` with the same
     disabled ports as stage 1, then `make -k -j$(nproc) || true`.
5. **Verify and package.** The key point is that `bin/sdcc` and `bin/sdcpp` in the build tree are small **wrapper
   scripts** (about 120 bytes), not the programs. Package the real binaries:

   | Name in the package | File in the build tree |
   |---|---|
   | `sdcc` | `src/sdcc` |
   | `sdcpp` | `support/cpp/gcc/cpp` |
   | `sdasstm8` | `bin/sdasstm8` |
   | `sdldstm8` | `bin/sdldstm8` |

   `sdcpp` is only the GCC driver. It runs `cc1` from `libexec/sdcc/<triple>/<version>/cc1` relative to the
   install prefix, so the workflow also installs the preprocessor into a scratch `DESTDIR`
   (`make -C support/cpp DESTDIR=/tmp/cppinst install`) and packages that `cc1` at the same relative path. The APK
   workflow looks for it with `find "$T/libexec/sdcc" -name cc1`.

   Each one is stripped with `llvm-strip` and checked: it must be an ELF file, AArch64, use the interpreter
   `/system/bin/linker64`, and be of type `DYN` (position-independent). The package layout is `sdcc/bin/*` plus
   `sdcc/share/sdcc` (from the native build), and the job fails if `share/sdcc/lib/stm8` or `include` is missing.
6. **Upload** `ardroid-sdcc-android-arm64.tar.xz` as the artifact `sdcc-aarch64-linux-android`.

Result of the successful run (stripped sizes): `sdcc` 3.9 MB, `sdcpp` 1.5 MB, `sdasstm8` 108 KB,
`sdldstm8` 216 KB. The archive is about 2 MB.

## How the APK uses it (`build-apk.yml`)

- Downloads the artifact of the latest successful SDCC run (`gh run download ... -n sdcc-aarch64-linux-android`).
- Copies each program into `jniLibs/arm64-v8a/libsdcc_<name>.so`. Android only runs executables from the native
  library directory.
- Writes `assets/sdcc-map.txt` (`bin/<name> libsdcc_<name>.so`) and zips `share/` into `assets/sdcc-data.zip`.
- At first use, `BundledToolchain.installSdcc()` unpacks the data and symlinks `bin/<name>` to the native library,
  so SDCC finds `../share/sdcc` relative to its own path.

## Troubleshooting

- **`llvm-strip: ... not a valid object file`:** a wrapper script was packaged instead of the real binary.
  Use the paths in the table above.
- **APK build says `SDCC package has no cc1`:** the SDCC artifact is from an older run; re-run the SDCC workflow.
- **Missing STM8 libraries:** check the native build; the `lib/stm8` folder must exist after `make install`.
- **App says the toolchain is missing:** re-run this workflow so the artifact exists, then rebuild the APK.
- **Changing the SDCC version:** edit `SDCC_V` in the workflow. The paths above come from SDCC 4.4.0 and
  should be rechecked.
