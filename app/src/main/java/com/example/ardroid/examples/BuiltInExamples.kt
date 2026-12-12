package com.example.ardroid.examples

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily

/** Small sketches that ship with the app so a freshly installed board already has something to try. */
object BuiltInExamples {

    private fun led(board: BoardSpec?): String = when (board?.family) {
        PlatformFamily.ESP32 -> "2"
        else -> "LED_BUILTIN"
    }

    /** C examples for the CH32V extension (ch32fun; each project also needs the funconfig.h from a new CH32V project). */
    fun ch32v(): List<ExampleSketch> = listOf(
        ExampleSketch("01.Basics", "Blink_PD6", """
            |// Blinks an LED on PD6. Change the pin to match your board.
            |#include "ch32fun.h"
            |
            |int main() {
            |    SystemInit();
            |    funGpioInitAll();
            |    funPinMode(PD6, GPIO_Speed_10MHz | GPIO_CNF_OUT_PP);
            |    while (1) {
            |        funDigitalWrite(PD6, FUN_HIGH);
            |        Delay_Ms(250);
            |        funDigitalWrite(PD6, FUN_LOW);
            |        Delay_Ms(250);
            |    }
            |}
        """.trimMargin()),
    )

    /** C examples for the STM8 extension (SDCC, no Arduino core). */
    fun stm8(): List<ExampleSketch> = listOf(
        ExampleSketch("01.Basics", "Blink_PB5", """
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
        ExampleSketch("01.Basics", "Button_LED", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PB_ODR REG8(0x5005)
            |#define PB_DDR REG8(0x5007)
            |#define PB_CR1 REG8(0x5008)
            |#define PC_IDR REG8(0x500B)
            |#define PC_DDR REG8(0x500C)
            |#define PC_CR1 REG8(0x500D)
            |
            |// Button between PC3 and GND (internal pull-up). The LED on PB5 is active low and lights while the button is held.
            |void main(void) {
            |    CLK_CKDIVR = 0x00;                       // 16 MHz
            |    PB_DDR |= (1 << 5);
            |    PB_CR1 |= (1 << 5);
            |    PC_DDR &= ~(1 << 3);                     // PC3 input
            |    PC_CR1 |= (1 << 3);                      // with pull-up
            |    while (1) {
            |        if (PC_IDR & (1 << 3)) PB_ODR |= (1 << 5);     // released: LED off
            |        else                   PB_ODR &= ~(1 << 5);    // pressed: LED on
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("01.Basics", "Blink_Millis_TIM4", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PB_ODR REG8(0x5005)
            |#define PB_DDR REG8(0x5007)
            |#define PB_CR1 REG8(0x5008)
            |#define TIM4_CR1  REG8(0x5340)
            |#define TIM4_IER  REG8(0x5343)
            |#define TIM4_SR   REG8(0x5344)
            |#define TIM4_PSCR REG8(0x5347)
            |#define TIM4_ARR  REG8(0x5348)
            |
            |static volatile uint32_t ms_ticks;
            |
            |// TIM4 update interrupt (IRQ 23) fires every millisecond.
            |void tim4_isr(void) __interrupt(23) {
            |    TIM4_SR &= ~0x01;
            |    ms_ticks++;
            |}
            |
            |static uint32_t millis(void) {
            |    uint32_t m;
            |    __asm__("sim");                          // the 32-bit counter is read in several steps
            |    m = ms_ticks;
            |    __asm__("rim");
            |    return m;
            |}
            |
            |static void timer_init(void) {
            |    TIM4_PSCR = 7;                           // 16 MHz / 128 = 125 kHz
            |    TIM4_ARR = 124;                          // 125 counts = 1 ms
            |    TIM4_IER = 0x01;                         // update interrupt
            |    TIM4_CR1 = 0x01;                         // start
            |    __asm__("rim");                          // enable interrupts
            |}
            |
            |// Blinks PB5 every 500 ms without blocking, like Arduino's BlinkWithoutDelay.
            |void main(void) {
            |    uint32_t last = 0;
            |    CLK_CKDIVR = 0x00;
            |    PB_DDR |= (1 << 5);
            |    PB_CR1 |= (1 << 5);
            |    timer_init();
            |    while (1) {
            |        if (millis() - last >= 500) {
            |            last += 500;
            |            PB_ODR ^= (1 << 5);
            |        }
            |        // other work can run here
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("02.Analog", "PWM_Fade", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define TIM2_CR1   REG8(0x5300)
            |#define TIM2_CCMR1 REG8(0x5307)
            |#define TIM2_CCER1 REG8(0x530A)
            |#define TIM2_PSCR  REG8(0x530E)
            |#define TIM2_ARRH  REG8(0x530F)
            |#define TIM2_ARRL  REG8(0x5310)
            |#define TIM2_CCR1H REG8(0x5311)
            |#define TIM2_CCR1L REG8(0x5312)
            |
            |// PWM on PD4 (TIM2_CH1), 10-bit resolution, about 15.6 kHz at 16 MHz.
            |static void pwm_init(void) {
            |    PD_DDR |= (1 << 4);
            |    PD_CR1 |= (1 << 4);
            |    TIM2_PSCR = 0;                           // no prescaler
            |    TIM2_ARRH = 0x03; TIM2_ARRL = 0xFF;      // period = 1024 counts
            |    TIM2_CCR1H = 0; TIM2_CCR1L = 0;
            |    TIM2_CCMR1 = 0x68;                       // PWM mode 1 + preload
            |    TIM2_CCER1 = 0x01;                       // enable channel 1 output
            |    TIM2_CR1 = 0x01;                         // start counter
            |}
            |
            |static void pwm_write(uint16_t duty) {       // duty 0..1023
            |    TIM2_CCR1H = duty >> 8;                  // high byte first
            |    TIM2_CCR1L = duty & 0xFF;
            |}
            |
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |
            |// Fades an LED on PD4 (through a resistor) up and down with hardware PWM.
            |void main(void) {
            |    uint16_t duty = 0;
            |    int8_t dir = 1;
            |    CLK_CKDIVR = 0x00;
            |    pwm_init();
            |    while (1) {
            |        pwm_write(duty);
            |        if (dir > 0) { if (duty >= 1023) dir = -1; else duty++; }
            |        else         { if (duty == 0)    dir = 1;  else duty--; }
            |        delay_ms(2);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("02.Analog", "AnalogRead_Serial", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define ADC_CSR  REG8(0x5400)
            |#define ADC_CR1  REG8(0x5401)
            |#define ADC_CR2  REG8(0x5402)
            |#define ADC_DRH  REG8(0x5404)
            |#define ADC_DRL  REG8(0x5405)
            |#define ADC_TDRL REG8(0x5407)
            |
            |// Reads one 10-bit sample (0..1023). `channel` is the AINx number: AIN3 = PD2, AIN4 = PD3, AIN5 = PD5, AIN6 = PD6.
            |static uint16_t adc_read(uint8_t channel) {
            |    uint16_t v;
            |    ADC_CSR = channel;
            |    ADC_CR2 = 0x08;                          // right-aligned result
            |    ADC_CR1 = 0x30 | 0x01;                   // ADC clock = fmaster / 6, ADON (wakes the ADC)
            |    for (volatile uint8_t i = 0; i < 20; i++) { }   // wake-up time
            |    ADC_CR1 |= 0x01;                         // second write starts a conversion
            |    while (!(ADC_CSR & 0x80)) { }            // wait for EOC
            |    v = ADC_DRL;                             // right-aligned: read DRL first
            |    v |= (uint16_t)ADC_DRH << 8;
            |    ADC_CSR &= ~0x80;                        // clear EOC
            |    return v;
            |}
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |
            |// Reads a potentiometer on PD3 (AIN4) and prints the value over UART1 at 9600 baud (TX = PD5).
            |void main(void) {
            |    CLK_CKDIVR = 0x00;
            |    ADC_TDRL |= (1 << 4);                    // disable the digital input on AIN4 (PD3)
            |    uart_init(9600);
            |    uart_puts("AnalogRead on PD3\r\n");
            |    while (1) {
            |        uint16_t v = adc_read(4);
            |        uart_puts("A4 = ");
            |        uart_print_u16(v);
            |        uart_puts("\r\n");
            |        delay_ms(250);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("02.Analog", "Analog_Dimmer", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define ADC_CSR  REG8(0x5400)
            |#define ADC_CR1  REG8(0x5401)
            |#define ADC_CR2  REG8(0x5402)
            |#define ADC_DRH  REG8(0x5404)
            |#define ADC_DRL  REG8(0x5405)
            |#define ADC_TDRL REG8(0x5407)
            |
            |// Reads one 10-bit sample (0..1023). `channel` is the AINx number: AIN3 = PD2, AIN4 = PD3, AIN5 = PD5, AIN6 = PD6.
            |static uint16_t adc_read(uint8_t channel) {
            |    uint16_t v;
            |    ADC_CSR = channel;
            |    ADC_CR2 = 0x08;                          // right-aligned result
            |    ADC_CR1 = 0x30 | 0x01;                   // ADC clock = fmaster / 6, ADON (wakes the ADC)
            |    for (volatile uint8_t i = 0; i < 20; i++) { }   // wake-up time
            |    ADC_CR1 |= 0x01;                         // second write starts a conversion
            |    while (!(ADC_CSR & 0x80)) { }            // wait for EOC
            |    v = ADC_DRL;                             // right-aligned: read DRL first
            |    v |= (uint16_t)ADC_DRH << 8;
            |    ADC_CSR &= ~0x80;                        // clear EOC
            |    return v;
            |}
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define TIM2_CR1   REG8(0x5300)
            |#define TIM2_CCMR1 REG8(0x5307)
            |#define TIM2_CCER1 REG8(0x530A)
            |#define TIM2_PSCR  REG8(0x530E)
            |#define TIM2_ARRH  REG8(0x530F)
            |#define TIM2_ARRL  REG8(0x5310)
            |#define TIM2_CCR1H REG8(0x5311)
            |#define TIM2_CCR1L REG8(0x5312)
            |
            |// PWM on PD4 (TIM2_CH1), 10-bit resolution, about 15.6 kHz at 16 MHz.
            |static void pwm_init(void) {
            |    PD_DDR |= (1 << 4);
            |    PD_CR1 |= (1 << 4);
            |    TIM2_PSCR = 0;                           // no prescaler
            |    TIM2_ARRH = 0x03; TIM2_ARRL = 0xFF;      // period = 1024 counts
            |    TIM2_CCR1H = 0; TIM2_CCR1L = 0;
            |    TIM2_CCMR1 = 0x68;                       // PWM mode 1 + preload
            |    TIM2_CCER1 = 0x01;                       // enable channel 1 output
            |    TIM2_CR1 = 0x01;                         // start counter
            |}
            |
            |static void pwm_write(uint16_t duty) {       // duty 0..1023
            |    TIM2_CCR1H = duty >> 8;                  // high byte first
            |    TIM2_CCR1L = duty & 0xFF;
            |}
            |
            |// A potentiometer on PD3 (AIN4) controls the brightness of an LED on PD4 (PWM).
            |void main(void) {
            |    CLK_CKDIVR = 0x00;
            |    ADC_TDRL |= (1 << 4);
            |    pwm_init();
            |    while (1) {
            |        pwm_write(adc_read(4));              // 0..1023 maps straight onto the 10-bit PWM
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("03.Serial", "Serial_Hello", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |
            |// Prints a counter over UART1 (TX = PD5) at 9600 baud every second.
            |void main(void) {
            |    uint16_t n = 0;
            |    CLK_CKDIVR = 0x00;
            |    uart_init(9600);
            |    while (1) {
            |        uart_puts("Hello STM8, count = ");
            |        uart_print_u16(n++);
            |        uart_puts("\r\n");
            |        delay_ms(1000);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("03.Serial", "Serial_Echo", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PB_ODR REG8(0x5005)
            |#define PB_DDR REG8(0x5007)
            |#define PB_CR1 REG8(0x5008)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |
            |// Echoes every received character back (RX = PD6, TX = PD5, 9600 baud) and toggles the PB5 LED on each one.
            |void main(void) {
            |    CLK_CKDIVR = 0x00;
            |    PB_DDR |= (1 << 5);
            |    PB_CR1 |= (1 << 5);
            |    uart_init(9600);
            |    uart_puts("Type something:\r\n");
            |    while (1) {
            |        if (UART1_SR & 0x20) {               // RXNE: a byte arrived
            |            char c = (char)UART1_DR;
            |            PB_ODR ^= (1 << 5);
            |            uart_putc(c);
            |        }
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("03.Serial", "Serial_Printf", """
            |#include <stdint.h>
            |#include <stdio.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// printf() sends its characters through putchar(), which here writes to UART1 (TX = PD5).
            |// Note: printf adds a few KB of code; an STM8S003F3 has only 8 KB of flash.
            |int putchar(int c) {
            |    while (!(UART1_SR & 0x80)) { }
            |    UART1_DR = (uint8_t)c;
            |    return c;
            |}
            |
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);
            |    PD_CR1 |= (1 << 5) | (1 << 6);
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);
            |}
            |
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |
            |void main(void) {
            |    uint16_t n = 0;
            |    CLK_CKDIVR = 0x00;
            |    uart_init(9600);
            |    while (1) {
            |        printf("n=%u hex=%x\r\n", n, n);
            |        n++;
            |        delay_ms(1000);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("04.Peripherals", "EEPROM_Counter", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |#define FLASH_IAPSR REG8(0x505F)
            |#define FLASH_DUKR  REG8(0x5064)
            |#define EEPROM_ADDR ((volatile uint8_t *)0x4000)
            |
            |static void eeprom_unlock(void) {
            |    FLASH_DUKR = 0xAE;
            |    FLASH_DUKR = 0x56;
            |    while (!(FLASH_IAPSR & 0x08)) { }        // DUL: data EEPROM unlocked
            |}
            |
            |static void eeprom_lock(void) {
            |    FLASH_IAPSR &= ~0x08;
            |}
            |
            |static void eeprom_write(uint8_t offset, uint8_t value) {
            |    EEPROM_ADDR[offset] = value;
            |    while (!(FLASH_IAPSR & 0x04)) { }        // EOP: write finished
            |}
            |
            |// Counts how many times the board has been powered on. The count survives resets in data EEPROM (0x4000).
            |void main(void) {
            |    uint8_t boots;
            |    CLK_CKDIVR = 0x00;
            |    uart_init(9600);
            |    boots = EEPROM_ADDR[0];
            |    boots++;
            |    eeprom_unlock();
            |    eeprom_write(0, boots);
            |    eeprom_lock();
            |    while (1) {
            |        uart_puts("Power-ups so far: ");
            |        uart_print_u16(boots);
            |        uart_puts("\r\n");
            |        delay_ms(1000);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("04.Peripherals", "SPI_Loopback", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |#define PC_DDR REG8(0x500C)
            |#define PC_CR1 REG8(0x500D)
            |#define SPI_CR1 REG8(0x5200)
            |#define SPI_CR2 REG8(0x5201)
            |#define SPI_SR  REG8(0x5203)
            |#define SPI_DR  REG8(0x5204)
            |
            |// SPI master on PC5 (SCK), PC6 (MOSI), PC7 (MISO). Wire MOSI to MISO: every byte sent must come back unchanged.
            |static uint8_t spi_transfer(uint8_t out) {
            |    while (!(SPI_SR & 0x02)) { }             // TXE
            |    SPI_DR = out;
            |    while (!(SPI_SR & 0x01)) { }             // RXNE
            |    return SPI_DR;
            |}
            |
            |void main(void) {
            |    uint8_t x = 0;
            |    CLK_CKDIVR = 0x00;
            |    uart_init(9600);
            |    PC_DDR |= (1 << 5) | (1 << 6);           // SCK and MOSI outputs
            |    PC_CR1 |= (1 << 5) | (1 << 6);
            |    SPI_CR2 = 0x03;                          // software slave management (SSM | SSI)
            |    SPI_CR1 = (1 << 6) | (3 << 3) | (1 << 2);   // SPE, clock = fmaster / 16, master
            |    while (1) {
            |        uint8_t back = spi_transfer(x);
            |        uart_puts(back == x ? "ok  " : "BAD ");
            |        uart_print_u16(x);
            |        uart_puts("\r\n");
            |        x++;
            |        delay_ms(500);
            |    }
            |}
        """.trimMargin()),
        ExampleSketch("04.Peripherals", "I2C_Scanner", """
            |#include <stdint.h>
            |
            |#ifndef F_CPU
            |#define F_CPU 16000000UL
            |#endif
            |
            |#define REG8(a) (*(volatile uint8_t *)(a))
            |#define CLK_CKDIVR REG8(0x50C6)
            |#define PD_DDR REG8(0x5011)
            |#define PD_CR1 REG8(0x5012)
            |#define UART1_SR   REG8(0x5230)
            |#define UART1_DR   REG8(0x5231)
            |#define UART1_BRR1 REG8(0x5232)
            |#define UART1_BRR2 REG8(0x5233)
            |#define UART1_CR2  REG8(0x5235)
            |
            |// UART1: TX = PD5, RX = PD6
            |static void uart_init(uint32_t baud) {
            |    uint16_t div = (uint16_t)(F_CPU / baud);
            |    PD_DDR |= (1 << 5);                      // PD5 (TX) output
            |    PD_CR1 |= (1 << 5) | (1 << 6);           // TX push-pull, RX pull-up
            |    UART1_BRR2 = ((div >> 8) & 0xF0) | (div & 0x0F);   // write BRR2 before BRR1
            |    UART1_BRR1 = (div >> 4) & 0xFF;
            |    UART1_CR2 = (1 << 3) | (1 << 2);         // TEN | REN
            |}
            |
            |static void uart_putc(char c) {
            |    while (!(UART1_SR & 0x80)) { }           // wait for TXE
            |    UART1_DR = (uint8_t)c;
            |}
            |
            |static void uart_puts(const char *s) {
            |    while (*s) uart_putc(*s++);
            |}
            |
            |static void uart_print_u16(uint16_t v) {
            |    char buf[5];
            |    uint8_t i = 0;
            |    if (v == 0) { uart_putc('0'); return; }
            |    while (v) { buf[i++] = '0' + (v % 10); v /= 10; }
            |    while (i) uart_putc(buf[--i]);
            |}
            |static void delay_ms(uint16_t n) {
            |    while (n--) {
            |        volatile uint16_t i = 800;
            |        while (i--) { }
            |    }
            |}
            |#define I2C_CR1    REG8(0x5210)
            |#define I2C_CR2    REG8(0x5211)
            |#define I2C_FREQR  REG8(0x5212)
            |#define I2C_DR     REG8(0x5216)
            |#define I2C_SR1    REG8(0x5217)
            |#define I2C_SR2    REG8(0x5218)
            |#define I2C_SR3    REG8(0x5219)
            |#define I2C_CCRL   REG8(0x521B)
            |#define I2C_CCRH   REG8(0x521C)
            |#define I2C_TRISER REG8(0x521D)
            |
            |static void uart_print_hex8(uint8_t v) {
            |    const char *digits = "0123456789ABCDEF";
            |    uart_putc(digits[v >> 4]);
            |    uart_putc(digits[v & 0x0F]);
            |}
            |
            |// I2C pins are PB4 (SCL) and PB5 (SDA). They are true open-drain: add 4.7k pull-ups to 3.3 V.
            |static void i2c_init(void) {
            |    I2C_CR1 = 0;
            |    I2C_FREQR = 16;                          // peripheral clock = 16 MHz
            |    I2C_CCRH = 0;
            |    I2C_CCRL = 80;                           // 100 kHz standard mode
            |    I2C_TRISER = 17;
            |    I2C_CR1 = 0x01;                          // PE
            |    I2C_CR2 = 0x04;                          // ACK
            |}
            |
            |static uint8_t i2c_probe(uint8_t addr) {
            |    uint8_t found = 0;
            |    uint16_t t = 30000;
            |    I2C_CR2 |= 0x01;                         // START
            |    while (t && !(I2C_SR1 & 0x01)) t--;      // SB
            |    if (t) {
            |        I2C_DR = (uint8_t)(addr << 1);       // address + write
            |        t = 30000;
            |        while (t) {
            |            if (I2C_SR1 & 0x02) { found = 1; break; }   // ADDR: someone answered
            |            if (I2C_SR2 & 0x04) break;                  // AF: nobody answered
            |            t--;
            |        }
            |        if (found) { (void)I2C_SR1; (void)I2C_SR3; }    // reading SR1 then SR3 clears ADDR
            |        else I2C_SR2 &= ~0x04;                           // clear AF
            |    }
            |    I2C_CR2 |= 0x02;                         // STOP
            |    t = 30000;
            |    while (t && (I2C_CR2 & 0x02)) t--;
            |    return found;
            |}
            |
            |void main(void) {
            |    CLK_CKDIVR = 0x00;
            |    uart_init(9600);
            |    i2c_init();
            |    while (1) {
            |        uint8_t count = 0;
            |        uart_puts("Scanning I2C...\r\n");
            |        for (uint8_t a = 1; a < 127; a++) {
            |            if (i2c_probe(a)) {
            |                uart_puts("  found 0x");
            |                uart_print_hex8(a);
            |                uart_puts("\r\n");
            |                count++;
            |            }
            |        }
            |        if (count == 0) uart_puts("  no devices\r\n");
            |        delay_ms(3000);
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
