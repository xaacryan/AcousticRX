#include <DHT.h>
#include <string.h>

// AcousticRX - Morse / OOK transmitter for Arduino Uno R3 + DHT22.
// This sketch is dedicated to Morse Receiver mode.
// DHT22 DATA: D2
// Morse CALIBRATE button: D6 to GND (INPUT_PULLUP)
// Morse READ ONCE button: D7 to GND (INPUT_PULLUP)
// Acoustic output: D9 to a suitable buzzer/driver input.
//
// Frame: 800 ms 2 kHz start pulse, 100 ms silence,
// 8-bit payload length, payload bytes, then CRC-8 (poly 0x07, init 0).
// Bits are MSB first. Every bit has a 50 ms OFF gap:
// 0 = 50 ms carrier ON; 1 = 150 ms carrier ON.

#define DHTPIN 2
#define DHTTYPE DHT22
#define ACOUSTIC_OUT 9
#define MORSE_CALIBRATE_BUTTON 6
#define MORSE_READ_BUTTON 7

#define MORSE_CARRIER_HZ 2000
#define MORSE_ZERO_MS 50
#define MORSE_ONE_MS 150
#define MORSE_GAP_MS 50

DHT dht(DHTPIN, DHTTYPE);

bool buttonPressed(uint8_t pin) {
  if (digitalRead(pin) != LOW) return false;
  delay(25);
  if (digitalRead(pin) != LOW) return false;
  while (digitalRead(pin) == LOW) delay(1);
  delay(25);
  return true;
}

void emitMorseCalibration() {
  Serial.println(F("MORSE CALIBRATION: 2 kHz reference carrier"));
  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(700);
  noTone(ACOUSTIC_OUT);
  Serial.println(F("Morse calibration complete"));
}

void sendMorseBit(bool bitValue) {
  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(bitValue ? MORSE_ONE_MS : MORSE_ZERO_MS);
  noTone(ACOUSTIC_OUT);
  delay(MORSE_GAP_MS);
}

void sendMorseByte(uint8_t value) {
  for (int8_t bit = 7; bit >= 0; --bit) {
    sendMorseBit((value >> bit) & 0x01);
  }
}

uint8_t crc8(const uint8_t *data, size_t length) {
  uint8_t crc = 0;
  for (size_t i = 0; i < length; ++i) {
    crc ^= data[i];
    for (uint8_t bit = 0; bit < 8; ++bit) {
      crc = (crc & 0x80) ? (uint8_t)((crc << 1) ^ 0x07) : (uint8_t)(crc << 1);
    }
  }
  return crc;
}

void sendMorsePacket(const char *payload) {
  const uint8_t length = (uint8_t)strlen(payload);
  if (length == 0 || length > 64) {
    Serial.println(F("ERROR: payload length out of range"));
    return;
  }

  uint8_t frame[66];
  frame[0] = length;
  for (uint8_t i = 0; i < length; ++i) frame[i + 1] = (uint8_t)payload[i];
  frame[length + 1] = crc8(frame, length + 1);

  Serial.print(F("MORSE TX: "));
  Serial.println(payload);
  Serial.print(F("Length: "));
  Serial.print(length);
  Serial.print(F(" | CRC-8: 0x"));
  Serial.println(frame[length + 1], HEX);

  tone(ACOUSTIC_OUT, MORSE_CARRIER_HZ);
  delay(800);
  noTone(ACOUSTIC_OUT);
  delay(100);

  for (uint8_t i = 0; i < length + 2; ++i) sendMorseByte(frame[i]);
  noTone(ACOUSTIC_OUT);
  Serial.println(F("Morse transmission complete"));
}

void readAndTransmitMorseOnce() {
  const float humidity = dht.readHumidity();
  const float temperature = dht.readTemperature();
  if (isnan(humidity) || isnan(temperature)) {
    Serial.println(F("ERROR: DHT22 read failed"));
    return;
  }

  // AVR printf on Uno does not enable float formatting by default.
  char temperatureText[12];
  char humidityText[12];
  dtostrf(temperature, 1, 1, temperatureText);
  dtostrf(humidity, 1, 1, humidityText);

  char payload[32];
  snprintf(payload, sizeof(payload), "T:%s,H:%s", temperatureText, humidityText);
  sendMorsePacket(payload);
}

void setup() {
  Serial.begin(9600);
  pinMode(ACOUSTIC_OUT, OUTPUT);
  pinMode(MORSE_CALIBRATE_BUTTON, INPUT_PULLUP);
  pinMode(MORSE_READ_BUTTON, INPUT_PULLUP);
  dht.begin();
  noTone(ACOUSTIC_OUT);

  Serial.println(F("AcousticRX Morse transmitter ready."));
  Serial.println(F("D6 = Morse CALIBRATE; D7 = Morse READ ONCE."));
  Serial.println(F("No transmission occurs until a button is pressed."));
}

void loop() {
  if (buttonPressed(MORSE_CALIBRATE_BUTTON)) emitMorseCalibration();
  if (buttonPressed(MORSE_READ_BUTTON)) readAndTransmitMorseOnce();
}
