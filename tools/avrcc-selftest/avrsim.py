import sys

def load_hex(path):
    mem = {}
    base = 0
    for line in open(path):
        line = line.strip()
        if not line.startswith(':'): continue
        n = int(line[1:3], 16); addr = int(line[3:7], 16); t = int(line[7:9], 16)
        data = bytes.fromhex(line[9:9+2*n])
        if t == 0:
            for i, b in enumerate(data): mem[base + addr + i] = b
        elif t == 4: base = int(line[9:13], 16) << 16
    size = max(mem) + 1
    fl = bytearray(b'\xff' * (size + (size & 1)))
    for a, b in mem.items(): fl[a] = b
    return [fl[i] | (fl[i+1] << 8) for i in range(0, len(fl), 2)]

class Sim:
    def __init__(self, flash, tick=3000):
        self.f = flash + [0xFFFF] * 4096
        self.d = bytearray(65536)
        self.pc = 0
        self.sreg = 0
        self.out = ''
        self.sp = 0
        self.portb_log = []
        self.tick = tick
        self.cycles = 0
        self.isr_count = 0
    # registers live at data[0..31]
    def r(self, i): return self.d[i]
    def setr(self, i, v): self.d[i] = v & 0xFF
    def flag(self, b): return (self.sreg >> b) & 1
    def setflag(self, b, v):
        if v: self.sreg |= (1 << b)
        else: self.sreg &= ~(1 << b)
    C, Z, N, V, S, H, T, I = range(8)
    def set_nzvs(self, res, v):
        self.setflag(self.N, (res >> 7) & 1); self.setflag(self.Z, (res & 0xFF) == 0)
        self.setflag(self.V, v); self.setflag(self.S, ((res >> 7) & 1) ^ v)
    def add(self, a, b, c):
        r = a + b + c
        res = r & 0xFF
        self.setflag(self.C, r > 0xFF)
        v = ((a ^ res) & (b ^ res) & 0x80) != 0
        self.set_nzvs(res, 1 if v else 0)
        return res
    def sub(self, a, b, c, keepz=False):
        r = a - b - c
        res = r & 0xFF
        self.setflag(self.C, r < 0)
        v = ((a ^ b) & (a ^ res) & 0x80) != 0
        z_old = self.flag(self.Z)
        self.set_nzvs(res, 1 if v else 0)
        if keepz: self.setflag(self.Z, (res == 0) and z_old)
        return res
    def push(self, v):
        self.d[self.sp] = v & 0xFF; self.sp = (self.sp - 1) & 0xFFFF
    def pop(self):
        self.sp = (self.sp + 1) & 0xFFFF; return self.d[self.sp]
    def ld(self, a):
        if a == 0xC0: return 0x20
        if a == 0x5F: return self.sreg
        if a == 0x5D: return self.sp & 0xFF
        if a == 0x5E: return (self.sp >> 8) & 0xFF
        return self.d[a]
    def st(self, a, v):
        v &= 0xFF
        if a == 0xC6: self.out += chr(v); return
        if a == 0x5F: self.sreg = v; return
        if a == 0x5D: self.sp = (self.sp & 0xFF00) | v; return
        if a == 0x5E: self.sp = (self.sp & 0x00FF) | (v << 8); return
        if a == 0x25: self.portb_log.append(v)
        self.d[a] = v
    def io_in(self, io): return self.ld(io + 0x20)
    def io_out(self, io, v): self.st(io + 0x20, v)
    def interrupt(self):
        # TIMER0_COMPA vector 14 (atmega328p): word address 28
        self.push(self.pc & 0xFF); self.push(self.pc >> 8)
        self.setflag(self.I, 0)
        self.pc = 28
        self.isr_count += 1
    def step(self):
        op = self.f[self.pc]; pc = self.pc; self.pc += 1
        self.cycles += 1
        if self.flag(self.I) and (self.d[0x6E] & 2) and self.cycles % self.tick == 0:
            self.pc = pc; self.interrupt(); return
        if op == 0x0000: return
        top6 = op & 0xFC00
        d5 = (op >> 4) & 0x1F
        r5 = (op & 0x0F) | ((op >> 5) & 0x10)
        if top6 == 0x0400: self.sub(self.r(d5), self.r(r5), self.flag(self.C), True); return        # CPC
        if top6 == 0x0800: self.setr(d5, self.sub(self.r(d5), self.r(r5), self.flag(self.C), True)); return  # SBC
        if top6 == 0x0C00: self.setr(d5, self.add(self.r(d5), self.r(r5), 0)); return
        if top6 == 0x1400: self.sub(self.r(d5), self.r(r5), 0); return                               # CP
        if top6 == 0x1800: self.setr(d5, self.sub(self.r(d5), self.r(r5), 0)); return
        if top6 == 0x1C00: self.setr(d5, self.add(self.r(d5), self.r(r5), self.flag(self.C))); return
        if top6 == 0x2000: res = self.r(d5) & self.r(r5); self.setr(d5, res); self.set_nzvs(res, 0); return
        if top6 == 0x2400: res = self.r(d5) ^ self.r(r5); self.setr(d5, res); self.set_nzvs(res, 0); return
        if top6 == 0x2800: res = self.r(d5) | self.r(r5); self.setr(d5, res); self.set_nzvs(res, 0); return
        if top6 == 0x2C00: self.setr(d5, self.r(r5)); return
        k8 = ((op >> 4) & 0xF0) | (op & 0x0F); d4 = 16 + ((op >> 4) & 0x0F)
        t = op & 0xF000
        if t == 0x3000: self.sub(self.r(d4), k8, 0); return
        if t == 0x5000: self.setr(d4, self.sub(self.r(d4), k8, 0)); return
        if t == 0xE000: self.setr(d4, k8); return
        if t == 0xC000:
            rel = op & 0xFFF
            if rel & 0x800: rel -= 0x1000
            self.pc = (self.pc + rel) & 0xFFFF; return
        if t == 0xD000:
            rel = op & 0xFFF
            if rel & 0x800: rel -= 0x1000
            self.push(self.pc & 0xFF); self.push(self.pc >> 8); self.pc = (self.pc + rel) & 0xFFFF; return
        zreg = self.r(30) | (self.r(31) << 8)
        if (op & 0xFE0F) == 0x8000: self.setr(d5, self.ld(zreg)); return                              # LD Rd,Z
        if (op & 0xFE0F) == 0x8200: self.st(zreg, self.r(d5)); return                                 # ST Z,Rr
        if (op & 0xFE0F) == 0x9001:                                                                   # LD Rd,Z+
            v = self.ld(zreg); z2 = (zreg + 1) & 0xFFFF; self.setr(30, z2 & 0xFF); self.setr(31, z2 >> 8); self.setr(d5, v); return
        if (op & 0xFE0F) == 0x9201:                                                                   # ST Z+,Rr
            self.st(zreg, self.r(d5)); z2 = (zreg + 1) & 0xFFFF; self.setr(30, z2 & 0xFF); self.setr(31, z2 >> 8); return
        if (op & 0xFE0F) == 0x9000: self.setr(d5, self.ld(self.f[self.pc])); self.pc += 1; return   # LDS
        if (op & 0xFE0F) == 0x9200: self.st(self.f[self.pc], self.r(d5)); self.pc += 1; return        # STS
        if (op & 0xFE0F) == 0x920F: self.push(self.r(d5)); return
        if (op & 0xFE0F) == 0x900F: self.setr(d5, self.pop()); return
        if (op & 0xFE0F) == 0x9400: res = (~self.r(d5)) & 0xFF; self.setr(d5, res); self.set_nzvs(res, 0); self.setflag(self.C, 1); return
        if (op & 0xFE0F) == 0x9403: res = (self.r(d5) + 1) & 0xFF; self.setr(d5, res); self.set_nzvs(res, res == 0x80); return
        if (op & 0xFE0F) == 0x940A: res = (self.r(d5) - 1) & 0xFF; self.setr(d5, res); self.set_nzvs(res, res == 0x7F); return
        if (op & 0xFE0F) == 0x9406:
            v = self.r(d5); self.setflag(self.C, v & 1); res = v >> 1; self.setr(d5, res); self.set_nzvs(res, self.flag(self.N) ^ self.flag(self.C)); return
        if (op & 0xFE0F) == 0x9407:
            v = self.r(d5); c = self.flag(self.C); self.setflag(self.C, v & 1); res = (v >> 1) | (c << 7); self.setr(d5, res)
            self.set_nzvs(res, ((res >> 7) & 1) ^ self.flag(self.C)); return
        if (op & 0xFE0E) == 0x940C: self.pc = self.f[self.pc]; return                                   # JMP
        if (op & 0xFE0E) == 0x940E:                                                                     # CALL
            ret = self.pc + 1; self.push(ret & 0xFF); self.push(ret >> 8); self.pc = self.f[self.pc]; return
        if op == 0x9508:
            hi = self.pop(); lo = self.pop(); self.pc = (hi << 8) | lo; return
        if op == 0x9518:
            hi = self.pop(); lo = self.pop(); self.pc = (hi << 8) | lo; self.setflag(self.I, 1); return
        if op == 0x94F8: self.setflag(self.I, 0); return
        if op == 0x9478: self.setflag(self.I, 1); return
        if (op & 0xFF00) in (0x9600, 0x9700):
            d = 24 + 2 * ((op >> 4) & 3); k = ((op >> 2) & 0x30) | (op & 0x0F)
            val = self.r(d) | (self.r(d + 1) << 8)
            if (op & 0xFF00) == 0x9600: res = (val + k) & 0xFFFF; self.setflag(self.C, (val + k) > 0xFFFF)
            else: res = (val - k) & 0xFFFF; self.setflag(self.C, k > val)
            self.setr(d, res & 0xFF); self.setr(d + 1, res >> 8)
            self.setflag(self.Z, res == 0); self.setflag(self.N, (res >> 15) & 1); return
        if (op & 0xFF00) in (0x9800, 0x9A00):
            io = (op >> 3) & 0x1F; b = op & 7
            v = self.io_in(io)
            v = (v | (1 << b)) if (op & 0xFF00) == 0x9A00 else (v & ~(1 << b))
            self.io_out(io, v); return
        if (op & 0xF800) == 0xB000: io = ((op >> 5) & 0x30) | (op & 0x0F); self.setr(d5, self.io_in(io)); return
        if (op & 0xF800) == 0xB800: io = ((op >> 5) & 0x30) | (op & 0x0F); self.io_out(io, self.r(d5)); return
        if top6 in (0xF000, 0xF400):
            rel = (op >> 3) & 0x7F
            if rel & 0x40: rel -= 0x80
            bit = op & 7
            cond = self.flag(bit)
            if (top6 == 0xF000 and cond) or (top6 == 0xF400 and not cond): self.pc += rel
            return
        if (op & 0xFE08) == 0xFE00:
            if (self.r(d5) >> (op & 7)) & 1: self.pc += 2 if self.is32(self.f[self.pc]) else 1
            return
        raise Exception("unimplemented opcode %04X at %04X" % (op, pc))
    def is32(self, op):
        return (op & 0xFE0E) in (0x940C, 0x940E) or (op & 0xFE0F) in (0x9000, 0x9200)

def run(path, steps=400000, tick=3000):
    s = Sim(load_hex(path), tick)
    try:
        for _ in range(steps): s.step()
    except Exception as e:
        s.out += "\n[SIM ERROR] %s" % e
    return s

if __name__ == '__main__':
    s = run(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 400000)
    print(s.out)
