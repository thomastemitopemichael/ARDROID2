void setup() {
  Serial.begin(9600);
  int a = 7; int b = -3;
  Serial.println(min(a, 4)); Serial.println(max(a, 40)); Serial.println(abs(b)); Serial.println(constrain(50, 0, 10)); Serial.println(constrain(-4, 0, 10));
  int i = 0;
  while (true) { i++; if (i > 3) { break; } }
  Serial.println(i);
  if (a == 1) { Serial.println("a"); } else if (a == 7) { Serial.println("seven"); } else { Serial.println("other"); }
}
void loop() {}
