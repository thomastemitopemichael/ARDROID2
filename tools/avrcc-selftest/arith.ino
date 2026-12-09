void setup() {
  Serial.begin(9600);
  int a = 7; int b = 3;
  Serial.println(a * b);
  Serial.println(a / b);
  Serial.println(a % b);
  Serial.println(a << 2);
  Serial.println(100 >> 3);
  Serial.println(a > b);
  Serial.println(a >= 7);
  Serial.println(a <= 6);
  Serial.println(a < b ? 1 : 2);
  Serial.println(-5);
  Serial.println(12345);
  int s = 0;
  for (int i = 0; i < 10; i++) { if (i == 3) continue; if (i == 8) break; s += i; }
  Serial.println(s);
  int k = 0;
  do { k++; } while (k < 5);
  Serial.println(k);
  switch (b) { case 1: Serial.println("one"); break; case 3: Serial.println("three"); break; default: Serial.println("other"); }
  switch (9) { case 1: Serial.println("one"); default: Serial.println("dflt"); }
  int c = 5; c *= 3; c -= 1; c <<= 1;
  Serial.println(c);
  Serial.println(f(4, 5));
  Serial.println(a > 3 && b < 5);
  Serial.println(a > 9 || b == 3);
  Serial.println('A');
  Serial.write('B');
  Serial.println();
  Serial.println(a == 7 ? "yes" : "no");
  Serial.println((uint8_t)300);
}
int f(int x, int y) { return x * y + g(x); }
int g(int z) { return z + 1; }
void loop() {}
