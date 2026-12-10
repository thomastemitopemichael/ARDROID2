char buf[24];
int nums[4] = {10, 20, 30, 40};
const char* greet = "hi";
int counter = 255;;

int sum(int* a, int n) {
  int t = 0;
  for (int i = 0; i < n; i++) t += a[i];
  return t;
}

void setup() {
  Serial.begin(9600);
  snprintf(buf, sizeof(buf), "n=%d x=%04X", counter, counter);
  Serial.println(buf);
  Serial.println(counter, HEX);
  Serial.println(counter, BIN);
  printf("sum=%d len=%d %s\n", sum(nums, 4), strlen(buf), greet);
  char word[8] = "abc";
  word[1] = 'Z';
  Serial.println(word);
  char c = counter > 100 ? 'A' : 'B';
  Serial.print(c);
  Serial.println(F(" done"));
  nums[2] += 5;
  Serial.println(nums[2]);
}

void loop() {}
