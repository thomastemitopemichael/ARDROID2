# Stage 2: hex and memory extension

Open: Extensions > STM8 > "Hex and memory tools".

- Hex tab: image A (from last build, .hex/.ihx/.bin file, or read from the chip). Tap a byte to edit, undo/revert, go to, find, save as .hex/.bin.
- Compare tab: image A vs image B, byte ranges that differ, "Verify chip against last build".
- Chip tab: read flash/EEPROM, write A to flash (only changed blocks, verified), option-bytes editor with warnings (read-out protection, UBC, watchdogs, EXTCLK).
- Size tab: flash/RAM use from the .hex and the SDCC .map, memory areas, biggest symbols (approximate).

Chip access goes through Stm8Session: on failure it reconnects from scratch (like pressing Upload again), up to 3 attempts,
the last at SWIM low speed, and always releases the chip (CPU stall cleared, reset line released, SWIM exited).

Tests: app/src/test/.../Stage2PureTest.kt (pure logic). tools/swim-sim holds a fake ST-Link + STM8 used to test the flash and
option-byte sequences and the retry logic without hardware (needs the Android USB stubs in that folder; not part of the Gradle build).
Not verified on real hardware: option-byte bit meanings follow the STM8S003/S103 datasheet from memory of its table; check yours.
