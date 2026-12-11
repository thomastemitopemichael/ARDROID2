package com.example.ardroid.examples

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily

/** Small sketches that ship with the app so a freshly installed board already has something to try. */
object BuiltInExamples {

    private fun led(board: BoardSpec?): String = when (board?.family) {
        PlatformFamily.ESP32 -> "2"
        else -> "LED_BUILTIN"
    }

    /** C examples for the STM8 extension (SDCC, no Arduino core). */
    fun stm8(): List<ExampleSketch> = listOf(
        ExampleSketch("STM8 (SDCC)", "Blink_PB5", """
            |// Blinks the LED on PB5 (active low on most STM8S103F3 / STM8S003F3 breakout boards).
            |#include <stdint.h>
            |
            |#define CLK_CKDIVR (*(volatile uint8_t *)0x50C6)
            |#define PB_ODR     (*(volatile uint8_t *)0x5005)
            |#define PB_DDR     (*(volatile uint8_t *)0x5007)
            |#define PB_CR1     (*(volatile uint8_t *)0x5008)
            |
            |static void delay(volatile uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |
            |void main(void) {
            |    CLK_CKDIVR = 0x00;
            |    PB_DDR |= (1 << 5);
            |    PB_CR1 |= (1 << 5);
            |    while (1) {
            |        PB_ODR ^= (1 << 5);
            |        delay(500);
            |    }
            |}
        """.trimMargin()),
    )

    fun basics(board: BoardSpec?): List<ExampleSketch> {
        val led = led(board)
        return listOf(
            ExampleSketch("01.Basics", "Blink", """
                |// Blink: turns the on-board LED on for one second, then off for one second.
                |#define LED_PIN $led
                |
                |void setup() {
                |  pinMode(LED_PIN, OUTPUT);
                |}
                |
                |void loop() {
                |  digitalWrite(LED_PIN, HIGH);
                |  delay(1000);
                |  digitalWrite(LED_PIN, LOW);
                |  delay(1000);
                |}
            """.trimMargin()),
            ExampleSketch("01.Basics", "BlinkWithoutDelay", """
                |// Blinks the LED with millis() so the sketch can do other work meanwhile.
                |#define LED_PIN $led
                |const long interval = 1000;
                |unsigned long previousMillis = 0;
                |int ledState = LOW;
                |
                |void setup() {
                |  pinMode(LED_PIN, OUTPUT);
                |}
                |
                |void loop() {
                |  unsigned long currentMillis = millis();
                |  if (currentMillis - previousMillis >= interval) {
                |    previousMillis = currentMillis;
                |    ledState = (ledState == LOW) ? HIGH : LOW;
                |    digitalWrite(LED_PIN, ledState);
                |  }
                |}
            """.trimMargin()),
            ExampleSketch("01.Basics", "HelloSerial", """
                |// Prints a counter once per second. Open the Serial tab at 9600 baud.
                |int counter = 0;
                |
                |void setup() {
                |  Serial.begin(9600);
                |  Serial.println("Hello from ARDROID!");
                |}
                |
                |void loop() {
                |  Serial.print("count = ");
                |  Serial.println(counter);
                |  counter++;
                |  delay(1000);
                |}
            """.trimMargin()),
            ExampleSketch("01.Basics", "Fade", """
                |// Fades an LED on a PWM pin up and down.
                |int led = 9;
                |int brightness = 0;
                |int fadeAmount = 5;
                |
                |void setup() {
                |  pinMode(led, OUTPUT);
                |}
                |
                |void loop() {
                |  analogWrite(led, brightness);
                |  brightness = brightness + fadeAmount;
                |  if (brightness <= 0 || brightness >= 255) {
                |    fadeAmount = -fadeAmount;
                |  }
                |  delay(30);
                |}
            """.trimMargin()),
        )
    }

    fun io(board: BoardSpec?): List<ExampleSketch> {
        val led = led(board)
        return listOf(
            ExampleSketch("02.Digital & Analog", "Button", """
                |// Lights the LED while the button on pin 2 is pressed (wire the button to GND).
                |const int buttonPin = 2;
                |#define LED_PIN $led
                |
                |void setup() {
                |  pinMode(LED_PIN, OUTPUT);
                |  pinMode(buttonPin, INPUT_PULLUP);
                |}
                |
                |void loop() {
                |  int pressed = (digitalRead(buttonPin) == LOW);
                |  digitalWrite(LED_PIN, pressed ? HIGH : LOW);
                |}
            """.trimMargin()),
            ExampleSketch("02.Digital & Analog", "AnalogReadSerial", """
                |// Reads analog pin A0 and prints the value.
                |void setup() {
                |  Serial.begin(9600);
                |}
                |
                |void loop() {
                |  int sensorValue = analogRead(A0);
                |  Serial.println(sensorValue);
                |  delay(100);
                |}
            """.trimMargin()),
        )
    }

    fun communication(board: BoardSpec?): List<ExampleSketch> = listOf(
        ExampleSketch("03.Communication", "SerialEcho", """
            |// Sends back every byte it receives. Type in the Serial tab.
            |void setup() {
            |  Serial.begin(9600);
            |  Serial.println("Type something...");
            |}
            |
            |void loop() {
            |  while (Serial.available() > 0) {
            |    int b = Serial.read();
            |    Serial.write(b);
            |  }
            |}
        """.trimMargin()),
        ExampleSketch("03.Communication", "SerialPrintf", """
            |// Formatted output. Serial.printf exists on ESP32/RP2040 cores; the sketch uses snprintf so it
            |// also works on AVR boards.
            |#include <stdio.h>
            |
            |void setup() {
            |  Serial.begin(9600);
            |}
            |
            |void loop() {
            |  char line[48];
            |  snprintf(line, sizeof(line), "uptime=%lu ms  pin13=%d", millis(), digitalRead(13));
            |  Serial.println(line);
            |  delay(1000);
            |}
        """.trimMargin()),
    )

    fun esp32(board: BoardSpec?): List<ExampleSketch> = listOf(
        ExampleSketch("ESP32 built-in", "ChipInfo", """
            |#include <Arduino.h>
            |
            |void setup() {
            |  Serial.begin(115200);
            |  delay(500);
            |  Serial.printf("Chip: %s rev %d, %d core(s), %lu MHz\n",
            |                ESP.getChipModel(), ESP.getChipRevision(), ESP.getChipCores(), (unsigned long)ESP.getCpuFreqMHz());
            |  Serial.printf("Flash: %lu bytes, free heap: %lu bytes\n",
            |                (unsigned long)ESP.getFlashChipSize(), (unsigned long)ESP.getFreeHeap());
            |}
            |
            |void loop() {
            |  delay(1000);
            |}
        """.trimMargin()),
        ExampleSketch("ESP32 built-in", "WiFiScan", """
            |#include <WiFi.h>
            |
            |void setup() {
            |  Serial.begin(115200);
            |  WiFi.mode(WIFI_STA);
            |  WiFi.disconnect();
            |  delay(100);
            |}
            |
            |void loop() {
            |  Serial.println("Scanning...");
            |  int n = WiFi.scanNetworks();
            |  for (int i = 0; i < n; i++) {
            |    Serial.printf("%2d: %s (%d dBm)\n", i + 1, WiFi.SSID(i).c_str(), WiFi.RSSI(i));
            |  }
            |  delay(5000);
            |}
        """.trimMargin()),
        ExampleSketch("ESP32 built-in", "TouchRead", """
            |void setup() {
            |  Serial.begin(115200);
            |}
            |
            |void loop() {
            |  Serial.println(touchRead(T0));
            |  delay(500);
            |}
        """.trimMargin()),
    )
}
