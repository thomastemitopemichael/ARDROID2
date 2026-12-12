# Stage 3: STM8 debugger (first version)

Screen: Extensions > STM8 > **Debugger**. Connect, then Run / Halt / Step, registers, a memory window with byte editing,
and two hardware breakpoints (address, or a function name from the project's .map file).

How it works (debug module over SWIM; same registers OpenOCD's STM8 target uses)
- Halt: set STALL (DM_CSR2 0x7F99 bit 3). Run: FLUSH, clear STALL, SWBRK. Step: STE (DM_CSR1 0x7F98 bit 6) then run, wait for STALL.
- Registers are read from 0x7F00..0x7F0A while the core is stalled.
- Breakpoints: 24-bit addresses in DM_BK1RE.. / DM_BK2RE.. (0x7F90, 0x7F93), 0xFFFFFF = unused, DM_CR1 = 0x28 (execute match).
- Resuming at an address that has a breakpoint steps one instruction first, so it does not stop again at once.
- Leaving the screen or tapping Disconnect removes the breakpoints and lets the chip run.

Tested only against the simulator in tools/swim-sim (DebugSimTest, 8 tests) and SymbolTableTest. NOT yet verified on a real STM8S003:
the breakpoint-hit flags, CR1 value and the stall behaviour after a step are the first things to check. Source-line
debugging (OpenOCD / stm8-gdb) is not part of this version.
