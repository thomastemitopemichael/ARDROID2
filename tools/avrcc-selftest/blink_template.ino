const uint8_t STATUS_LED = LED_BUILTIN;
unsigned long lastToggleMs = 0;
bool ledState = false;

void printHeartbeat(bool state);

void setup() {
    pinMode(STATUS_LED, OUTPUT);
    Serial.begin(115200);
    Serial.println("ARDROID AVR firmware initialized");
}

void loop() {
    unsigned long now = millis();
    if (now - lastToggleMs >= 500) {
        lastToggleMs = now;
        ledState = !ledState;
        digitalWrite(STATUS_LED, ledState ? HIGH : LOW);
        printHeartbeat(ledState);
    }
}

void printHeartbeat(bool state) {
    Serial.print("LED=");
    Serial.println(state ? "HIGH" : "LOW");
}
