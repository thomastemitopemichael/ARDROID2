# Stage 4: CH32V extension

What works in this version
- Extension "CH32V (RISC-V + ch32fun)" (on by default) adds CH32V003 boards and the "CH32V C (ch32fun)" project type.
- Build: bundled RISC-V GCC (rv32ec_zicsr / ilp32e, C only) + ch32fun, one gcc call with LTO, then objcopy to .hex and .bin.
- Upload: through a WCH-LinkE. The real minichlink (ch32fun's programmer) is built for Android by the workflow
  "Build minichlink (Android ARM64)" with a static libusb and a small shim: Android gives apps a USB file descriptor
  instead of /dev/bus/usb, so the app starts minichlink with that descriptor (spawn_fd.cpp) and the shim makes libusb use it
  (env MINICHLINK_USB_FD). The flash is `-w <bin> 0x08000000 -b`.
- Extensions > CH32V > "Flash, read and terminal": flash the last build, read the flash (hex dump), reboot, halt, erase chip,
  and the printf terminal (minichlink -T; needs FUNCONF_USE_DEBUGPRINTF 1 in funconfig.h).

Order to try it
0. Run "Build minichlink (Android ARM64)" (about 10 minutes). Its artifacts include minichlink-usage.txt with minichlink's real options;
   if a flag in MinichlinkArgs (ch32v/Minichlink.kt) differs, fix it there. If the cross-compile step fails, its log shows the PC build command it reused.
1. Run the workflow "Build RISC-V (CH32V) Android Toolchain". It first runs ch32fun's own build with the Ubuntu compiler
   (a few minutes) to make the linker script, and stops there with a clear error if that fails. Then it builds GCC
   (about 1 to 2 hours), smoke-tests the PC-side compiler with the app's exact flags, and cross-builds for Android.
2. Run "Build APK" (it picks up the toolchain artifact; the APK grows by the compiler size).
3. Create a CH32V003 project, build, and look for "[IMG] Generated ...hex and ...bin".

Not verified (nothing here has run on CI or a phone yet)
- The ch32fun build flags in Ch32vBuilder.compileFlags follow ch32fun's usual conventions; the toolchain workflow's smoke test
  uses the same flags, so a mismatch shows up there first. If ch32fun changed layout, the first workflow step prints the tree.
- Running the bundled GCC through symlinks (the same trick as AVR/ESP32/SDCC): the Stage 0 test from the plan (symlink paths)
  is the first thing to check on the phone.

Not verified (no WCH-LinkE was available here)
- The USB shim assumes minichlink opens the LinkE through libusb_get_device_list / libusb_open (or open_device_with_vid_pid).
- Starting minichlink with the inherited USB descriptor, and the exact minichlink flags.

Not done
- An in-app source-level debugger for CH32V (minichlink has a GDB server; halt/reboot are exposed, step/breakpoints are not).

## Update: CH32V002 and more chips, examples, size report

- **Chips** (`compiler/Ch32vTargets.kt`): CH32V002, V003, V004-V007, V103, V203/V208, V303/V305/V307, X035. Each gets its own `-march/-mabi`, `-D` defines and `ld/<chip>.ld`. V30x use the hardware FPU (`rv32imafc/ilp32f`, a new multilib). Only V002/V003 were laid out with their exact pins and macros; the other families depend on what ch32fun generates and are untested.
- **Libc headers**: the bare-metal GCC has none, so `share/ch32fun/newlib-include` (from `libnewlib-dev`) is bundled and added with `-I`. This fixes `stdint.h`, `stdio.h`, `string.h` and similar "No such file" errors. ch32fun's `misc/libgcc.a` is no longer linked; the cross-built libgcc of the right multilib is used.
- **Linker scripts**: the toolchain workflow runs ch32fun's make once per chip. Only CH32V003 is fatal if missing; a warning names any chip without a script.
- **Examples**: 17 built-in C examples plus every example folder from ch32fun (`share/ch32fun/examples`), listed under "ch32fun examples".
- **Build output**: `.map` file, `[SIZE]` flash/RAM lines with warnings, and the 10 biggest symbols (`size` and `nm`).
- **Import**: a folder with `funconfig.h` or sources that include `ch32fun.h` opens as a CH32V project.
- **USB**: a WCH-LinkE (1A86:8010/8011/8012) is no longer listed as a CH340 serial adapter.
- **Extensions**: "Test RISC-V" (compiles for three architectures and links) and "Test minichlink".
